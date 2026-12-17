package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FullSystemPerformanceIT {
    @TempDir Path directory;

    @Test
    void contentionAndRemoteConvergenceUnderConcurrentFullSystemTraffic() throws Exception {
        Path evidence = S5PerformanceFixture.evidenceDirectory();
        try (var fixture = new S5PerformanceFixture(directory, evidence)) {
            fixture.startAndWarmUp();
            var healthy = fixture.measure(50, 50);
            var lastSeat = fixture.measure(100, 1);
            assertAll(
                    () -> assertWindow(healthy, 50, 50, 0),
                    () -> assertWindow(lastSeat, 100, 1, 99),
                    () -> assertTrue(healthy.p95Nanos() < Duration.ofSeconds(2).toNanos(), "AT-25/112 Healthy-50 p95"),
                    () -> assertEquals(70, healthy.expectedTasks(), "50 ENROL plus the reference 5/5/10"),
                    () -> assertTrue(healthy.withinBudget() * 100 >= healthy.expectedTasks() * 95,
                            "AT-113 valid expected population under 60 seconds from core commit"),
                    () -> assertEquals(20, healthy.referenceTasks(), "S3 reference mix"),
                    fixture::fault);
            Files.writeString(evidence.resolve("oracle-passed.txt"), "AT-02/25/112/113\n");
        }
    }

    private static void assertWindow(S5PerformanceWindow.Measurement window, int requests, int accepted, int full) {
        var attempts = window.registrationAttempts();
        assertEquals(requests, attempts.size());
        assertEquals(accepted, attempts.stream().filter(attempt -> attempt.status() == 201).count());
        assertEquals(full, attempts.stream().filter(attempt ->
                attempt.status() == 409 && "SECTION_FULL".equals(attempt.code())).count());
        assertEquals(0, window.connectionRejections());
        assertTrue(window.overlap().values().stream().allMatch(Boolean::booleanValue), window.overlap()::toString);
        assertEquals(List.of(accepted, accepted, accepted * 3, accepted, accepted), window.coreEffects(),
                "Seat, ACTIVE registration, credit, outbox and successful registration audit counts");
    }
}
