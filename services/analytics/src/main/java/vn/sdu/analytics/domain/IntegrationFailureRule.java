package vn.sdu.analytics.domain;

import java.util.Set;

public final class IntegrationFailureRule {
    private static final Set<String> CRITICAL_CODES = Set.of("ACCOUNTING_IDENTITY_CONFLICT",
            "ACCOUNTING_ACCEPTANCE_CONFLICT", "IDEMPOTENCY_CONFLICT", "INVOICE_ALREADY_POSTED");

    private IntegrationFailureRule() {}

    public static boolean failed(String status) {
        return "FAILED".equals(status) || "FAILED_NONRETRYABLE".equals(status);
    }

    public static String severity(String target, String code) {
        return "ACCOUNTING".equals(target) && code != null && CRITICAL_CODES.contains(code) ? "CRITICAL" : "WARNING";
    }
}
