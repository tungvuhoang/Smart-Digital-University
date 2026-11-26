package vn.sdu.infrastructure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class ConstitutionMirrorTest {
    @Test
    void identicalBytes() throws IOException {
        Path root = Path.of(System.getProperty("sdu.repository.root"));
        byte[] canonical = Files.readAllBytes(root.resolve(".specify/memory/constitution.md"));
        byte[] mirror = Files.readAllBytes(root.resolve("specs/constitution.md"));

        assertArrayEquals(canonical, mirror, "The constitution mirror must be byte-identical");
    }
}
