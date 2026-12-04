package vn.sdu.enrollment.adapters.http;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StudentClientTokenReuseTest {
    private final JsonMapper json = new JsonMapper();

    @Test
    void reservesTransitAndCommandTimeBeforeExpiry() {
        assertEquals(Duration.ZERO, StudentClient.tokenReuseDuration(json.readTree("7")));
        assertEquals(Duration.ofSeconds(1), StudentClient.tokenReuseDuration(json.readTree("8")));
        assertEquals(Duration.ofSeconds(30), StudentClient.tokenReuseDuration(json.readTree("300")));
    }

    @Test
    void usesUnspecifiedOrInvalidLifetimesOnlyForTheOriginalCall() {
        assertEquals(Duration.ZERO, StudentClient.tokenReuseDuration(json.readTree("{}").path("expires_in")));
        assertEquals(Duration.ZERO, StudentClient.tokenReuseDuration(json.readTree("\"300\"")));
        assertEquals(Duration.ZERO, StudentClient.tokenReuseDuration(json.readTree("-9223372036854775808")));
        assertEquals(Duration.ZERO, StudentClient.tokenReuseDuration(json.readTree("9223372036854775808")));
    }
}
