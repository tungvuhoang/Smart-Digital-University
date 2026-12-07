package vn.sdu.integration.domain;

import java.nio.charset.StandardCharsets;

public final class AuditReason {
    private AuditReason() {}

    public static boolean valid(String reason) {
        return reason != null && !reason.isEmpty() && reason.indexOf(0) < 0
                && reason.codePointCount(0, reason.length()) <= 1000
                && StandardCharsets.UTF_8.newEncoder().canEncode(reason);
    }
}
