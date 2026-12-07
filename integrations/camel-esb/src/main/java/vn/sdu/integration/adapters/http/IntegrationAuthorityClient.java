package vn.sdu.integration.adapters.http;

import io.netty.channel.ChannelOption;
import io.netty.handler.ssl.SslContextBuilder;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;
import vn.sdu.integration.domain.EventJson;

@Component
@ConditionalOnProperty(name = "SDU_INTEGRATION_ISSUER")
public class IntegrationAuthorityClient {
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private final URI tokenEndpoint;
    private final URI student;
    private final URI enrollment;
    private final URI billing;
    private final String secret;
    private final WebClient plain;
    private final WebClient secure;

    public IntegrationAuthorityClient(Environment env, ResourceLoader loader) throws Exception {
        String issuer = env.getRequiredProperty("SDU_INTEGRATION_ISSUER").replaceFirst("/$", "");
        tokenEndpoint = address(env.getProperty("SDU_INTEGRATION_TOKEN_URI",
                issuer + "/protocol/openid-connect/token"), true);
        student = origin(env, "STUDENT");
        enrollment = origin(env, "ENROLLMENT");
        billing = origin(env, "BILLING");
        secret = Files.readString(Path.of(env.getRequiredProperty("SDU_INTEGRATION_CLIENT_SECRET_FILE"))).strip();
        if (secret.isBlank()) throw new IllegalArgumentException("Integration credential is empty");
        try (var certificate = loader.getResource(env.getRequiredProperty("SDU_INTEGRATION_ISSUER_CA")).getInputStream()) {
            var tls = SslContextBuilder.forClient().trustManager(certificate).build();
            var http = reactor.netty.http.client.HttpClient.create().disableRetry(true).followRedirect(false)
                    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2000).responseTimeout(TIMEOUT);
            plain = WebClient.builder().clientConnector(new ReactorClientHttpConnector(http)).build();
            secure = WebClient.builder().clientConnector(new ReactorClientHttpConnector(
                    http.secure(spec -> spec.sslContext(tls)))).build();
        }
    }

    public UUID student(String issuer, String subject, UUID correlation) {
        String segment = UriUtils.encode(subject, StandardCharsets.UTF_8).replace(".", "%2E");
        String query = UriUtils.encode(issuer, StandardCharsets.UTF_8);
        var body = lookup(student.resolve("/internal/v1/students/by-sub/" + segment + "?issuer=" + query),
                "student.identity.read", correlation, Set.of("studentId", "issuer", "subject"));
        if (!issuer.equals(body.path("issuer").asString("")) || !subject.equals(body.path("subject").asString(""))) {
            throw new Unavailable();
        }
        return uuid(body, "studentId");
    }

    public Registration registration(UUID id, UUID correlation) {
        var body = lookup(enrollment.resolve("/internal/v1/registrations/" + id + "/ownership"),
                "enrollment.ownership.read", correlation,
                Set.of("registrationId", "studentId", "sectionId", "termId", "status", "enrollmentPairVersion", "updatedAt"));
        String status = body.path("status").asString("");
        var version = body.path("enrollmentPairVersion");
        if (!id.equals(uuid(body, "registrationId")) || !Set.of("ACTIVE", "CANCELLED").contains(status)
                || !version.isIntegralNumber() || !version.canConvertToLong()
                || version.asLong() < 1 || version.asLong() > 9_007_199_254_740_991L) throw new Unavailable();
        return new Registration(uuid(body, "studentId"), uuid(body, "sectionId"), version.asLong(),
                "ACTIVE".equals(status) ? "ENROLLED" : "UNENROLLED", timestamp(body, "updatedAt"));
    }

    public Invoice invoice(UUID id, UUID correlation) {
        var body = lookup(billing.resolve("/internal/v1/invoices/" + id + "/ownership"),
                "billing.ownership.read", correlation,
                Set.of("invoiceId", "studentId", "termId", "status", "paymentId", "updatedAt", "paidAt"));
        String status = body.path("status").asString("");
        if (!id.equals(uuid(body, "invoiceId")) || !Set.of("DRAFT", "ISSUED", "PAID", "VOID").contains(status)) {
            throw new Unavailable();
        }
        var updated = timestamp(body, "updatedAt");
        var owner = uuid(body, "studentId");
        if ("PAID".equals(status)) {
            return new Invoice(owner, uuid(body, "paymentId"), updated, timestamp(body, "paidAt"));
        }
        if (!body.path("paymentId").isNull() || !body.path("paidAt").isNull()) throw new Unavailable();
        return new Invoice(owner, null, updated, null);
    }

    private JsonNode lookup(URI address, String scope, UUID correlation, Set<String> fields) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Integration authority lookup inside transaction");
        }
        var peer = "https".equals(address.getScheme()) ? secure : plain;
        try {
            var result = secure.post().uri(tokenEndpoint).headers(headers -> {
                        headers.setBasicAuth("integration", secret);
                        headers.set("X-Correlation-Id", correlation.toString());
                    }).body(BodyInserters.fromFormData("grant_type", "client_credentials").with("scope", scope))
                    .retrieve().bodyToMono(byte[].class)
                    .map(bytes -> EventJson.JSON.readTree(bytes).required("access_token").asString())
                    .flatMap(token -> peer.get().uri(address).headers(headers -> {
                        headers.setBearerAuth(token);
                        headers.set("X-Correlation-Id", correlation.toString());
                    }).exchangeToMono(response -> response.bodyToMono(byte[].class)
                            .map(bytes -> new Response(response.statusCode().value(), EventJson.JSON.readTree(bytes)))))
                    .timeout(TIMEOUT).block();
            if (result != null && result.status == 404
                    && "RESOURCE_NOT_FOUND".equals(result.body.path("code").asString(""))) throw new Missing();
            if (result == null || result.status != 200 || !result.body.isObject()
                    || !fields.equals(Set.copyOf(result.body.propertyNames()))) throw new Unavailable();
            return result.body;
        } catch (Missing missing) {
            throw missing;
        } catch (RuntimeException failure) {
            throw new Unavailable();
        }
    }

    private static UUID uuid(JsonNode body, String field) {
        String value = body.path(field).asString("");
        try {
            var id = UUID.fromString(value);
            if (id.toString().equals(value)) return id;
        } catch (IllegalArgumentException invalid) {
            throw new Unavailable();
        }
        throw new Unavailable();
    }

    private static Instant timestamp(JsonNode body, String field) {
        String value = body.path(field).asString("");
        try {
            if (value.endsWith("Z")) return Instant.parse(value);
        } catch (java.time.format.DateTimeParseException invalid) {
            throw new Unavailable();
        }
        throw new Unavailable();
    }

    private static URI origin(Environment env, String service) {
        URI uri = address(env.getRequiredProperty("SDU_INTEGRATION_" + service + "_BASE_URL"), false);
        if (!Set.of("", "/").contains(uri.getRawPath())) throw new IllegalArgumentException("Expected service origin");
        return uri;
    }

    private static URI address(String value, boolean httpsOnly) {
        URI uri = URI.create(value);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("https".equals(uri.getScheme()) || (!httpsOnly && "http".equals(uri.getScheme())))) {
            throw new IllegalArgumentException("Invalid configured Integration authority");
        }
        return uri;
    }

    private record Response(int status, JsonNode body) {}
    public record Registration(UUID studentId, UUID sectionId, long version, String state, Instant updatedAt) {}
    public record Invoice(UUID studentId, UUID paymentId, Instant updatedAt, Instant paidAt) {}
    public static final class Missing extends RuntimeException {}
    public static final class Unavailable extends RuntimeException {}
}
