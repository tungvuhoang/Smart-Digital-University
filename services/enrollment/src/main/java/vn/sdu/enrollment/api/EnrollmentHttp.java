package vn.sdu.enrollment.api;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.enrollment.application.TermOpenService.Rejected;
import vn.sdu.enrollment.application.RegistrationDeadline;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class EnrollmentHttp implements WebFilter {
    private static final String TRACE = EnrollmentHttp.class.getName() + ".correlationId";
    private static final String HEADER = "X-Correlation-Id";
    static final String REGISTRATION_PATH = "/api/v1/registrations";
    static final String REGISTRATION_DEADLINE = EnrollmentHttp.class.getName() + ".registrationDeadline";
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (HttpMethod.POST.equals(exchange.getRequest().getMethod())
                && REGISTRATION_PATH.equals(exchange.getRequest().getPath().pathWithinApplication().value())) {
            exchange.getAttributes().put(REGISTRATION_DEADLINE, RegistrationDeadline.start());
        }
        exchange.getAttributes().put(TRACE, UUID.randomUUID());
        var supplied = exchange.getRequest().getHeaders().get(HEADER);
        try {
            if (supplied != null) {
                if (supplied.size() != 1) throw invalid();
                exchange.getAttributes().put(TRACE, uuid(supplied.getFirst()));
            }
        } catch (Rejected invalid) {
            return writeError(exchange, HttpStatus.BAD_REQUEST, invalid.code());
        }
        exchange.getResponse().getHeaders().set(HEADER, correlation(exchange).toString());
        return chain.filter(exchange);
    }

    static UUID uuid(String raw) {
        try {
            var id = UUID.fromString(raw);
            if (id.toString().equals(raw)) return id;
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
        throw invalid();
    }

    static void requireEmptyObject(byte[] content) {
        if (!readObject(content).isEmpty()) throw invalid();
    }

    static JsonNode readObject(byte[] content) {
        if (content == null) throw invalid();
        try {
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content));
            var body = JSON.readTree(text.toString());
            if (body == null || !body.isObject()) throw invalid();
            return body;
        } catch (JacksonException | CharacterCodingException malformed) {
            throw invalid();
        }
    }

    private static Rejected invalid() {
        return new Rejected(400, "INVALID_REQUEST");
    }

    static UUID correlation(ServerWebExchange exchange) {
        return exchange.getRequiredAttribute(TRACE);
    }

    static Error error(ServerWebExchange exchange, HttpStatus status, String code) {
        return new Error(code, status.getReasonPhrase(), correlation(exchange));
    }

    public static Mono<Void> writeError(ServerWebExchange exchange, HttpStatus status, String code) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if (status == HttpStatus.UNAUTHORIZED) response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        byte[] bytes = JSON.writeValueAsBytes(error(exchange, status, code));
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }

    record Error(String code, String message, UUID traceId) {}
}
