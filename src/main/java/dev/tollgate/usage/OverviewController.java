package dev.tollgate.usage;

import dev.tollgate.TollgateProperties;
import dev.tollgate.limits.Money;
import dev.tollgate.web.AdminAuth;
import dev.tollgate.web.ApiException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** What the gateway has been doing lately, for the console's first screen. */
@RestController
class OverviewController {

    /** @param modelMs typical (median) time of an answer from a provider; null if there were none */
    record Totals(long requests, long answered, long remembered, long failed, BigDecimal costUsd, BigDecimal savedUsd,
                  Long modelMs, Long cacheMs) {
    }

    /** Every request is in exactly one group: answered by a provider, remembered by the cache, or failed. */
    record Slot(Instant start, long answered, long remembered, long failed) {
    }

    /**
     * @param circuit  "closed" means working, "open" means skipped for now, "half_open" means being tried again
     * @param failures how often it failed or was skipped, by reason
     */
    record Provider(String name, boolean hasKey, String circuit, long answered, Map<String, Long> failures) {
    }

    record Overview(int hours, Totals totals, List<Slot> traffic, List<Provider> providers) {
    }

    private static final int MAX_HOURS = 30 * 24;
    /** Above this, one slot per day instead of one per hour. */
    private static final int MAX_HOURLY = 48;

    private static final String FAILED = "(status >= 400 or error_type is not null)";
    private static final String GROUPS = """
            count(*) filter (where %1$s) as failed,
            count(*) filter (where not %1$s and cache in ('exact', 'semantic')) as remembered,
            count(*) filter (where not %1$s and provider is not null) as answered
            """.formatted(FAILED);
    private static final String WHERE = """
            where occurred_at >= :from and (cast(:team as text) is null or team = :team)
            """;

    private final JdbcClient jdbc;
    private final AdminAuth admin;
    private final Map<String, TollgateProperties.Provider> providers;
    private final CircuitBreakerRegistry breakers;

    OverviewController(JdbcClient jdbc, AdminAuth admin, TollgateProperties properties, CircuitBreakerRegistry breakers) {
        this.jdbc = jdbc;
        this.admin = admin;
        this.providers = properties.providers();
        this.breakers = breakers;
    }

    /**
     * @param hours how many hours back, the current one included. Above 48 it counts whole days, today included.
     * @param zone  the viewer's time zone, so a day starts at their midnight
     */
    @GetMapping("/admin/overview")
    Overview overview(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                      @RequestParam(defaultValue = "24") int hours,
                      @RequestParam(defaultValue = "UTC") String zone,
                      @RequestParam(required = false) String team) {
        String visible = admin.visibleTeam(authorization, team);
        if (hours < 1 || hours > MAX_HOURS) {
            throw ApiException.badRequest("'hours' must be between 1 and " + MAX_HOURS);
        }
        ChronoUnit unit = hours <= MAX_HOURLY ? ChronoUnit.HOURS : ChronoUnit.DAYS;
        if (unit == ChronoUnit.DAYS && hours % 24 != 0) {
            throw ApiException.badRequest("'hours' above " + MAX_HOURLY + " must be whole days, like 72 or 168");
        }
        if (!ZoneId.getAvailableZoneIds().contains(zone)) {
            throw ApiException.badRequest("'zone' must be a time zone name like Asia/Kolkata");
        }

        List<Instant> starts = slotStarts(unit, unit == ChronoUnit.HOURS ? hours : hours / 24, ZoneId.of(zone));
        String filter = StringUtils.hasText(visible) ? visible : null;
        OffsetDateTime from = starts.getFirst().atOffset(ZoneOffset.UTC);
        return new Overview(hours, totals(from, filter), traffic(from, filter, starts),
                providers(from, filter));
    }

