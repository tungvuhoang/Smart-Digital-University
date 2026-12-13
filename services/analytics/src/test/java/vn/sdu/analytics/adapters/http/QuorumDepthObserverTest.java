package vn.sdu.analytics.adapters.http;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.analytics.application.DashboardFreshness;
import vn.sdu.analytics.application.DashboardFreshness.OperationalEvidence;

import static org.junit.jupiter.api.Assertions.*;

class QuorumDepthObserverTest {
    private static final Instant START = Instant.parse("2026-12-12T12:00:00Z");
    private static final String ID = "32a208c219e4438d9c92ea147e486dbc";
    private static final JsonMapper JSON = new JsonMapper();
    private static final String BODY = """
            {"queue":"sdu.analytics.events.v1","vhost":"sdu","ready":0,"unacked":0,
             "observationId":"32a208c219e4438d9c92ea147e486dbc"}
            """;

    @Test
    void usesEarliestPossibleInstantForEmptyBoundary() {
        var sample = QuorumDepthObserver.decode(JSON.readTree(BODY), ID, START, START.plusSeconds(1),
                Duration.ofSeconds(1)).orElseThrow();
        assertTrue(sample.empty());
        assertEquals(START, sample.startedAt());
        var now = START.plusSeconds(60);
        assertEquals(DashboardFreshness.STALE, DashboardFreshness.assess(now, true,
                new OperationalEvidence(true, false, true, now, true, sample.startedAt())));
    }

    @Test
    void rejectsWrongIdentityUncorrelatedOrIncompleteStaleAndInvalidCounts() {
        for (String invalid : new String[]{BODY.replace(ID, "old"), BODY.replace("events", "dlq"),
                BODY.replace("\"sdu\"", "\"other\""), BODY.replace("\"ready\"", "\"other\""),
                BODY.replace(":0", ":-1"), BODY.replace(":0", ":null"), BODY.replace(":0", ":0.5"),
                BODY.replace(":0", ":\"0\""), BODY.replace(":0", ":9223372036854775808")}) {
            assertTrue(QuorumDepthObserver.decode(JSON.readTree(invalid), ID, START, START,
                    Duration.ZERO).isEmpty(), invalid);
        }
        assertTrue(QuorumDepthObserver.decode(JSON.readTree(BODY), ID, START, START.minusSeconds(1),
                Duration.ofSeconds(1)).isEmpty());
        assertTrue(QuorumDepthObserver.decode(JSON.readTree(BODY), ID, START, START.plusSeconds(4),
                Duration.ofSeconds(4)).isEmpty());
        assertTrue(QuorumDepthObserver.decode(JSON.readTree(BODY), ID, START, START,
                Duration.ofSeconds(4)).isEmpty());
    }
}
