package dev.tollgate.limits;

import dev.tollgate.TollgateProperties;
import dev.tollgate.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneOffset;

/**
 * Monthly budgets per team. Budgets live in PostgreSQL; this month's spend is a fast counter in
 * Redis, rebuilt from the usage_events table if Redis loses it. The budget is a soft limit: it is
 * checked before each provider call, so requests already in flight can take a team slightly over.
 */
@Service
public class SpendControl {

    public record TeamUsage(String team, String month, BigDecimal spentUsd, BigDecimal budgetUsd) {
    }

    private static final Logger log = LoggerFactory.getLogger(SpendControl.class);
    private static final Duration COUNTER_LIFETIME = Duration.ofDays(40);

    private final StringRedisTemplate redis;
    private final JdbcClient jdbc;
    private final long defaultBudgetMicros;

    SpendControl(StringRedisTemplate redis, JdbcClient jdbc, TollgateProperties properties) {
        this.redis = redis;
        this.jdbc = jdbc;
        this.defaultBudgetMicros = Money.toMicros(properties.limits().defaultMonthlyBudgetUsd());
    }

    /** Throws 402 when the team has used its budget. Called only before a provider call, never for cache hits. */
    public void requireWithinBudget(String team) {
        long budget = budgetMicros(team);
        if (spentMicros(team) >= budget) {
            // 402, not 429: OpenAI SDKs retry 429 automatically, and retrying won't help here.
            throw new ApiException(HttpStatus.PAYMENT_REQUIRED, "insufficient_quota",
                    "Team '" + team + "' has used its monthly budget of $"
                            + Money.toUsd(budget).stripTrailingZeros().toPlainString());
        }
    }

    public void record(String team, long micros) {
        if (micros <= 0) {
            return;
        }
        try {
            String key = counterKey(team);
            Long total = redis.opsForValue().increment(key, micros);
            if (total != null && total == micros) {
                redis.expire(key, COUNTER_LIFETIME);
            }
        } catch (DataAccessException e) {
            log.warn("Could not record spend for team '{}': {}", team, e.getMessage());
        }
    }

    public void setBudget(String team, BigDecimal monthlyUsd) {
        jdbc.sql("""
                        insert into team_budgets (team, monthly_budget_micros) values (:team, :micros)
                        on conflict (team) do update set monthly_budget_micros = :micros, updated_at = now()""")
                .param("team", team)
                .param("micros", Money.toMicros(monthlyUsd))
                .update();
    }

    public TeamUsage usage(String team) {
        return new TeamUsage(team, currentMonth().toString(),
                Money.toUsd(spentMicros(team)), Money.toUsd(budgetMicros(team)));
    }

    private long budgetMicros(String team) {
        return jdbc.sql("select monthly_budget_micros from team_budgets where team = :team")
                .param("team", team)
                .query(Long.class)
                .optional()
                .orElse(defaultBudgetMicros);
    }

    private long spentMicros(String team) {
        String key = counterKey(team);
        try {
            String value = redis.opsForValue().get(key);
            if (value != null) {
                return Long.parseLong(value);
            }
            // Redis lost the counter (restart, eviction) or this is the month's first request.
            // PostgreSQL is the source of truth: rebuild from the stored usage. setIfAbsent, so a
            // counter another request has just created is never overwritten. Zero is stored too, so
            // a team that spends nothing doesn't cost a database query on every request.
            long stored = storedSpendMicros(team);
            redis.opsForValue().setIfAbsent(key, String.valueOf(stored), COUNTER_LIFETIME);
            String rebuilt = redis.opsForValue().get(key);
            return rebuilt == null ? stored : Long.parseLong(rebuilt);
        } catch (DataAccessException e) {
            log.warn("Spend counter unavailable, allowing request: {}", e.getMessage());
            return 0;
        }
    }

    private long storedSpendMicros(String team) {
        YearMonth month = currentMonth();
        return jdbc.sql("""
                        select coalesce(sum(cost_micros), 0) from usage_events
                        where team = :team and occurred_at >= :from and occurred_at < :to""")
                .param("team", team)
                .param("from", month.atDay(1).atStartOfDay().atOffset(ZoneOffset.UTC))
                .param("to", month.plusMonths(1).atDay(1).atStartOfDay().atOffset(ZoneOffset.UTC))
                .query(Long.class)
                .single();
    }

    private static String counterKey(String team) {
        return "tg:spend:" + team + ":" + currentMonth();
    }

    private static YearMonth currentMonth() {
        return YearMonth.now(ZoneOffset.UTC);
    }
}
