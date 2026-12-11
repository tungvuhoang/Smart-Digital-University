package vn.sdu.integration.adapters.accounting;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.xml.datatype.DatatypeFactory;
import javax.xml.datatype.XMLGregorianCalendar;
import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.cxf.common.CxfPayload;
import org.apache.camel.component.cxf.common.DataFormat;
import org.apache.camel.component.cxf.common.message.CxfConstants;
import org.apache.camel.component.cxf.jaxws.CxfConfigurer;
import org.apache.camel.component.cxf.jaxws.CxfEndpoint;
import org.apache.cxf.endpoint.Client;
import org.apache.cxf.endpoint.Server;
import org.apache.cxf.frontend.AbstractWSDLBasedEndpointFactory;
import org.apache.cxf.transport.http.HTTPConduit;
import org.apache.cxf.transport.http.HTTPException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import sdu.legacy.accounting.v1.GetPaymentStatus;
import sdu.legacy.accounting.v1.GetPaymentStatusResponse;
import sdu.legacy.accounting.v1.LegacyAccountingPortType;
import sdu.legacy.accounting.v1.LegacyAccountingService;
import sdu.legacy.accounting.v1.PaymentStatusType;
import sdu.legacy.accounting.v1.SubmitPayment;
import sdu.legacy.accounting.v1.SubmitPaymentResponse;
import tools.jackson.databind.JsonNode;
import vn.sdu.integration.adapters.accounting.AccountingSoapBinding.Failure;
import vn.sdu.integration.domain.EventJson;

import static vn.sdu.integration.adapters.accounting.AccountingSoapBinding.NAMESPACE;
import static vn.sdu.integration.adapters.accounting.AccountingSoapBinding.invalidResponse;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "SDU_ACCOUNTING_SOAP_URL")
class AccountingSoapRoutes extends RouteBuilder {
    private final AccountingSoapBinding binding;
    private static final String PAYMENT = AccountingSoapRoutes.class.getName() + ".payment";

    AccountingSoapRoutes() throws Exception {
        binding = new AccountingSoapBinding();
    }

    @Bean
    CxfEndpoint accountingCxf(Environment config) throws Exception {
        var address = URI.create(config.getRequiredProperty("SDU_ACCOUNTING_SOAP_URL"));
        if ((!"http".equals(address.getScheme()) && !"https".equals(address.getScheme()))
                || address.getHost() == null || address.getUserInfo() != null
                || address.getFragment() != null || address.getQuery() != null) {
            throw new IllegalArgumentException("Invalid Accounting SOAP endpoint");
        }
        String username = config.getRequiredProperty("SDU_ACCOUNTING_SOAP_USER");
        String password = Files.readString(Path.of(config.getRequiredProperty("SDU_ACCOUNTING_SOAP_PASSWORD_FILE")))
                .stripTrailing();
        if (username.isBlank() || username.contains(":") || password.isBlank()) {
            throw new IllegalArgumentException("Accounting SOAP credentials are required");
        }
        var endpoint = new CxfEndpoint();
        endpoint.setAddress(address.toString());
        endpoint.setServiceClass(LegacyAccountingPortType.class);
        endpoint.setWsdlURL(LegacyAccountingService.WSDL_LOCATION.toExternalForm());
        endpoint.setServiceNameAsQName(LegacyAccountingService.SERVICE);
        endpoint.setPortNameAsQName(LegacyAccountingService.LegacyAccountingSoapPort);
        endpoint.setDataFormat(DataFormat.PAYLOAD);
        endpoint.setAllowStreaming(false);
        endpoint.setSynchronous(true);
        endpoint.setSkipFaultLogging(true);
        endpoint.setMuteException(true);
        endpoint.setUsername(username);
        endpoint.setPassword(password);
        endpoint.setProperties(new HashMap<>(Map.of("org.apache.cxf.transport.no_io_exceptions", true)));
        endpoint.setInInterceptors(List.of(binding));
        endpoint.setCxfConfigurer(new CxfConfigurer() {
            @Override
            public void configure(AbstractWSDLBasedEndpointFactory factory) {}

            @Override
            public void configureClient(Client client) {
                var policy = ((HTTPConduit) client.getConduit()).getClient();
                policy.setConnectionTimeout(3_000);
                policy.setReceiveTimeout(10_000);
                policy.setAutoRedirect(false);
                policy.setMaxRetransmits(0);
            }

            @Override
            public void configureServer(Server server) {}
        });
        return endpoint;
    }

    @Override
    public void configure() {
        errorHandler(noErrorHandler());
        from("direct:integration-worker-ACCOUNTING-readback").routeId("sdu-accounting-payment-status")
                .doTry().process(this::statusRequest).to("cxf:bean:accountingCxf").process(this::statusResult)
                .doCatch(Exception.class).process(this::failure).end();
        from("direct:integration-worker-ACCOUNTING-mutation").routeId("sdu-accounting-submit-payment")
                .doTry().process(this::submitRequest).to("cxf:bean:accountingCxf").process(this::submitResult)
                .doCatch(Exception.class).process(this::failure).end();
    }

