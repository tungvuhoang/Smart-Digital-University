package vn.sdu.infrastructure;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RecoveryCheckpoint {
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final String MANIFEST = "manifest.json";

    private RecoveryCheckpoint() {}

    static Path evidenceDirectory(Path runtime) throws IOException {
        String configured = System.getenv("SDU_BATCH_B_EVIDENCE");
        Path base = configured == null ? runtime : Path.of(configured);
        return Files.createDirectory(base.resolve("recovery-" + UUID.randomUUID()));
    }

    static Manifest seal(Path evidence, Instant cut, Instant archiveBoundary, String durable, String pending,
                         List<String> owners, List<String> files) throws Exception {
        Set<String> databases = new LinkedHashSet<>();
        owners.forEach(owner -> databases.add(owner + "_db"));
        var artifacts = new java.util.ArrayList<Artifact>();
        for (String name : files) {
            Path path = artifact(evidence, name);
            artifacts.add(new Artifact(name, Files.size(path), sha256(path)));
        }
        var manifest = evidence.resolve(MANIFEST);
        writeDurably(manifest, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of(
                "cut", cut.toString(), "archiveBoundary", archiveBoundary.toString(), "quiescent", true,
                "databases", databases, "durableEvent", durable, "pendingEvent", pending, "artifacts", artifacts)));
        String digest = sha256(manifest);
        writeDurably(evidence.resolve("manifest.sha256"), digest + "  " + MANIFEST + "\n");
        verify(evidence, digest);
        return new Manifest(Set.copyOf(databases), archiveBoundary, cut, pending, durable, true, Set.copyOf(files), digest);
    }

    static void verify(Path evidence, String expectedManifestHash) throws Exception {
        Path manifest = artifact(evidence, MANIFEST);
        assertEquals(expectedManifestHash, sha256(manifest), "Manifest digest");
        var files = new LinkedHashSet<String>();
        for (var entry : JSON.readTree(manifest.toFile()).required("artifacts")) {
            String name = entry.required("file").asString();
            assertTrue(files.add(name), "Duplicate manifest entry: " + name);
            Path file = artifact(evidence, name);
            assertEquals(entry.required("size").asLong(), Files.size(file), name + " length");
            assertEquals(entry.required("sha256").asString(), sha256(file), name + " SHA-256");
        }
        assertTrue(!files.isEmpty(), "Empty checkpoint inventory");
    }

    private static Path artifact(Path evidence, String name) {
        assertTrue(name.matches("[a-z][a-z0-9_.-]*") && !name.contains(".."), "Unsafe manifest path");
        Path file = evidence.resolve(name);
        assertTrue(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS), "Missing regular artifact: " + name);
        return file;
    }

    static String sha256(Path path) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var stream = Files.newInputStream(path)) {
            byte[] buffer = new byte[16 * 1024];
            for (int read; (read = stream.read(buffer)) != -1;) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static void writeDurably(Path path, String value) throws IOException {
        try (var channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            var bytes = ByteBuffer.wrap(value.getBytes(StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        }
    }

    record Artifact(String file, long size, String sha256) {}

    record Manifest(Set<String> databases, Instant archiveBoundary, Instant cut, String pendingEvent,
                    String durableEvent, boolean quiescent, Set<String> files, String manifestHash) {}
}
