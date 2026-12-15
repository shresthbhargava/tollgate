package dev.tollgate.usage;

import dev.tollgate.limits.Money;
import dev.tollgate.web.AdminAuth;
import dev.tollgate.web.ApiException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;

/** A month's usage per team, from the usage_events table: the billing view of the pipeline. */
@RestController
class UsageReportController {

    record TeamTotals(String team, long requests, long cacheHits, long errors, long promptTokens,
                      long completionTokens, BigDecimal costUsd) {
    }

    record Report(String month, List<TeamTotals> teams) {
    }

    private final JdbcClient jdbc;
    private final AdminAuth admin;

    UsageReportController(JdbcClient jdbc, AdminAuth admin) {
        this.jdbc = jdbc;
        this.admin = admin;
    }

    @GetMapping("/admin/usage")
    Report report(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                  @RequestParam(required = false) String month) {
        admin.require(authorization);
        YearMonth period = parse(month);
        List<TeamTotals> teams = jdbc.sql("""
                        select team,
                               count(*)                                              as requests,
                               count(*) filter (where cache in ('exact', 'semantic')) as cache_hits,
                               count(*) filter (where status >= 400)                 as errors,
                               coalesce(sum(prompt_tokens), 0)                       as prompt_tokens,
                               coalesce(sum(completion_tokens), 0)                   as completion_tokens,
                               coalesce(sum(cost_micros), 0)                         as cost_micros
                        from usage_events
                        where occurred_at >= :from and occurred_at < :to
                        group by team
                        order by cost_micros desc, team""")
                .param("from", start(period))
                .param("to", start(period.plusMonths(1)))
                .query((row, i) -> new TeamTotals(row.getString("team"), row.getLong("requests"),
                        row.getLong("cache_hits"), row.getLong("errors"), row.getLong("prompt_tokens"),
                        row.getLong("completion_tokens"), Money.toUsd(row.getLong("cost_micros"))))
                .list();
        return new Report(period.toString(), teams);
    }

    static OffsetDateTime start(YearMonth month) {
        return month.atDay(1).atStartOfDay().atOffset(ZoneOffset.UTC);
    }

    private static YearMonth parse(String month) {
        if (month == null || month.isBlank()) {
            return YearMonth.now(ZoneOffset.UTC);
        }
        try {
            return YearMonth.parse(month.strip());
        } catch (DateTimeParseException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request_error",
                    "'month' must look like 2026-12");
        }
    }
}
