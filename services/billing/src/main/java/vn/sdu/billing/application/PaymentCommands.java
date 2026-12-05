package vn.sdu.billing.application;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.billing.adapters.messaging.PaymentRecordedOutbox;
import vn.sdu.billing.adapters.persistence.FeePolicyRepository;
import vn.sdu.billing.adapters.persistence.PaymentRepository;
import vn.sdu.billing.adapters.persistence.PaymentRepository.Identity;
import vn.sdu.billing.adapters.persistence.PaymentRepository.Response;
import vn.sdu.billing.adapters.persistence.PaymentRepository.Stored;
import vn.sdu.billing.application.FeePolicyCommands.Actor;

public final class PaymentCommands {
    private static final String ACTION = "SIMULATE_PAYMENT";
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");
    private static final JsonMapper JSON = new JsonMapper();
    private static final System.Logger LOG = System.getLogger(PaymentCommands.class.getName());
    private final PaymentRepository payments;
    private final PaymentRecordedOutbox outbox;
    private final FeePolicyRepository audits;
    private final TransactionTemplate transaction;

    public PaymentCommands(PaymentRepository payments, PaymentRecordedOutbox outbox, FeePolicyRepository audits,
                           PlatformTransactionManager manager) {
        this.payments = payments;
        this.outbox = outbox;
        this.audits = audits;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Response pay(UUID invoice, List<String> keys, byte[] body, Actor actor) {
        if (keys == null) throw BillingFailure.MISSING_IDEMPOTENCY_KEY.rejection();
        if (keys.size() != 1 || !KEY.matcher(keys.getFirst()).matches()) throw BillingFailure.INVALID_REQUEST.rejection();
        FeePolicyInputs.emptyObject(body);
        var identity = new Identity(actor.issuer(), actor.subject(), "POST",
                "/api/v1/invoices/" + invoice + "/simulate-payment", keys.getFirst());
        String hash = requestHash(identity);
        try {
            return transaction.execute(status -> record(invoice, actor, identity, hash));
        } catch (BillingFailure.Rejected rejection) {
            try {
                transaction.executeWithoutResult(status -> {
                    payments.limits();
                    audit(actor, invoice, "REJECTED", rejection.code());
                });
            } catch (DataAccessException | TransactionException failure) {
                throw operationalFailure(actor, failure);
            }
            throw rejection;
        } catch (DataAccessException | TransactionException failure) {
            throw operationalFailure(actor, failure);
        }
    }

    private Response record(UUID invoiceId, Actor actor, Identity identity, String hash) {
        payments.limits();
        var stored = payments.find(identity);
        if (stored != null) return replay(stored, hash);
        UUID claim = payments.claim(identity, hash);
        if (claim == null) {
            // READ COMMITTED sees the winning transaction's completed result in this new statement.
            return replay(payments.find(identity), hash);
        }

        var invoice = payments.lockInvoice(invoiceId);
        if (invoice == null) throw BillingFailure.RESOURCE_NOT_FOUND.rejection();
        if ("PAID".equals(invoice.status())) throw BillingFailure.PAYMENT_ALREADY_RECORDED.rejection();
        if (!"ISSUED".equals(invoice.status()) || invoice.amountVnd() <= 0) {
            throw BillingFailure.INVOICE_NOT_ISSUED.rejection();
        }

        UUID payment = UUID.randomUUID();
        var paidAt = payments.insertPayment(payment, invoice, actor.subject());
        long version = payments.markPaid(invoiceId, paidAt);
        outbox.enqueue(payment, invoice, version, paidAt, actor.correlationId());
        var body = JSON.createObjectNode().put("paymentId", payment.toString()).put("invoiceId", invoiceId.toString())
                .put("status", "PAID").put("amountVnd", invoice.amountVnd()).put("currency", invoice.currency())
                .put("paymentMethod", "SIMULATED").put("paidAt", paidAt.toInstant().toString())
                .put("externalSyncStatus", "PENDING");
        var response = payments.complete(claim, payment, 201, body.toString(),
                Map.of(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE));
        audit(actor, invoiceId, "SUCCESS", null);
        return response;
    }

    private void audit(Actor actor, UUID invoice, String outcome, String reason) {
        audits.audit(actor.issuer(), actor.subject(), ACTION, invoice, actor.correlationId(), outcome, reason);
    }

    private static Response replay(Stored stored, String hash) {
        if (stored == null) throw new IllegalStateException("Committed payment claim has no response");
        if (!hash.equals(stored.hash())) throw BillingFailure.IDEMPOTENCY_KEY_REUSED.rejection();
        return stored.response();
    }

    private static String requestHash(Identity identity) {
        var canonical = JSON.createObjectNode();
        canonical.putObject("body");
        canonical.put("method", identity.method()).put("path", identity.path());
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(canonical));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    private static BillingFailure.Rejected operationalFailure(Actor actor, RuntimeException failure) {
        var error = switch (failure) {
            case CannotCreateTransactionException ignored -> BillingFailure.DEPENDENCY_UNAVAILABLE;
            case DataAccessResourceFailureException ignored -> BillingFailure.DEPENDENCY_UNAVAILABLE;
            case PessimisticLockingFailureException ignored -> BillingFailure.CONCURRENT_UPDATE_RETRY;
            default -> BillingFailure.INTERNAL_ERROR;
        };
        LOG.log(System.Logger.Level.ERROR, "action={0} correlationId={1} code={2}", ACTION, actor.correlationId(), error.name());
        return error.rejection();
    }
}
