package dev.tollgate.usage;

import dev.tollgate.limits.Money;
import dev.tollgate.web.AdminAuth;
import dev.tollgate.web.ApiException;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Past requests, newest first: what happened to each, never what was asked or answered, because
 * Tollgate doesn't store that.
 */
@RestController
class RequestHistoryController {

    record PastRequest(UUID id, Instant occurredAt, String team, String route, String provider, String model,
                       int status, String errorType, String cache, long promptTokens, long completionTokens,
                       boolean tokensEstimated, BigDecimal costUsd, BigDecimal savedUsd, long latencyMs,
                       boolean streamed, List<String> failedProviders) {
    }

    /** @param next pass this as "before" to get the next page; null on the last page */
    record Page(List<PastRequest> requests, String next) {
    }

    /**
     * Where a page ended. The id is part of it because two requests can share a timestamp, and with
     * the time alone one of them would be skipped or shown twice.
     */
    private record Cursor(OffsetDateTime at, UUID id) {

        static Cursor parse(String text) {
            int split = text.indexOf('_');
            try {
                return new Cursor(Instant.parse(text.substring(0, split)).atOffset(ZoneOffset.UTC),
                        UUID.fromString(text.substring(split + 1)));
            } catch (DateTimeException | IllegalArgumentException | IndexOutOfBoundsException e) {
                throw ApiException.badRequest("'before' must be the 'next' value of the previous page");
            }
        }

        static String of(PastRequest last) {
            return last.occurredAt() + "_" + last.id();
        }
    }

    private static final int MAX_LIMIT = 200;
    private static final Set<String> CACHE_RESULTS = Set.of("miss", "exact", "semantic", "guard", "skip");

    private final JdbcClient jdbc;
    private final AdminAuth admin;

    RequestHistoryController(JdbcClient jdbc, AdminAuth admin) {
        this.jdbc = jdbc;
        this.admin = admin;
    }

    @GetMapping("/admin/requests")
    Page requests(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                  @RequestParam(required = false) String team,
                  @RequestParam(required = false) String cache,
                  @RequestParam(required = false) String provider,
                  @RequestParam(defaultValue = "false") boolean failed,
                  @RequestParam(defaultValue = "50") int limit,
                  @RequestParam(required = false) String before) {
        String visible = admin.visibleTeam(authorization, team);
        if (limit < 1 || limit > MAX_LIMIT) {
            throw ApiException.badRequest("'limit' must be between 1 and " + MAX_LIMIT);
        }
        if (StringUtils.hasText(cache) && !CACHE_RESULTS.contains(cache)) {
            throw ApiException.badRequest("'cache' must be one of miss, exact, semantic, guard, skip");
        }

        // Only fixed text is added to the SQL; every value is a parameter.
        StringBuilder sql = new StringBuilder("select * from usage_events where true");
        if (StringUtils.hasText(visible)) {
            sql.append(" and team = :team");
        }
        if (StringUtils.hasText(cache)) {
            sql.append(" and cache = :cache");
        }
        if (StringUtils.hasText(provider)) {
            sql.append(" and provider = :provider");
        }
        if (failed) {
            sql.append(" and (status >= 400 or error_type is not null)");
        }
        Cursor cursor = StringUtils.hasText(before) ? Cursor.parse(before) : null;
        if (cursor != null) {
            sql.append(" and (occurred_at, id) < (:beforeAt, :beforeId)");
        }
        // One more than asked for: if it exists, there is another page.
        sql.append(" order by occurred_at desc, id desc limit :rows");

        JdbcClient.StatementSpec query = jdbc.sql(sql.toString())
                .param("team", visible).param("cache", cache).param("provider", provider).param("rows", limit + 1);
        if (cursor != null) {
            query = query.param("beforeAt", cursor.at()).param("beforeId", cursor.id());
        }
        List<PastRequest> found = query.query((row, i) -> read(row)).list();
        if (found.size() <= limit) {
            return new Page(found, null);
        }
        List<PastRequest> page = found.subList(0, limit);
        return new Page(page, Cursor.of(page.getLast()));
    }

    private static PastRequest read(ResultSet row) throws SQLException {
        String failedProviders = row.getString("failed_providers");
        return new PastRequest(row.getObject("id", UUID.class),
                row.getObject("occurred_at", OffsetDateTime.class).toInstant(), row.getString("team"),
                row.getString("route"), row.getString("provider"), row.getString("model"), row.getInt("status"),
                row.getString("error_type"), row.getString("cache"), row.getLong("prompt_tokens"),
                row.getLong("completion_tokens"), row.getBoolean("tokens_estimated"),
                Money.toUsd(row.getLong("cost_micros")), Money.toUsd(row.getLong("saved_micros")),
                row.getLong("latency_ms"), row.getBoolean("streamed"),
                StringUtils.hasText(failedProviders) ? List.of(failedProviders.split(",")) : List.of());
    }
}