    /** The start of each slot, oldest first. The last one is the current hour or day. */
    private static List<Instant> slotStarts(ChronoUnit unit, int count, ZoneId zone) {
        ZonedDateTime current = ZonedDateTime.now(zone).truncatedTo(unit);
        List<Instant> starts = new ArrayList<>(count);
        for (int i = count - 1; i >= 0; i--) {
            starts.add(current.minus(i, unit).toInstant());
        }
        return starts;
    }

    private Totals totals(OffsetDateTime from, String team) {
        return jdbc.sql("select count(*) as requests, " + GROUPS + """
                        , coalesce(sum(cost_micros), 0) as cost, coalesce(sum(saved_micros), 0) as saved,
                        percentile_cont(0.5) within group (order by latency_ms)
                            filter (where provider is not null and status < 400) as model_ms,
                        percentile_cont(0.5) within group (order by latency_ms)
                            filter (where cache in ('exact', 'semantic')) as cache_ms
                        from usage_events
                        """ + WHERE)
                .param("from", from).param("team", team)
                .query((row, i) -> new Totals(row.getLong("requests"), row.getLong("answered"),
                        row.getLong("remembered"), row.getLong("failed"), Money.toUsd(row.getLong("cost")),
                        Money.toUsd(row.getLong("saved")), rounded(row.getObject("model_ms", Double.class)),
                        rounded(row.getObject("cache_ms", Double.class))))
                .single();
    }

    private static Long rounded(Double value) {
        return value == null ? null : Math.round(value);
    }

    /**
     * PostgreSQL gets the start of each slot, never the time zone's name. The two don't know the same
     * names: Chrome in India says "Asia/Calcutta", which Java accepts and PostgreSQL may not.
     */
    private List<Slot> traffic(OffsetDateTime from, String team, List<Instant> starts) {
        Map<Integer, Slot> busy = new HashMap<>();
        jdbc.sql("select width_bucket(occurred_at, cast(:starts as timestamptz[])) as slot, " + GROUPS
                        + " from usage_events " + WHERE + " group by 1")
                .param("starts", starts.stream().map(Instant::toString).collect(Collectors.joining(",", "{", "}")))
                .param("from", from).param("team", team)
                .query((row, i) -> {
                    int slot = row.getInt("slot") - 1; // it counts from 1
                    return busy.put(slot, new Slot(starts.get(slot),
                            row.getLong("answered"), row.getLong("remembered"), row.getLong("failed")));
                })
                .list();
        // A quiet hour has no rows, but it must still show as zero.
        return IntStream.range(0, starts.size())
                .mapToObj(slot -> busy.getOrDefault(slot, new Slot(starts.get(slot), 0, 0, 0))).toList();
    }

    private List<Provider> providers(OffsetDateTime from, String team) {
        Map<String, Long> answered = new HashMap<>();
        jdbc.sql("select provider, count(*) as answers from usage_events " + WHERE
                        + " and provider is not null and status < 400 group by provider")
                .param("from", from).param("team", team)
                .query((row, i) -> answered.put(row.getString("provider"), row.getLong("answers")))
                .list();

        Map<String, Map<String, Long>> failures = new HashMap<>();
        jdbc.sql("""
                        select split_part(failure, ':', 1) as provider, split_part(failure, ':', 2) as reason,
                               count(*) as times
                        from usage_events, unnest(string_to_array(failed_providers, ',')) as failure
                        """ + WHERE + " group by 1, 2")
                .param("from", from).param("team", team)
                .query((row, i) -> failures.computeIfAbsent(row.getString("provider"), name -> new TreeMap<>())
                        .put(row.getString("reason"), row.getLong("times")))
                .list();

        return providers.entrySet().stream()
                .map(entry -> new Provider(entry.getKey(), StringUtils.hasText(entry.getValue().apiKey()),
                        breakers.circuitBreaker(entry.getKey()).getState().name().toLowerCase(Locale.ROOT),
                        answered.getOrDefault(entry.getKey(), 0L), failures.getOrDefault(entry.getKey(), Map.of())))
                .toList();
    }
}
