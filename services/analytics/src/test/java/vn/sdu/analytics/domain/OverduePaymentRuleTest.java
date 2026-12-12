package vn.sdu.analytics.domain;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OverduePaymentRuleTest {
    @Test
    void appliesAtDueAtAndOnlyToIssuedInvoices() {
        var due = Instant.parse("2026-12-12T00:00:00Z");
        assertFalse(OverduePaymentRule.applies("ISSUED",due,due.minusNanos(1000)));
        assertTrue(OverduePaymentRule.applies("ISSUED",due,due));
        assertTrue(OverduePaymentRule.applies("ISSUED",due,due.plusNanos(1000)));
        for (String status : new String[]{"PAID","VOID","DRAFT"})
            assertFalse(OverduePaymentRule.applies(status,due,due.plusSeconds(1)));
    }
}
