package vn.sdu.gateway.security;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class GatewayRequestPolicyTest {
    private final GatewayRequestPolicy policy = new GatewayRequestPolicy();

    @Test
    void rejectsOversizedMutationBeforeDispatch() {
        var request = MockServerHttpRequest.post("/api/v1/registrations")
                .header(HttpHeaders.CONTENT_LENGTH, "65537").build();
        var exchange = MockServerWebExchange.from(request);
        policy.filter(exchange, ignored -> fail("An oversized request reached the downstream chain"))
                .block(Duration.ofSeconds(1));
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exchange.getResponse().getStatusCode());
        assertTrue(exchange.getResponse().getBodyAsString().block(Duration.ofSeconds(1))
                .contains("REQUEST_TOO_LARGE"));
    }
}
