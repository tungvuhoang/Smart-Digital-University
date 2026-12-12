package vn.sdu.analytics.domain;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IntegrationFailureRuleTest {
    @Test
    void matchesOnlyTheFourExactAccountingCodesForEitherFailureStatus() {
        assertTrue(IntegrationFailureRule.failed("FAILED"));
        assertTrue(IntegrationFailureRule.failed("FAILED_NONRETRYABLE"));
        for (String status : List.of("SUCCESS","SUPERSEDED","PENDING","PROCESSING","RETRYING"))
            assertFalse(IntegrationFailureRule.failed(status));
        for (String code : List.of("ACCOUNTING_IDENTITY_CONFLICT","ACCOUNTING_ACCEPTANCE_CONFLICT",
                "IDEMPOTENCY_CONFLICT","INVOICE_ALREADY_POSTED")) {
            assertEquals("CRITICAL",IntegrationFailureRule.severity("ACCOUNTING",code));
            assertEquals("WARNING",IntegrationFailureRule.severity("MOODLE",code));
        }
        for (String code : List.of("UNKNOWN","idempotency_conflict","IDEMPOTENCY_CONFLICT ","ACCOUNTING_UNAVAILABLE"))
            assertEquals("WARNING",IntegrationFailureRule.severity("ACCOUNTING",code));
        assertEquals("WARNING",IntegrationFailureRule.severity("ACCOUNTING",null));
    }
}
