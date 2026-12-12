package vn.sdu.analytics.domain;

import java.time.Instant;

public final class OverduePaymentRule {
    private OverduePaymentRule() {}

    public static boolean applies(String status, Instant dueAt, Instant evaluatedAt) {
        return "ISSUED".equals(status) && !evaluatedAt.isBefore(dueAt);
    }
}
