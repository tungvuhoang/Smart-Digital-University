package vn.sdu.analytics.domain;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class AcademicRuleTest {
    @Test
    void includesZeroAndElevenButExcludesTwelveAndAbove() {
        assertTrue(AcademicRule.lowCredits(0,12));
        assertTrue(AcademicRule.lowCredits(11,12));
        assertFalse(AcademicRule.lowCredits(12,12));
        assertFalse(AcademicRule.lowCredits(24,12));
    }

    @Test
    void cohortRequiresExactCardinalityCanonicalIdentifiersAndUtcCaptureTime() {
        var body = new JsonMapper().createObjectNode().put("cohortId","00000000-0000-4000-8000-000000000001")
                .put("asOf","2026-12-12T05:00:00.123456Z").put("totalStudents",0);
        var students = body.putArray("students");
        assertTrue(ActiveCohort.parse(body).members().isEmpty());
        students.addObject().put("studentId","00000000-0000-4000-8000-000000000002");
        assertThrows(IllegalArgumentException.class, () -> ActiveCohort.parse(body));
        body.put("totalStudents",1);
        assertEquals(1,ActiveCohort.parse(body).members().size());
        body.put("asOf","2026-12-12T05:00:00+07:00");
        assertThrows(IllegalArgumentException.class, () -> ActiveCohort.parse(body));
        body.put("asOf","2026-12-12T24:00:00Z");
        assertThrows(java.time.DateTimeException.class, () -> ActiveCohort.parse(body));
    }
}
