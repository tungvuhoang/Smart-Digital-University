package vn.sdu.analytics.application;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import vn.sdu.analytics.application.DashboardFreshness.OperationalEvidence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static vn.sdu.analytics.application.DashboardFreshness.*;

class DashboardFreshnessTest {
    private static final Instant NOW = Instant.parse("2026-12-12T08:00:00Z");

    @Test
    void incompleteTakesPrecedenceOverOperationAndIntegrityFailure() {
        assertEquals(INCOMPLETE, assess(NOW, true, new OperationalEvidence(false, false, true, NOW, false, NOW)));
        assertEquals(INCOMPLETE, assess(NOW, false, new OperationalEvidence(true, true, false, NOW, true, null)));
    }

    @Test
    void requiresAValidRecentSampleAndAConservativeBoundForNonemptyBacklog() {
        assertEquals(FRESH, assess(NOW, true, new OperationalEvidence(true, false, true, NOW.minusSeconds(60), false, null)));
        assertEquals(STALE, assess(NOW, true, new OperationalEvidence(true, false, true, NOW.minusSeconds(61), false, null)));
        assertEquals(STALE, assess(NOW, true, new OperationalEvidence(true, true, true, NOW, false, NOW)));
        assertEquals(STALE, assess(NOW, true, new OperationalEvidence(true, false, false, NOW, false, NOW)));
        assertEquals(STALE, assess(NOW, true, new OperationalEvidence(true, false, true, NOW, true, null)));
        assertEquals(STALE, assess(NOW, true, new OperationalEvidence(true, false, true, NOW, true, NOW.minusSeconds(60))));
        assertEquals(FRESH, assess(NOW, true, new OperationalEvidence(true, false, true, NOW, true, NOW.minusSeconds(59))));
    }
}