    private void statusRequest(Exchange exchange) {
        var payment = desired(exchange);
        var request = new GetPaymentStatus();
        request.setPaymentId(payment.payment());
        outbound(exchange, "GetPaymentStatus", request);
    }

    private void submitRequest(Exchange exchange) {
        var payment = desired(exchange);
        var request = new SubmitPayment();
        request.setPaymentId(payment.payment());
        request.setInvoiceId(payment.invoice());
        request.setAmountVnd(payment.amount());
        request.setPaidAt(DatatypeFactory.newDefaultInstance().newXMLGregorianCalendar(payment.paidAt()));
        outbound(exchange, "SubmitPayment", request);
    }

    private void statusResult(Exchange exchange) {
        var response = binding.response(exchange.getMessage().getBody(CxfPayload.class), GetPaymentStatusResponse.class);
        var payment = exchange.getProperty(PAYMENT, Payment.class);
        identity(payment.payment(), response.getPaymentId());
        if (response.getStatus() == PaymentStatusType.NOT_FOUND) {
            if (response.getInvoiceId() != null || response.getAmountVnd() != null || response.getPaidAt() != null
                    || response.getAcceptedReference() != null || response.getAcceptedAt() != null) {
                throw invalidResponse();
            }
            exchange.getMessage().setBody(EventJson.JSON.createObjectNode().put("outcome", "MISMATCH"));
            return;
        }
        if (response.getInvoiceId() == null || response.getAmountVnd() == null || response.getPaidAt() == null) {
            throw invalidResponse();
        }
        var accepted = acceptance(response.getAcceptedReference(), response.getAcceptedAt());
        if (!UUID.fromString(payment.invoice()).equals(UUID.fromString(response.getInvoiceId()))
                || payment.amount() != response.getAmountVnd()
                || !Instant.parse(payment.paidAt()).equals(time(response.getPaidAt()))) {
            exchange.getMessage().setBody(EventJson.JSON.createObjectNode()
                    .put("outcome", "NONRETRYABLE").put("code", "IDEMPOTENCY_CONFLICT")
                    .put("definitivePaymentConflict", true));
            return;
        }
        exchange.getMessage().setBody(accepted);
    }

    private void submitResult(Exchange exchange) {
        var response = binding.response(exchange.getMessage().getBody(CxfPayload.class), SubmitPaymentResponse.class);
        identity(exchange.getProperty(PAYMENT, Payment.class).payment(), response.getPaymentId());
        exchange.getMessage().setBody(acceptance(response.getAcceptedReference(), response.getAcceptedAt()));
    }

    private static JsonNode acceptance(String reference, XMLGregorianCalendar acceptedAt) {
        if (reference == null || reference.isBlank() || acceptedAt == null) throw invalidResponse();
        return EventJson.JSON.createObjectNode().put("outcome", "MATCHED").put("reference", reference)
                .put("acceptedAt", time(acceptedAt).toString());
    }

    private static Instant time(XMLGregorianCalendar value) {
        try {
            return Instant.parse(value.toXMLFormat());
        } catch (DateTimeParseException invalid) {
            throw invalidResponse();
        }
    }

    private static void identity(String expected, String actual) {
        if (!UUID.fromString(expected).equals(UUID.fromString(actual))) {
            throw new Failure("ACCOUNTING_IDENTITY_CONFLICT", false, false);
        }
    }

    private Payment desired(Exchange exchange) {
        var data = exchange.getMessage().getBody(JsonNode.class);
        var payment = new Payment(data.required("paymentId").asString(), data.required("invoiceId").asString(),
                data.required("amountVnd").asLong(), data.required("paidAt").asString());
        exchange.setProperty(PAYMENT, payment);
        return payment;
    }

    private void outbound(Exchange exchange, String operation, Object request) {
        var message = exchange.getMessage();
        message.getHeaders().clear();
        message.setHeader(CxfConstants.OPERATION_NAME, operation);
        message.setHeader(CxfConstants.OPERATION_NAMESPACE, NAMESPACE);
        message.setBody(binding.request(request));
    }

    private void failure(Exchange exchange) {
        var problem = classify(exchange.getProperty(Exchange.EXCEPTION_CAUGHT, Exception.class));
        exchange.getMessage().setBody(EventJson.JSON.createObjectNode()
                .put("outcome", problem.retryable ? "RETRYABLE" : "NONRETRYABLE")
                .put("code", problem.getMessage()).put("connectivityFailure", problem.connectivity));
    }

    private static Failure classify(Throwable error) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof Failure failure) return failure;
            if (cause instanceof HTTPException http) return AccountingSoapBinding.transportStatus(http.getResponseCode());
            if (cause instanceof java.net.SocketException || cause instanceof java.net.http.HttpTimeoutException
                    || cause instanceof java.net.SocketTimeoutException || cause instanceof java.net.UnknownHostException) {
                return new Failure("ACCOUNTING_UNAVAILABLE", true, true);
            }
        }
        return invalidResponse();
    }

    private record Payment(String payment, String invoice, long amount, String paidAt) {}
}
