package vn.sdu.analytics.application;

import java.util.Arrays;
import java.util.List;

public enum AnalyticsVisibility {
    ACADEMIC_ADMIN("LOW_CREDITS"),
    FINANCE_ADMIN("OVERDUE_PAYMENT"),
    SYSTEM_ADMIN("INTEGRATION_FAILURE");

    private final String rule;

    AnalyticsVisibility(String rule) {
        this.rule = rule;
    }

    public String rule() {
        return rule;
    }

    public static List<AnalyticsVisibility> allowed(Object roles) {
        if (!(roles instanceof List<?> names)) return List.of();
        return Arrays.stream(values()).filter(role -> names.contains(role.name())).toList();
    }

    public static boolean validRule(String rule) {
        return Arrays.stream(values()).anyMatch(role -> role.rule.equals(rule));
    }
}
