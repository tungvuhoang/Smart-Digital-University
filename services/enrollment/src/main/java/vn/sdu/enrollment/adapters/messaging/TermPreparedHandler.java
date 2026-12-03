package vn.sdu.enrollment.adapters.messaging;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

final class TermPreparedHandler implements InboxHandler {
    private static final String MANIFEST_CONFLICT = "IMMUTABLE_MANIFEST_CONFLICT";
    private final JdbcOperations jdbc;
    private final TermReadiness readiness;

    TermPreparedHandler(JdbcOperations jdbc) {
        this.jdbc = jdbc;
        readiness = new TermReadiness(jdbc);
    }

    @Override
    public void apply(InboxEvent event) {
        prepare(event).run();
    }

    @Override
    public Runnable prepare(InboxEvent event) {
        Manifest manifest = Manifest.read(event.data());
        UUID term = event.termId();
        boolean present = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM enrollment_terms WHERE term_id=?)",
                Boolean.class, term);
        if (present) validateStored(event, manifest);
        return () -> {
            if (!present) insertManifest(term, manifest);
            readiness.quarantineConflictingProjections(event);
            readiness.evaluate(event);
        };
    }

    private void insertManifest(UUID term, Manifest manifest) {
        jdbc.update("""
                INSERT INTO enrollment_terms (term_id,lifecycle_status,lifecycle_version,manifest_version,manifest_hash,
                    registration_open_at,registration_close_at,payment_due_at,fee_policy_id,unit_price_vnd,
                    expected_section_count)
                VALUES (?,'PREPARING',1,?,?,?,?,?,?,?,?)
                """, term, manifest.version(), manifest.hash(), manifest.open(), manifest.close(), manifest.due(),
                manifest.feePolicyId(), manifest.unitPrice(), manifest.sections().size());
        var rows = new ArrayList<Object[]>(manifest.sections().size());
        for (var section : manifest.sections()) {
            rows.add(new Object[] {term, section.id(), section.version(), section.hash()});
        }
        jdbc.batchUpdate("""
                INSERT INTO term_manifest_sections (term_id,section_id,expected_version,expected_snapshot_hash)
                VALUES (?,?,?,?)
                """, rows);
    }

    private void validateStored(InboxEvent event, Manifest manifest) {
        boolean matches = jdbc.queryForObject("""
                SELECT manifest_version=? AND manifest_hash=? AND registration_open_at=?
                    AND registration_close_at=? AND payment_due_at=? AND fee_policy_id=? AND unit_price_vnd=?
                    AND expected_section_count=? AND NOT EXISTS (
                        SELECT 1 FROM inbox_events WHERE consumer_name=? AND producer=? AND aggregate_type=?
                            AND aggregate_id=enrollment_terms.term_id AND event_id<>? AND outcome='APPLIED'
                            AND data_hash<>?
                    )
                FROM enrollment_terms WHERE term_id=?
                """, Boolean.class, manifest.version(), manifest.hash(), manifest.open(), manifest.close(), manifest.due(),
                manifest.feePolicyId(), manifest.unitPrice(), manifest.sections().size(), InboxEventValidator.QUEUE,
                event.producer(), event.aggregateType(), event.eventId(), event.dataHash(), event.termId());
        if (!matches) throw new Rejected(MANIFEST_CONFLICT);
        var stored = jdbc.query("""
                SELECT section_id,expected_version,expected_snapshot_hash FROM term_manifest_sections
                WHERE term_id=? ORDER BY section_id
                """, (row, index) -> new ExpectedSection(row.getObject(1, UUID.class), row.getLong(2), row.getString(3)),
                event.termId());
        if (!stored.equals(manifest.sections())) throw new Rejected(MANIFEST_CONFLICT);
    }

    @Override
    public void validateIgnored(InboxEvent event) {
        Manifest.read(event.data());
    }

    @Override
    public void recordRejection(InboxEvent event, String reason) {
        if (!MANIFEST_CONFLICT.equals(reason) && !"AGGREGATE_VERSION_CONFLICT".equals(reason)
                && !"EVENT_ID_CONFLICT".equals(reason)) return;
        InboxProcessor.lockTerm(jdbc, event.termId());
        readiness.block(event.termId(), "TERM", event.termId(), reason, event.eventId(), event.envelopeHash());
    }

    private record ExpectedSection(UUID id, long version, String hash) {}

    private record Manifest(long version, String hash, OffsetDateTime open, OffsetDateTime close, OffsetDateTime due,
                            UUID feePolicyId, long unitPrice, List<ExpectedSection> sections) {
        static Manifest read(JsonNode data) {
            var open = OffsetDateTime.parse(data.required("registrationOpenAt").asString());
            var close = OffsetDateTime.parse(data.required("registrationCloseAt").asString());
            var due = OffsetDateTime.parse(data.required("paymentDueAt").asString());
            if (!open.isBefore(close) || !close.isBefore(due)) throw new Rejected("INVALID_MANIFEST_WINDOW");

            var entries = data.required("expectedSections").valueStream()
                    .sorted(Comparator.comparing(section -> section.required("sectionId").asString())).toList();
            var sections = entries.stream().map(section -> new ExpectedSection(
                    UUID.fromString(section.required("sectionId").asString()),
                    section.required("snapshotVersion").asLong(), section.required("snapshotHash").asString())).toList();
            if (sections.stream().map(ExpectedSection::id).distinct().count() != sections.size()) {
                throw new Rejected("DUPLICATE_MANIFEST_SECTION");
            }

            var input = (ObjectNode) data.deepCopy();
            input.remove(List.of("manifestHash", "feePolicy"));
            var sorted = input.putArray("expectedSections");
            entries.forEach(sorted::add);
            String hash = data.required("manifestHash").asString();
            if (!hash.equals(InboxEventValidator.canonicalHash(input))) throw new Rejected("MANIFEST_HASH_MISMATCH");

            // The inbox schema requires complete, positive-version VND/FROZEN evidence from Catalog.
            var fee = data.required("feePolicy");
            return new Manifest(data.required("manifestVersion").asLong(), hash, open, close, due,
                    UUID.fromString(fee.required("feePolicyId").asString()), fee.required("unitPriceVnd").asLong(), sections);
        }
    }
}
