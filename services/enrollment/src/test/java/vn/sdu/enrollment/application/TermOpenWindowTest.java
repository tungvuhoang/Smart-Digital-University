package vn.sdu.enrollment.application;

import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TermOpenWindowTest {
    private final OffsetDateTime open = OffsetDateTime.parse("2026-12-01T01:00:00Z");
    private final OffsetDateTime close = open.plusHours(1);

    @Test
    void openingAtFirstMicrosecondIsAllowed() {
        assertDoesNotThrow(() -> TermOpenService.verifyWindow(open, open, close));
        assertEquals("REGISTRATION_NOT_OPEN", assertThrows(TermOpenService.Rejected.class,
                () -> TermOpenService.verifyWindow(open.minusNanos(1000), open, close)).code());
    }

    @Test
    void openingAtClosingMicrosecondIsRejected() {
        assertDoesNotThrow(() -> TermOpenService.verifyWindow(close.minusNanos(1000), open, close));
        assertEquals("REGISTRATION_CLOSED", assertThrows(TermOpenService.Rejected.class,
                () -> TermOpenService.verifyWindow(close, open, close)).code());
    }
}
