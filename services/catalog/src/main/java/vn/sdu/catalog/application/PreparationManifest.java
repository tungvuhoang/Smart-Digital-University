package vn.sdu.catalog.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.catalog.domain.CatalogRecords.ManifestSection;
import vn.sdu.catalog.domain.CatalogRecords.Term;

record PreparationManifest(UUID termId, long manifestVersion, String registrationOpenAt,
                           String registrationCloseAt, String paymentDueAt, List<ManifestSection> expectedSections) {
    private static final JsonMapper JSON = new JsonMapper();

    static PreparationManifest create(Term term, List<ManifestSection> sections) {
        return new PreparationManifest(term.id(), 1, term.openAt().toInstant().toString(),
                term.closeAt().toInstant().toString(), term.paymentDueAt().toInstant().toString(), List.copyOf(sections));
    }

    String json() {
        return json(fields());
    }

    static PreparationManifest restore(Term term) {
        try {
            var stored = JSON.readTree(term.manifestPayload());
            var rows = stored.path("expectedSections");
            if (term.manifestVersion() != 1 || !rows.isArray() || rows.isEmpty() || rows.size() > 1000) {
                throw CatalogFailure.RESOURCE_INTEGRITY_BLOCKED.rejection();
            }
            var expected = JSON.treeToValue(rows, ManifestSection[].class);
            var manifest = create(term, List.of(expected));
            String canonical = manifest.json();
            if (!stored.equals(JSON.readTree(canonical)) || !hash(canonical).equals(term.manifestHash())) {
                throw CatalogFailure.RESOURCE_INTEGRITY_BLOCKED.rejection();
            }
            return manifest;
        } catch (JacksonException | IllegalArgumentException | NullPointerException malformed) {
            throw CatalogFailure.RESOURCE_INTEGRITY_BLOCKED.rejection();
        }
    }

    TreeMap<String, Object> fields() {
        // Section IDs arrive in UUID order from PostgreSQL. Keys and values use ASCII and safe integers.
        return new TreeMap<>(Map.of(
                "termId", termId.toString(),
                "manifestVersion", manifestVersion,
                "registrationOpenAt", registrationOpenAt,
                "registrationCloseAt", registrationCloseAt,
                "paymentDueAt", paymentDueAt,
                "expectedSections", expectedSections.stream().map(section -> new TreeMap<>(Map.of(
                        "sectionId", section.sectionId().toString(),
                        "snapshotVersion", section.snapshotVersion(),
                        "snapshotHash", section.snapshotHash()))).toList()));
    }

    static String hash(String canonical) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    static String jobMetadata(UUID jobId) {
        return json(Map.of("jobId", jobId.toString()));
    }

    static String json(Object value) {
        return JSON.writeValueAsString(value);
    }
}
