package vn.sdu.student.api;

import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

public final class StudentHttp {
    private static final JsonMapper JSON = new JsonMapper();
    public static final String TRACE = StudentHttp.class.getName() + ".trace";

    private StudentHttp() {}

    public static UUID uuid(String value) {
        try {
            var id = UUID.fromString(value);
            if (id.toString().equals(value)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Use one contract error for malformed and noncanonical UUIDs.
        }
        throw new Failure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    public static Mono<Void> error(ServerWebExchange exchange, HttpStatus status, String code) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if (status == HttpStatus.UNAUTHORIZED) {
            response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        var body = new Error(code, status.getReasonPhrase(), exchange.getRequiredAttribute(TRACE));
        return response.writeWith(Mono.just(response.bufferFactory().wrap(JSON.writeValueAsBytes(body))));
    }

    private record Error(String code, String message, String traceId) {}

    public static final class Failure extends RuntimeException {
        final HttpStatus status;
        final String code;

        Failure(HttpStatus status, String code) {
            this.status = status;
            this.code = code;
        }
    }
}
