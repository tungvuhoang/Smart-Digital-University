package vn.sdu.infrastructure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QualityGateTest {
    @TempDir
    Path reports;

    @Test
    void noSkippedRequiredSuite() throws Exception {
        Path report = reports.resolve("TEST-example.RequiredIT.xml");
        assertThrows(IOException.class, () -> RequiredTestReports.requirePassed(report));
        Files.writeString(report, "<testsuite tests=\"0\" skipped=\"0\" failures=\"0\" errors=\"0\"/>");
        assertThrows(IllegalStateException.class, () -> RequiredTestReports.requirePassed(report));
        Files.writeString(report, "<testsuite tests=\"2\" skipped=\"1\" failures=\"0\" errors=\"0\"/>");
        assertThrows(IllegalStateException.class, () -> RequiredTestReports.requirePassed(report));
        Files.writeString(report, "<testsuite tests=\"2\" skipped=\"0\" failures=\"0\" errors=\"0\"/>");
        assertDoesNotThrow(() -> RequiredTestReports.requirePassed(report));
    }
}
