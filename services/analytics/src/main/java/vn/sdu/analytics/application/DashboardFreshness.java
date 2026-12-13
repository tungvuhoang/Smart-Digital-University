package vn.sdu.analytics.application;

import java.time.Instant;

public enum DashboardFreshness {
    INCOMPLETE, STALE, FRESH;

    public static DashboardFreshness assess(Instant asOf, boolean complete, OperationalEvidence evidence) {
        if (!complete || !evidence.baseline()) return INCOMPLETE;
        if (evidence.gap() || !evidence.valid() || evidence.observedAt() == null
                || evidence.observedAt().isAfter(asOf) || evidence.observedAt().plusSeconds(60).isBefore(asOf)) {
            return STALE;
        }
        if (evidence.backlog() && (evidence.lastVerifiedEmptyAt() == null
                || !evidence.lastVerifiedEmptyAt().plusSeconds(60).isAfter(asOf))) {
            return STALE;
        }
        return FRESH;
    }

    public record OperationalEvidence(boolean baseline, boolean gap, boolean valid, Instant observedAt,
                                      boolean backlog, Instant lastVerifiedEmptyAt) {}
}
