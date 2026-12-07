package vn.sdu.integration.api;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

@Order(Ordered.HIGHEST_PRECEDENCE)
final class IntegrationHttp implements WebFilter {
    static final String CORRELATION = "X-Correlation-Id";
    static final int MAX_BODY = 65_536;
    private static final String TRACE = IntegrationHttp.class.getName();
    private static final JsonMapper JSON = new JsonMapper();
    private static final Pattern UUID_FORMAT = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        exchange.getAttributes().put(TRACE, UUID.randomUUID());
        try {
            var supplied = single(exchange.getRequest().getHeaders().get(CORRELATION));
            if (supplied != null) exchange.getAttributes().put(TRACE, uuid(supplied));
        } catch (Failure invalid) {
            return error(exchange, invalid.status, invalid.getMessage());
        }
        exchange.getResponse().getHeaders().set(CORRELATION, correlation(exchange).toString());
        return chain.filter(exchange);
    }

    static UUID correlation(ServerWebExchange exchange) {
        return exchange.getRequiredAttribute(TRACE);
    }

    static String single(List<String> values) {
        if (values == null) return null;
        if (values.size() != 1) throw invalid();
        return values.getFirst();
    }

    static UUID uuid(String value) {
        if (!UUID_FORMAT.matcher(value).matches()) throw invalid();
        return UUID.fromString(value);
    }

    static Mono<Void> error(ServerWebExchange exchange, HttpStatus status, String code) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().set(CORRELATION, correlation(exchange).toString());
        if (status == HttpStatus.UNAUTHORIZED) response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        byte[] bytes = JSON.writeValueAsBytes(new Error(code, status.getReasonPhrase(), correlation(exchange)));
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }

    static Failure invalid() {
        return new Failure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    record Error(String code, String message, UUID traceId) {}

    static final class Failure extends RuntimeException {
        final HttpStatus status;
        Failure(HttpStatus status, String code) {
            super(code);
            this.status = status;
        }
    }
}
