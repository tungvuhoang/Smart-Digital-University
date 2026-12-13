package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingReadIT.expect;
import static vn.sdu.infrastructure.BillingReadIT.get;

class AnalyticsApiIT {
    @TempDir Path directory;

    @Test
    void authenticatesAndTreatsUnobservedTermAsIncomplete() throws Exception {
        try (var apps = new S1Applications(directory)) {
            apps.start(null);
            apps.migrateAnalytics();
            var analytics = apps.launch("analytics", Map.of());
            var identity = apps.foundation();
            String path = "/api/v1/dashboard?termId=" + UUID.randomUUID();
            assertEquals("UNAUTHENTICATED", expect(get(analytics.origin(), path, null), 401).required("code").asString());
            assertEquals("INVALID_TOKEN", expect(get(analytics.origin(), path, "invalid"), 401).required("code").asString());
            assertEquals(401, get(analytics.origin(), path,
                    identity.serviceToken("analytics", "enrollment.snapshot.read")).statusCode());
            assertEquals(403, get(analytics.origin(), path, identity.studentToken()).statusCode());
            String academic = identity.academicAdminToken();
            var dashboard = expect(get(analytics.origin(), path, academic), 200);
            assertEquals("INCOMPLETE", dashboard.required("freshnessStatus").asString());
            assertFalse(dashboard.required("snapshotComplete").asBoolean());
            assertFalse(dashboard.has("academic"));
            assertFalse(dashboard.has("financial"));
            assertFalse(dashboard.has("integration"));
            for (String invalid : new String[]{"/api/v1/dashboard", path + "&termId=" + UUID.randomUUID(),
                    "/api/v1/dashboard?termId=1-1-1-1-1", "/api/v1/alerts?size=101", "/api/v1/alerts?status=invalid",
                    "/api/v1/alerts?ruleCode=invalid", "/api/v1/alerts?studentId=" + UUID.randomUUID()}) {
                assertEquals("INVALID_REQUEST", expect(get(analytics.origin(), invalid, academic), 400)
                        .required("code").asString());
            }
            var page = expect(get(analytics.origin(), "/api/v1/alerts?page=9007199254740991&size=100", academic), 200);
            assertEquals(9007199254740991L, page.required("page").asLong());
            assertEquals(0, page.required("totalElements").asLong());
            assertEquals(0, page.required("items").size());
        }
    }
}
