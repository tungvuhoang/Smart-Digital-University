package vn.sdu.analytics.api;

import java.util.List;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import vn.sdu.analytics.adapters.persistence.AnalyticsReads;
import vn.sdu.analytics.adapters.persistence.AnalyticsReads.AlertPage;
import vn.sdu.analytics.adapters.persistence.AnalyticsReads.Dashboard;
import vn.sdu.analytics.application.AnalyticsVisibility;

@RestController
@ConditionalOnProperty(name = "SDU_ANALYTICS_ISSUER")
final class AnalyticsController {
    private static final System.Logger LOG = System.getLogger(AnalyticsController.class.getName());
    private static final Set<String> ALERT_FILTERS = Set.of("termId", "ruleCode", "status", "page", "size");
    private final AnalyticsReads reads;

    AnalyticsController(AnalyticsReads reads) {
        this.reads = reads;
    }

    @GetMapping("/api/v1/dashboard")
    Mono<Dashboard> dashboard(@AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        var query = parameters(exchange, Set.of("termId"));
        var term = AnalyticsHttp.uuid(query.getFirst("termId"));
        return Mono.fromSupplier(() -> reads.dashboard(term, roles(caller))).subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/api/v1/alerts")
    Mono<AlertPage> alerts(@AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        var query = parameters(exchange, ALERT_FILTERS);
        var rawTerm = query.getFirst("termId");
        var term = rawTerm == null ? null : AnalyticsHttp.uuid(rawTerm);
        String status = query.getFirst("status");
        String rule = query.getFirst("ruleCode");
        if (status != null && !Set.of("OPEN", "RESOLVED").contains(status)
                || rule != null && !AnalyticsVisibility.validRule(rule)) throw new AnalyticsHttp.InvalidRequest();
        long page = integer(query.getFirst("page"), 0, 0, 9_007_199_254_740_991L);
        int size = (int) integer(query.getFirst("size"), 20, 1, 100);
        var rules = roles(caller).stream().map(AnalyticsVisibility::rule)
                .filter(allowed -> rule == null || allowed.equals(rule)).toList();
        return Mono.fromSupplier(() -> reads.alerts(rules, term, status, page, size))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private static List<AnalyticsVisibility> roles(Jwt caller) {
        var realm = caller.getClaimAsMap("realm_access");
        return AnalyticsVisibility.allowed(realm == null ? null : realm.get("roles"));
    }

    private static MultiValueMap<String, String> parameters(ServerWebExchange exchange, Set<String> allowed) {
        var query = exchange.getRequest().getQueryParams();
        query.forEach((key, values) -> {
            if (!allowed.contains(key) || values.size() != 1 || values.getFirst() == null
                    || values.getFirst().isEmpty()) throw new AnalyticsHttp.InvalidRequest();
        });
        return query;
    }

    private static long integer(String value, long fallback, long min, long max) {
        if (value == null) return fallback;
        if (!value.matches("[0-9]{1,16}")) throw new AnalyticsHttp.InvalidRequest();
        long number = Long.parseLong(value);
        if (number < min || number > max) throw new AnalyticsHttp.InvalidRequest();
        return number;
    }

    @ExceptionHandler(AnalyticsHttp.InvalidRequest.class)
    Mono<Void> invalid(ServerWebExchange exchange) {
        return AnalyticsHttp.error(exchange, HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    @ExceptionHandler({CannotCreateTransactionException.class, DataAccessResourceFailureException.class})
    Mono<Void> unavailable(ServerWebExchange exchange) {
        return AnalyticsHttp.error(exchange, HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE");
    }

    @ExceptionHandler(RuntimeException.class)
    Mono<Void> internal(RuntimeException failure, ServerWebExchange exchange) {
        LOG.log(System.Logger.Level.ERROR, "Analytics request failed trace={0} type={1}",
                exchange.getResponse().getHeaders().getFirst("X-Correlation-Id"), failure.getClass().getSimpleName());
        return AnalyticsHttp.error(exchange, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
    }
}
