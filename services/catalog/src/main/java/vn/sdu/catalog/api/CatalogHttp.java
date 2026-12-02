package vn.sdu.catalog.api;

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
import vn.sdu.catalog.application.CatalogFailure;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CatalogHttp implements WebFilter {
    private static final String TRACE = CatalogHttp.class.getName() + ".correlationId";
    private static final String HEADER = "X-Correlation-Id";
    private static final JsonMapper JSON = new JsonMapper();

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        exchange.getAttributes().put(TRACE, UUID.randomUUID());
        var supplied = exchange.getRequest().getHeaders().get(HEADER);
        if (supplied != null) {
            try {
                if (supplied.size() != 1) {
                    throw CatalogFailure.INVALID_REQUEST.rejection();
                }
                exchange.getAttributes().put(TRACE, uuid(supplied.getFirst()));
            } catch (CatalogFailure.Rejected invalid) {
                return writeError(exchange, HttpStatus.BAD_REQUEST, invalid.code());
            }
        }
        exchange.getResponse().getHeaders().set(HEADER, correlationId(exchange).toString());
        return chain.filter(exchange);
    }

    static UUID uuid(String raw) {
        try {
            var id = UUID.fromString(raw);
            if (id.toString().equals(raw)) {
                return id;
            }
        } catch (IllegalArgumentException invalid) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        throw CatalogFailure.INVALID_REQUEST.rejection();
    }

    static UUID correlationId(ServerWebExchange exchange) {
        return exchange.getRequiredAttribute(TRACE);
    }

    static Error error(ServerWebExchange exchange, HttpStatus status, String code) {
        return new Error(code, status.getReasonPhrase(), correlationId(exchange));
    }

    public static Mono<Void> writeError(ServerWebExchange exchange, HttpStatus status, String code) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if (status == HttpStatus.UNAUTHORIZED) {
            response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        var bytes = JSON.writeValueAsBytes(error(exchange, status, code));
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }

    record Error(String code, String message, UUID traceId) {}
}
