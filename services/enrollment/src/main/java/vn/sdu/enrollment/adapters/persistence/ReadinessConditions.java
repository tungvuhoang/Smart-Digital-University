package vn.sdu.enrollment.adapters.persistence;

public final class ReadinessConditions {
    // Both lifecycle transitions use this predicate while holding the exclusive term row lock.
    public static final String COMPLETE = """
            t.expected_section_count=(SELECT count(*) FROM term_manifest_sections m WHERE m.term_id=t.term_id)
            AND NOT EXISTS (
                SELECT 1 FROM term_manifest_sections m
                LEFT JOIN catalog_projection p ON p.term_id=m.term_id AND p.section_id=m.section_id
                LEFT JOIN seat_ledger l ON l.section_id=p.section_id AND l.capacity=p.capacity
                WHERE m.term_id=t.term_id AND (p.section_id IS NULL OR p.snapshot_version<>m.expected_version
                    OR p.snapshot_hash<>m.expected_snapshot_hash OR l.section_id IS NULL OR l.used_seats<>0
                    OR NOT EXISTS (SELECT 1 FROM catalog_schedule_projection s WHERE s.section_id=p.section_id))
            )
            AND NOT EXISTS (
                SELECT 1 FROM catalog_projection p WHERE p.term_id=t.term_id AND NOT EXISTS (
                    SELECT 1 FROM term_manifest_sections m WHERE m.term_id=t.term_id AND m.section_id=p.section_id
                )
            )
            """;
    public static final String BLOCKED = """
            EXISTS (SELECT 1 FROM integrity_blocks b WHERE b.term_id=t.term_id AND b.resolved_at IS NULL)
            """;

    private ReadinessConditions() {}
}
