package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import static org.junit.jupiter.api.Assertions.*;

class S3GateTest {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Path REPORTS = ROOT.resolve("tests/infrastructure/target");
    private static final List<Integer> REQUIRED_AT = List.of(12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 26,
            61, 62, 63, 64, 65, 66, 67, 68, 70, 71, 72, 73, 74, 75, 76, 77, 78, 79, 80, 81, 82, 83, 84, 85,
            86, 87, 88, 89, 90, 91, 92, 93, 94, 95, 96, 97, 98, 99, 101, 108, 109, 110, 113, 114,
            134, 135, 136, 137, 138, 145, 146, 147, 148, 149, 151, 152, 153, 154, 156, 157, 158, 159);

    @Test
    void requiresVerifiedPredecessorsAndRunnableS3AcceptanceEvidence() throws Exception {
        assertEquals(-1, Files.mismatch(ROOT.resolve(".specify/memory/constitution.md"),
                ROOT.resolve("specs/constitution.md")));
        var tasks = Files.readAllLines(ROOT.resolve("specs/002-s3-camel-esb/tasks.md"));
        var evidence = Files.readAllLines(ROOT.resolve("docs/runbooks/task-evidence.md"));
        for (int number = 62; number <= 73; number++) {
            String id = String.format(Locale.ROOT, "T-%03d", number);
            assertTrue(tasks.stream().anyMatch(line -> line.startsWith("- [x] " + id + " ")), id + " completion");
            String prefix = "## " + id + " — ";
            assertTrue(evidence.stream().filter(line -> line.startsWith(prefix)).findFirst()
                    .filter(line -> line.substring(prefix.length()).matches("(?:S3 )?(?:Batch [0-9][A-Z]? )?PASS(?: ·.*)?"))
                    .isPresent(), id + " latest evidence");
        }

        var reports = new HashMap<String, Element>();
        var traced = new TreeSet<Integer>();
        var deferrals = new HashMap<String, String>();
        var handoff = Files.readAllLines(ROOT.resolve("docs/runbooks/s3-acceptance.md"));
        assertTrue(handoff.contains("P0/P1 đang mở: 0."));
        assertTrue(handoff.contains("Normative blockers đang mở: 0."));
        for (String line : handoff) {
            if (!line.startsWith("| AT-")) continue;
            var columns = line.split("\\|", -1);
            assertEquals(6, columns.length, line);
            String ids = columns[1].strip();
            String mapping = columns[3].strip();
            assertFalse(columns[4].isBlank(), ids + " assertion");
            if (columns[2].strip().equals("DEFERRED")) {
                assertNull(deferrals.put(ids, mapping), ids);
                continue;
            }
            assertTrue(List.of("PASS", "PARTIAL", "PENDING").contains(columns[2].strip()), ids);
            for (String id : ids.split(", ")) {
                assertTrue(id.matches("AT-[0-9]{2,3}"), id);
                assertTrue(traced.add(Integer.parseInt(id.substring(3))), "Duplicate AT " + id);
            }
            assertFalse(mapping.isBlank(), ids + " report mapping");
            for (String report : mapping.split(", ")) requireReport(reports, report);
        }
        assertEquals(new TreeSet<>(REQUIRED_AT), traced);
        assertEquals(Map.of("AT-141", "S4", "AT-111, AT-160", "S5"), deferrals);

        for (String report : List.of("S2GateTest", "ConstitutionMirrorTest", "ContractInventoryTest",
                "OpenApiContractTest", "EventContractTest", "SoapContractTest", "DatabaseIsolationIT", "KeycloakIT",
                "RabbitTopologyIT", "IntegrationSchemaIT", "FoundationSmokeIT", "CoreAcceptanceIT",
                "CoreRecoveryIT#expiredOutboxAfterRestart", "CoreRecoveryIT#repairsIntegrationBindingAndReplaysTheOriginalEnrollmentArchive",
                "MoodleRuntimeAcceptance#realEnrollmentCreationsAndCancellationSurviveTheMoodleOutage",
                "MoodleRuntimeAcceptance#healthyCoreCommitsReachRealMoodleAndAccountingWithinTheS3Budget",
                "MoodleReconciliationRuntimeAcceptance#periodicMoodleDriftAndExhaustedReadBackUseRealMembershipAndVisibility",
                "AccountingAdapterIT#billingCommitsDuringActualOutageAndEsbPostsOnceAfterRestart",
                "IntegrationOutboxIT#retriesUnchangedStatusEventAfterRealBrokerConfirmTimesOut",
                "IntegrationInboxIT#redeliversOnBothSidesOfCommitAndKeepsOneEffect",
                "IntegrationInboxIT#concurrentConsumersSerializePairVersions",
                "ComposeSmokeIT#s3ProfileStartsPrivateIntegrationAndAccounting",
                "RestartPersistenceIT#s3RestartsDurableWorkAndLedgerWhileCoreRuns")) {
            requireReport(reports, report);
        }
        RequiredTestReports.requireSuites(ROOT.resolve("tests/infrastructure"), "IT", "failsafe-reports");
    }

    private static void requireReport(Map<String, Element> reports, String reference) throws Exception {
        assertTrue(reference.matches("[A-Za-z][A-Za-z0-9]*(Test|IT|Acceptance)(#[A-Za-z][A-Za-z0-9]*)?"), reference);
        String[] parts = reference.split("#", 2);
        String name = parts[0];
        if (!reports.containsKey(name)) {
            String phase = name.endsWith("Test") ? "surefire" : "failsafe";
            reports.put(name, RequiredTestReports.requirePassed(
                    REPORTS.resolve(phase + "-reports/TEST-vn.sdu.infrastructure." + name + ".xml")));
        }
        if (parts.length == 2) {
            var cases = reports.get(name).getElementsByTagName("testcase");
            for (int i = 0; i < cases.getLength(); i++) {
                if (parts[1].equals(((Element) cases.item(i)).getAttribute("name"))) return;
            }
            fail("Missing acceptance test case " + reference);
        }
    }
}
