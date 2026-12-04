package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class S1GateTest {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Path INFRA = ROOT.resolve("tests/infrastructure");
    private static final Path RUNBOOKS = ROOT.resolve("docs/runbooks");

    @Test
    void requiredEvidenceAndNoSkippedTests() throws Exception {
        var tasks = Files.readAllLines(ROOT.resolve("specs/s0-s1/tasks.md"));
        var evidence = Files.readAllLines(RUNBOOKS.resolve("task-evidence.md"));
        for (int number = 1; number <= 42; number++) {
            String id = String.format(Locale.ROOT, "T-%03d", number);
            assertTrue(tasks.stream().anyMatch(line -> line.startsWith("- [x] **" + id + " |")), id + " completion");
            String prefix = "## " + id + " — ";
            var latest = evidence.stream().filter(line -> line.startsWith(prefix)).findFirst();
            assertTrue(latest.filter(line -> line.startsWith(prefix + "PASS")).isPresent(), id + " latest evidence");
        }
        assertEquals(-1, Files.mismatch(ROOT.resolve(".specify/memory/constitution.md"), ROOT.resolve("specs/constitution.md")));
        for (String filename : List.of("version-matrix.md", "bootstrap.md", "backup-restore.md", "moodle-bootstrap.md",
                "core-messaging-recovery.md", "performance-s1.md", "s1-acceptance.md")) {
            assertFalse(Files.readString(RUNBOOKS.resolve(filename)).isBlank(), filename);
        }
        var handoff = Files.readAllLines(RUNBOOKS.resolve("s1-acceptance.md"));
        requireDeferral(handoff, "AT-08", "DEFERRED TO S2");
        requireDeferral(handoff, "AT-13", "DEFERRED TO S2", "DEFERRED TO S3");

        RequiredTestReports.requireSuites(ROOT.resolve("apps/gateway"), "Test", "surefire-reports");
        RequiredTestReports.requireSuites(ROOT.resolve("services/student"), "IT", "failsafe-reports");
        for (String service : List.of("catalog", "enrollment")) {
            RequiredTestReports.main(new String[]{ROOT.resolve("services/" + service).toString()});
        }
        RequiredTestReports.requireSuites(INFRA, "IT", "failsafe-reports");
        for (String name : List.of("S0GateTest", "ConstitutionMirrorTest", "ContractInventoryTest", "OpenApiContractTest",
                "EventContractTest", "SoapContractTest", "MoodleRestContractTest", "QualityGateTest", "VersionPolicyTest")) {
            requireInfrastructureReport("surefire-reports", name);
        }
        for (String name : List.of("CatalogAdminIT$PrepareIT", "CatalogAdminIT$SectionIT", "CatalogAdminIT$SectionPublishIT",
                "RabbitTopologyIT$TopologyContractIT", "StudentApiIT$RegistrationEndpointIT", "StudentApiIT$StudentClientIT",
                "TermOpenIT$TermCloseEndpointIT", "TermOpenIT$CatalogReadIT")) {
            requireInfrastructureReport("failsafe-reports", name);
        }
        checkPerformance("healthy", 50, 50, 0);
        checkPerformance("last-seat", 100, 1, 99);
    }

    private static void requireDeferral(List<String> report, String id, String... deferred) {
        String row = report.stream().filter(line -> line.startsWith("| " + id + " | PARTIAL |"))
                .findFirst().orElseThrow(() -> new AssertionError(id + " must be recorded as PARTIAL"));
        for (String status : deferred) assertTrue(row.contains(status), id + " " + status);
    }

    private static void requireInfrastructureReport(String directory, String test) throws Exception {
        RequiredTestReports.requirePassed(INFRA.resolve("target/" + directory + "/TEST-vn.sdu.infrastructure." + test + ".xml"));
    }

    private static void checkPerformance(String mode, int requests, int accepted, int rejected) throws Exception {
        var result = new JsonMapper().readTree(INFRA.resolve("target/performance/" + mode + ".json").toFile());
        assertEquals(mode, result.required("mode").asString());
        assertEquals(requests, result.required("clients").asInt());
        var metrics = result.required("metrics");
        assertEquals(requests, count(metrics, "http_reqs"));
        assertEquals(accepted, count(metrics, "accepted_registrations"));
        assertEquals(rejected, count(metrics, "business_rejections"));
        assertEquals(0, count(metrics, "unexpected_failures"));
        assertTrue(metrics.required("registration_start_offset").required("max").asDouble()
                < metrics.required("registration_end_offset").required("min").asDouble());
        if ("healthy".equals(mode)) {
            double p95 = metrics.required("registration_round_trip").required("p(95)").asDouble();
            assertTrue(p95 > 0 && p95 < 2_000, "Healthy registration p95 in milliseconds: " + p95);
        }
    }

    private static int count(JsonNode metrics, String name) {
        return metrics.required(name).required("count").asInt();
    }
}
