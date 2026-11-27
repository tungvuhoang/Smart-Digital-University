package vn.sdu.student.api;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.UriUtils;
import reactor.core.publisher.Mono;
import vn.sdu.student.domain.StudentSubject;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
final class StudentRequestFilter implements WebFilter {
    private static final String SUBJECT_PREFIX = "/internal/v1/students/by-sub/";
    static final String SUBJECT_PATH = SUBJECT_PREFIX + "_";
    static final String SUBJECT = StudentRequestFilter.class.getName() + ".subject";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        var request = exchange.getRequest();
        String trace = UUID.randomUUID().toString();
        exchange.getAttributes().put(StudentHttp.TRACE, trace);
        var correlations = request.getHeaders().get("X-Correlation-Id");
        if (correlations != null) {
            try {
                if (correlations.size() != 1) {
                    return StudentHttp.error(exchange, HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
                }
                trace = StudentHttp.uuid(correlations.getFirst()).toString();
                exchange.getAttributes().put(StudentHttp.TRACE, trace);
            } catch (StudentHttp.Failure invalid) {
                return StudentHttp.error(exchange, invalid.status, invalid.code);
            }
        }
        exchange.getResponse().getHeaders().set("X-Correlation-Id", trace);

        String path = request.getURI().getRawPath();
        if (!HttpMethod.GET.equals(request.getMethod()) || !path.startsWith(SUBJECT_PREFIX)
                || path.indexOf('/', SUBJECT_PREFIX.length()) >= 0) {
            return chain.filter(exchange);
        }

        // Move the opaque data out of the routing path before Spring Security and routing inspect it.
        // The replacement path still requires the identity endpoint's service authorization.
        try {
            String subject = UriUtils.decode(path.substring(SUBJECT_PREFIX.length()), StandardCharsets.UTF_8);
            if (StudentSubject.isValid(subject)) {
                exchange.getAttributes().put(SUBJECT, subject);
            }
        } catch (IllegalArgumentException invalidEscape) {
            // A missing subject attribute produces INVALID_REQUEST after authentication.
        }
        return chain.filter(exchange.mutate().request(request.mutate().path(SUBJECT_PATH).build()).build());
    }
}
