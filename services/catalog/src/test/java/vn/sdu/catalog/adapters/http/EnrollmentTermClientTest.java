package vn.sdu.catalog.adapters.http;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import vn.sdu.catalog.application.CatalogFailure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EnrollmentTermClientTest {
    private static final String UPDATED_AT = "X-Lifecycle-Updated-At";

    @Test
    void readsAnExactUtcProgressTimestamp() {
        var headers = new HttpHeaders();
        headers.set(UPDATED_AT, "2026-12-04T00:00:00.123456Z");
        assertEquals(Instant.parse("2026-12-04T00:00:00.123456Z"), EnrollmentTermClient.progressUpdatedAt(headers));
    }

    @Test
    void rejectsClockTimeOutsideTheDateTimeContract() {
        var headers = new HttpHeaders();
        headers.set(UPDATED_AT, "2026-12-04T24:00:00Z");
        assertDependencyUnavailable(headers);
    }

    @Test
    void rejectsMissingOrRepeatedTimestampHeaders() {
        var headers = new HttpHeaders();
        assertDependencyUnavailable(headers);
        headers.add(UPDATED_AT, "2026-12-04T00:00:00Z");
        headers.add(UPDATED_AT, "2026-12-04T00:00:01Z");
        assertDependencyUnavailable(headers);
    }

    private static void assertDependencyUnavailable(HttpHeaders headers) {
        var rejected = assertThrows(CatalogFailure.Rejected.class, () -> EnrollmentTermClient.progressUpdatedAt(headers));
        assertEquals(503, rejected.status());
        assertEquals("DEPENDENCY_UNAVAILABLE", rejected.code());
    }
}
