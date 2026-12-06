package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class S2GateTest {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Path INFRA = ROOT.resolve("tests/infrastructure");
    private static final Path RUNBOOKS = ROOT.resolve("docs/runbooks");
    private static final List<Integer> REQUIRED_AT = List.of(8, 10, 11, 12, 13, 22, 23,
            48, 49, 50, 51, 52, 53, 54, 55, 56, 57, 58, 59, 60, 61, 62, 63, 64, 65, 66, 67, 68,
            69, 70, 71, 72, 73, 74, 75, 76, 98, 99, 102, 109, 110, 127, 128, 129, 130, 131,
            133, 139, 140, 144, 145, 148, 149, 155, 156, 157, 159);

    @Test
    void requiresVerifiedPredecessorsAndCurrentAcceptanceReports() throws Exception {
        assertEquals(-1, Files.mismatch(ROOT.resolve(".specify/memory/constitution.md"), ROOT.resolve("specs/constitution.md")));
        var tasks = Files.readAllLines(ROOT.resolve("specs/001-s2-billing/tasks.md"));
        var evidence = Files.readAllLines(RUNBOOKS.resolve("task-evidence.md"));
        for (int number = 44; number <= 60; number++) {
            String id = String.format(Locale.ROOT, "T-%03d", number);
            assertTrue(tasks.stream().anyMatch(line -> line.startsWith("- [x] " + id + " ")), id + " completion");
            String prefix = "## " + id + " — ";
            var newest = evidence.stream().filter(line -> line.startsWith(prefix)).findFirst();
            assertTrue(newest.filter(line -> line.startsWith(prefix + "PASS")).isPresent(), id + " latest evidence");
        }

        Path handoff = RUNBOOKS.resolve("s2-acceptance.md");
        assertTrue(Files.isRegularFile(handoff), "S2 acceptance handoff is required");
        var handoffLines = Files.readAllLines(handoff);
        assertTrue(handoffLines.contains("P0/P1 đang mở: 0."), "Open P0/P1 stop the S2 gate");
        var rows = new HashMap<String, String[]>();
        for (String line : handoffLines) {
            if (!line.startsWith("| AT-")) continue;
            String[] columns = line.split("\\|", -1);
            assertEquals(6, columns.length, line);
            assertNull(rows.put(columns[1].strip(), columns), "Duplicate AT row: " + columns[1]);
        }
        for (int number : REQUIRED_AT) {
            String id = String.format(Locale.ROOT, "AT-%02d", number);
            var row = rows.get(id);
            assertNotNull(row, id + " traceability");
            assertFalse(row[2].isBlank(), id + " verified scope");
            assertFalse(row[3].isBlank(), id + " report mapping");
            for (String report : row[3].strip().split(",\\s*")) requireReport(report);
            switch (number) {
                case 13 -> assertEquals("S3 Camel", row[4].strip(), id);
                case 59, 144 -> assertEquals("S4 Analytics", row[4].strip(), id);
                default -> assertEquals("—", row[4].strip(), id);
            }
        }
        var accounting = rows.get("AT-158");
        assertNotNull(accounting, "AT-158 deferral");
        assertEquals("DEFERRED", accounting[2].strip());
        assertEquals("—", accounting[3].strip());
        assertEquals("S3 Accounting thật", accounting[4].strip());

        for (String report : List.of("S1GateTest", "ConstitutionMirrorTest", "ContractInventoryTest", "OpenApiContractTest",
                "EventContractTest", "DatabaseIsolationIT", "BillingDraftSchemaIT", "BillingFinalizationSchemaIT",
                "BillingPaymentSchemaIT", "BillingOwnershipIT", "BillingGatewayIT", "BillingAcceptanceIT",
                "BillingMessagingRecoveryIT", "BillingFinalizationRecoveryIT", "ComposeSmokeIT", "FoundationSmokeIT")) {
            requireReport(report);
        }
        RequiredTestReports.requireSuites(INFRA, "IT", "failsafe-reports");
    }

    private static void requireReport(String report) throws Exception {
        assertTrue(report.matches("[A-Za-z][A-Za-z0-9]*(Test|IT)(\\$[A-Za-z][A-Za-z0-9]*IT)?"), report);
        String directory = report.endsWith("Test") ? "surefire-reports" : "failsafe-reports";
        RequiredTestReports.requirePassed(INFRA.resolve("target/" + directory + "/TEST-vn.sdu.infrastructure." + report + ".xml"));
    }
}
