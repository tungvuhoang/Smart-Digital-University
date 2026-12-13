package vn.sdu.analytics.api;

import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AnalyticsHttp implements WebFilter {
    private static final String HEADER = "X-Correlation-Id";
    private static final JsonMapper JSON = new JsonMapper();

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        var supplied = exchange.getRequest().getHeaders().get(HEADER);
        var trace = UUID.randomUUID();
        if (supplied != null) {
            try {
                if (supplied.size() != 1) throw new InvalidRequest();
                trace = uuid(supplied.getFirst());
            } catch (InvalidRequest invalid) {
                exchange.getResponse().getHeaders().set(HEADER, trace.toString());
                return error(exchange, HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
            }
        }
        exchange.getResponse().getHeaders().set(HEADER, trace.toString());
        return chain.filter(exchange);
    }

    static UUID uuid(String raw) {
        if (raw == null) throw new InvalidRequest();
        try {
            UUID id = UUID.fromString(raw);
            if (id.toString().equals(raw)) return id;
        } catch (IllegalArgumentException invalid) {
            throw new InvalidRequest();
        }
        throw new InvalidRequest();
    }

    public static Mono<Void> error(ServerWebExchange exchange, HttpStatus status, String code) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if (status == HttpStatus.UNAUTHORIZED) response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        var body = new ErrorBody(code, status.getReasonPhrase(), response.getHeaders().getFirst(HEADER));
        return response.writeWith(Mono.just(response.bufferFactory().wrap(JSON.writeValueAsBytes(body))));
    }

    record ErrorBody(String code, String message, String traceId) {}
    static final class InvalidRequest extends RuntimeException {}
}
