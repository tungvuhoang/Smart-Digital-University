package vn.sdu.accounting;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import sdu.legacy.accounting.v1.FaultCodeType;

@Repository
class AccountingLedger {
    private static final String COLUMNS = """
            payment_id, invoice_id, amount_vnd, paid_at, request_hash, accepted_reference, accepted_at
            """;
    private static final RowMapper<Posting> MAPPER = (row, index) -> new Posting(
            row.getObject("payment_id", UUID.class), row.getObject("invoice_id", UUID.class),
            row.getLong("amount_vnd"), row.getObject("paid_at", OffsetDateTime.class).toInstant(),
            row.getString("request_hash"), row.getString("accepted_reference"),
            row.getObject("accepted_at", OffsetDateTime.class).toInstant());
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    AccountingLedger(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        transactions = new TransactionTemplate(manager);
    }

    Posting submit(UUID payment, UUID invoice, long amount, Instant paidAt) {
        String hash = hash(payment, invoice, amount, paidAt);
        return transactions.execute(transaction -> {
            var inserted = jdbc.query("""
                    INSERT INTO ledger_records
                      (payment_id, invoice_id, amount_vnd, paid_at, request_hash, accepted_reference, accepted_at)
                    VALUES (?, ?, ?, ?, ?, ?, clock_timestamp())
                    ON CONFLICT DO NOTHING
                    RETURNING
                    """ + COLUMNS, MAPPER, payment, invoice, amount, paidAt.atOffset(ZoneOffset.UTC),
                    hash, "ACC-" + payment);
            if (!inserted.isEmpty()) return inserted.getFirst();

            // READ COMMITTED gives this statement a fresh snapshot after the unique check waited.
            var existing = status(payment);
            if (existing != null) {
                if (existing.hash().equals(hash)) return existing;
                throw new Conflict(FaultCodeType.IDEMPOTENCY_CONFLICT, "Existing paymentId has different business data");
            }
            if (Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM ledger_records WHERE invoice_id = ?)
                    """, Boolean.class, invoice))) {
                throw new Conflict(FaultCodeType.INVOICE_ALREADY_POSTED, "Invoice already has a posting");
            }
            throw new IllegalStateException("Accounting unique conflict has no committed posting");
        });
    }

    Posting status(UUID payment) {
        var matches = jdbc.query("SELECT " + COLUMNS + " FROM ledger_records WHERE payment_id = ?", MAPPER, payment);
        return matches.isEmpty() ? null : matches.getFirst();
    }

    private static String hash(UUID payment, UUID invoice, long amount, Instant paidAt) {
        String payload = payment + "\n" + invoice + "\n" + amount + "\n" + paidAt;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    record Posting(UUID payment, UUID invoice, long amount, Instant paidAt, String hash,
                   String reference, Instant acceptedAt) {
    }

    static final class Conflict extends RuntimeException {
        final FaultCodeType code;

        Conflict(FaultCodeType code, String description) {
            super(description);
            this.code = code;
        }
    }
}
