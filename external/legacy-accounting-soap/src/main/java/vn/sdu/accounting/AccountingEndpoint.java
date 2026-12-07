package vn.sdu.accounting;

import jakarta.jws.WebService;
import jakarta.xml.ws.Holder;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import javax.xml.datatype.DatatypeFactory;
import javax.xml.datatype.XMLGregorianCalendar;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import sdu.legacy.accounting.v1.AccountingFault;
import sdu.legacy.accounting.v1.AccountingFaultMessage;
import sdu.legacy.accounting.v1.FaultCodeType;
import sdu.legacy.accounting.v1.LegacyAccountingPortType;
import sdu.legacy.accounting.v1.PaymentStatusType;

@Component
@WebService(endpointInterface = "sdu.legacy.accounting.v1.LegacyAccountingPortType",
        serviceName = "LegacyAccountingService", portName = "LegacyAccountingSoapPort",
        targetNamespace = AccountingApplication.NAMESPACE)
public class AccountingEndpoint implements LegacyAccountingPortType {
    private static final System.Logger LOG = System.getLogger(AccountingEndpoint.class.getName());
    private final AccountingLedger ledger;

    AccountingEndpoint(AccountingLedger ledger) {
        this.ledger = ledger;
    }

    @Override
    public void submitPayment(Holder<String> paymentId, String invoiceId, long amountVnd,
                              XMLGregorianCalendar paidAt, Holder<String> acceptedReference,
                              Holder<XMLGregorianCalendar> acceptedAt) throws AccountingFaultMessage {
        try {
            var posting = ledger.submit(UUID.fromString(paymentId.value), UUID.fromString(invoiceId), amountVnd,
                    Instant.parse(paidAt.toXMLFormat()));
            paymentId.value = posting.payment().toString();
            acceptedReference.value = posting.reference();
            acceptedAt.value = xmlTime(posting.acceptedAt());
        } catch (AccountingLedger.Conflict conflict) {
            throw fault(conflict.code, conflict.getMessage());
        } catch (DateTimeParseException | IllegalArgumentException invalid) {
            throw fault(FaultCodeType.INVALID_REQUEST, "Invalid payment fields");
        } catch (DataAccessException | TransactionException unavailable) {
            throw unavailable(unavailable);
        }
    }

    @Override
    public void getPaymentStatus(Holder<String> paymentId, Holder<PaymentStatusType> status, Holder<String> invoiceId,
                                 Holder<Long> amountVnd, Holder<XMLGregorianCalendar> paidAt,
                                 Holder<String> acceptedReference, Holder<XMLGregorianCalendar> acceptedAt)
            throws AccountingFaultMessage {
        try {
            var posting = ledger.status(UUID.fromString(paymentId.value));
            if (posting == null) {
                status.value = PaymentStatusType.NOT_FOUND;
                return;
            }
            status.value = PaymentStatusType.POSTED;
            paymentId.value = posting.payment().toString();
            invoiceId.value = posting.invoice().toString();
            amountVnd.value = posting.amount();
            paidAt.value = xmlTime(posting.paidAt());
            acceptedReference.value = posting.reference();
            acceptedAt.value = xmlTime(posting.acceptedAt());
        } catch (IllegalArgumentException invalid) {
            throw fault(FaultCodeType.INVALID_REQUEST, "Invalid paymentId");
        } catch (DataAccessException unavailable) {
            throw unavailable(unavailable);
        }
    }

    private static XMLGregorianCalendar xmlTime(Instant instant) {
        return DatatypeFactory.newDefaultInstance().newXMLGregorianCalendar(instant.toString());
    }

    private static AccountingFaultMessage unavailable(RuntimeException failure) {
        LOG.log(System.Logger.Level.WARNING, "Accounting ledger operation failed ({0})",
                failure.getClass().getSimpleName());
        return fault(FaultCodeType.TEMPORARY_UNAVAILABLE, "Accounting ledger unavailable");
    }

    private static AccountingFaultMessage fault(FaultCodeType code, String description) {
        var detail = new AccountingFault();
        detail.setCode(code);
        detail.setMessage(description);
        return new AccountingFaultMessage(description, detail);
    }
}
