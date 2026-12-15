package vn.sdu.infrastructure;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MoodleTestTargetTest {
    @Test
    void defaultsPreserveTheS3Fixture() {
        var target = MoodleTestTarget.from(null, null);
        assertEquals(Path.of("infra/moodle/.env.runtime"), target.runtimeDirectory(Path.of("")));
        assertEquals(URI.create("http://127.0.0.1:18880"), target.origin());
        assertEquals("sdu-s3-moodle_frontend", target.network());
        assertEquals(List.of("docker", "compose", "-p", "sdu-s3-moodle", "-f", Path.of("infra/moodle/compose.yaml").toString()),
                target.compose(Path.of("")));
    }

    @Test
    void usesOneS5TargetForCredentialsRequestsNetworkAndComposeActions() {
        var target = MoodleTestTarget.from("sdu-s5-batch-a", "18881");
        assertEquals(Path.of("infra/moodle/.env.runtime-sdu-s5-batch-a"), target.runtimeDirectory(Path.of("")));
        assertEquals(URI.create("http://127.0.0.1:18881"), target.origin());
        assertEquals("sdu-s5-batch-a_frontend", target.network());
        assertEquals(List.of("docker", "compose", "-p", "sdu-s5-batch-a", "-f", Path.of("infra/moodle/compose.yaml").toString()),
                target.compose(Path.of("")));
    }

    @Test
    void rejectsIncompleteOrConflictingS5Targets() {
        assertThrows(IllegalArgumentException.class, () -> MoodleTestTarget.from("sdu-s5-batch-a", null));
        assertThrows(IllegalArgumentException.class, () -> MoodleTestTarget.from(null, "18881"));
        assertThrows(IllegalArgumentException.class, () -> MoodleTestTarget.from("sdu-s5-batch-a", "18880"));
        assertThrows(IllegalArgumentException.class, () -> MoodleTestTarget.from("sdu-s3-moodle", "18881"));
        assertThrows(IllegalArgumentException.class, () -> MoodleTestTarget.from("sdu-s5-../moodle", "18881"));
        assertThrows(IllegalArgumentException.class, () -> MoodleTestTarget.from("sdu-s5-batch-a", "65536"));
    }
}
