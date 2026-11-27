package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class S0GateTest {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));

    @Test
    void requiredEvidenceExists() throws Exception {
        String tasks = Files.readString(ROOT.resolve("specs/s0-s1/tasks.md"));
        String evidence = Files.readString(ROOT.resolve("docs/runbooks/task-evidence.md"));
        for (int number = 1; number <= 13; number++) {
            String task = String.format(Locale.ROOT, "T-%03d", number);
            assertTrue(tasks.lines().anyMatch(line -> line.startsWith("- [x] **" + task + " |")),
                    "Prerequisite " + task + " must be complete");
            String latest = latestSection(evidence, task);
            assertTrue(latest.startsWith("PASS"), task + " latest evidence must be PASS");
        }
        assertTrue(latestSection(evidence, "T-011").contains("Moodle runtime verification: DEFERRED TO S3"));
        assertTrue(latestSection(evidence, "T-012").contains("ContractInventoryTest"));
        assertTrue(latestSection(evidence, "T-013").contains("AT-111 **DEFERRED TO S5**"));
    }

    private static String latestSection(String evidence, String task) {
        var section = Pattern.compile("^## " + task + " — (.*?)(?=^## |\\z)",
                Pattern.MULTILINE | Pattern.DOTALL).matcher(evidence);
        assertTrue(section.find(), "Missing task evidence for " + task);
        return section.group(1);
    }
}
