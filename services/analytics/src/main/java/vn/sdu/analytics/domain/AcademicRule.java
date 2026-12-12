package vn.sdu.analytics.domain;

public final class AcademicRule {
    private AcademicRule() {}

    public static boolean lowCredits(int activeCredits, int threshold) {
        return activeCredits < threshold;
    }
}
