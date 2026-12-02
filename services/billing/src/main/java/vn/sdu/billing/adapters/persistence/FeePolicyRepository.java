package vn.sdu.billing.adapters.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.sdu.billing.domain.FeePolicy;

public final class FeePolicyRepository {
    private final JdbcTemplate jdbc;

    public FeePolicyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<FeePolicy> find(UUID termId) {
        return jdbc.query("SELECT * FROM term_fee_policies WHERE term_id = ?", FeePolicyRepository::map, termId)
                .stream().findFirst();
    }

    public FeePolicy lock(UUID termId) {
        return jdbc.queryForObject("SELECT * FROM term_fee_policies WHERE term_id = ? FOR UPDATE",
                FeePolicyRepository::map, termId);
    }

    public Optional<FeePolicy> insert(UUID termId, long price, boolean frozen) {
        return jdbc.query("""
                INSERT INTO term_fee_policies (fee_policy_id, term_id, unit_price_vnd, currency, status, version,
                    frozen_at)
                VALUES (?, ?, ?, 'VND', ?, 1, CASE WHEN ? THEN clock_timestamp() END)
                ON CONFLICT (term_id) DO NOTHING RETURNING *
                """, FeePolicyRepository::map, UUID.randomUUID(), termId, price, frozen ? "FROZEN" : "DRAFT", frozen)
                .stream().findFirst();
    }

    public FeePolicy update(UUID termId, long price, long version) {
        return jdbc.queryForObject("""
                UPDATE term_fee_policies SET unit_price_vnd = ?, version = ?, updated_at = clock_timestamp()
                WHERE term_id = ? RETURNING *
                """, FeePolicyRepository::map, price, version, termId);
    }

    public FeePolicy freeze(UUID termId, long version) {
        return jdbc.queryForObject("""
                UPDATE term_fee_policies SET status = 'FROZEN', version = ?, frozen_at = clock_timestamp(),
                    updated_at = clock_timestamp() WHERE term_id = ? RETURNING *
                """, FeePolicyRepository::map, version, termId);
    }

    public void setTransactionLimits() {
        jdbc.execute("SET LOCAL lock_timeout = '1s'");
        jdbc.execute("SET LOCAL statement_timeout = '3s'");
    }

    public void audit(String issuer, String subject, String action, UUID policyId, UUID correlationId,
                      String outcome, String reason) {
        jdbc.update("""
                INSERT INTO audit_records
                   (audit_id, actor_issuer, actor_subject, action, resource_id, correlation_id, outcome, reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), issuer, subject, action, policyId, correlationId, outcome, reason);
    }

    private static FeePolicy map(ResultSet row, int index) throws SQLException {
        var frozenAt = row.getObject("frozen_at", OffsetDateTime.class);
        return new FeePolicy(row.getObject("fee_policy_id", UUID.class), row.getObject("term_id", UUID.class),
                row.getLong("unit_price_vnd"), row.getString("currency"), row.getString("status"),
                row.getLong("version"), frozenAt == null ? null : frozenAt.toInstant());
    }
}
