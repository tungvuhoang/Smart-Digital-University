package vn.sdu.catalog.adapters.http;

import io.netty.channel.ChannelOption;
import io.netty.handler.ssl.SslContextBuilder;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.catalog.application.CatalogFailure;

public final class EnrollmentTermClient {
    private static final Set<String> LIFECYCLE_FIELDS = Set.of("termId", "status", "version", "registrationOpenAt",
            "registrationCloseAt", "paymentDueAt", "feePolicyId", "closureId", "registrationCount", "snapshotHash", "closedAt");
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final WebClient client;
    private final URI enrollment;
    private final URI tokenEndpoint;
    private final String secret;

    public EnrollmentTermClient(String address, String issuer, Resource issuerCa, String secret) throws Exception {
        this.enrollment = endpoint(address, false);
        var identityProvider = endpoint(issuer, true);
        tokenEndpoint = URI.create(identityProvider.toString().replaceFirst("/$", "") + "/protocol/openid-connect/token");
        if (secret.isBlank()) throw new IllegalArgumentException("Catalog service credential is empty");
        this.secret = secret;
        try (var certificate = issuerCa.getInputStream()) {
            var tls = SslContextBuilder.forClient().trustManager(certificate).build();
            var transport = HttpClient.create().option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2000)
                    .secure(ssl -> ssl.sslContext(tls));
            client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(transport))
                    .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(65_536)).build();
        }
    }

    public JsonNode open(UUID term, UUID correlation) {
        return command(term, correlation, "open", "OPEN");
    }

    public JsonNode close(UUID term, UUID correlation) {
        return command(term, correlation, "close", "CLOSED");
    }

    public Optional<LifecycleProgress> progress(UUID term, UUID correlation) {
        try {
            String accessToken = serviceToken(correlation, "enrollment.term.read");
            var result = client.get().uri(enrollment.resolve("/internal/v1/terms/" + term + "/registration-status"))
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .header("X-Correlation-Id", correlation.toString()).accept(MediaType.APPLICATION_JSON)
                    .exchangeToMono(response -> response.bodyToMono(byte[].class)
                            .map(bytes -> new Result(response.statusCode().value(), JSON.readTree(bytes),
                                    response.headers().asHttpHeaders())))
                    .timeout(Duration.ofSeconds(2)).block();
            if (result == null) throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
            if (result.status() == 404 && "RESOURCE_NOT_FOUND".equals(result.body().path("code").asString(""))) {
                return Optional.empty();
            }
            if (result.status() != 200) throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
            String status = result.body().required("status").asString();
            if (!Set.of("PREPARING", "READY", "OPEN", "CLOSED").contains(status)) {
                throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
            }
            var body = validLifecycle(result.body(), term, status);
            int expected = Integer.parseInt(singleHeader(result.headers(), "X-Expected-Sections", true));
            int received = Integer.parseInt(singleHeader(result.headers(), "X-Received-Sections", true));
            String reason = singleHeader(result.headers(), "X-Lifecycle-Last-Error-Code", false);
            Instant updatedAt = progressUpdatedAt(result.headers());
            if (expected < 1 || expected > 1000 || received < 0 || received > expected
                    || (reason != null && (!"PREPARING".equals(status) || !"TERM_NOT_READY".equals(reason)))) {
                throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
            }
            UUID closure = body.required("closureId").isNull() ? null : UUID.fromString(body.required("closureId").asString());
            return Optional.of(new LifecycleProgress(status, body.required("version").asLong(), expected, received,
                    closure, reason, updatedAt));
        } catch (RuntimeException failure) {
            throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
    }

    private JsonNode command(UUID term, UUID correlation, String action, String status) {
        try {
            String accessToken = serviceToken(correlation, "enrollment.term.manage");
            var result = client.post().uri(enrollment.resolve("/internal/v1/terms/" + term + "/" + action))
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .header("X-Correlation-Id", correlation.toString()).contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON).bodyValue("{}")
                    .exchangeToMono(response -> response.bodyToMono(byte[].class)
                            .map(bytes -> new Result(response.statusCode().value(), JSON.readTree(bytes),
                                    response.headers().asHttpHeaders())))
                    .timeout(Duration.ofSeconds(5)).block();
            if (result == null) throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
            if (result.status() != 200) throw downstreamError(result);
            return validLifecycle(result.body(), term, status);
        } catch (CatalogFailure.Rejected known) {
            throw known;
        } catch (RuntimeException failure) {
            throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
    }

    private String serviceToken(UUID correlation, String scope) {
        var result = client.post().uri(tokenEndpoint).header("X-Correlation-Id", correlation.toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(BodyInserters.fromFormData("grant_type", "client_credentials").with("client_id", "catalog")
                        .with("client_secret", secret).with("scope", scope))
                .exchangeToMono(response -> response.statusCode().value() == 200 ? response.bodyToMono(byte[].class)
                        : response.releaseBody().then(Mono.empty()))
                .timeout(Duration.ofSeconds(2)).map(JSON::readTree).block();
        if (result == null || !"Bearer".equalsIgnoreCase(result.path("token_type").asString(""))) {
            throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
        String token = result.path("access_token").asString("");
        if (token.isBlank()) throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        return token;
    }

    private static JsonNode validLifecycle(JsonNode body, UUID term, String status) {
        if (!body.isObject() || !LIFECYCLE_FIELDS.equals(Set.copyOf(body.propertyNames()))
                || !term.toString().equals(body.required("termId").asString())
                || !status.equals(body.required("status").asString()) || !body.required("version").isIntegralNumber()
                || body.required("version").asLong() < 1 || body.required("version").asLong() > 9_007_199_254_740_991L) {
            throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
        String fee = body.required("feePolicyId").asString();
        if (!UUID.fromString(fee).toString().equals(fee)) throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        var open = timestamp(body, "registrationOpenAt");
        var close = timestamp(body, "registrationCloseAt");
        if (!open.isBefore(close) || !close.isBefore(timestamp(body, "paymentDueAt"))) {
            throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
        if ("CLOSED".equals(status)) validateClosure(body, close);
        else if (List.of("closureId", "registrationCount", "snapshotHash", "closedAt").stream()
                .anyMatch(field -> !body.required(field).isNull())) {
            throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
        return body;
    }

    private static void validateClosure(JsonNode body, Instant cutoff) {
        String closure = body.required("closureId").asString();
        var count = body.required("registrationCount");
        if (!UUID.fromString(closure).toString().equals(closure) || !count.isIntegralNumber()
                || !count.canConvertToInt() || count.asInt() < 0
                || !body.required("snapshotHash").asString().matches("[0-9a-f]{64}")
                || timestamp(body, "closedAt").isBefore(cutoff)) {
            throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
    }

    private static Instant timestamp(JsonNode value, String field) {
        return Instant.parse(utcTimestamp(value.required(field).asString()));
    }

    static Instant progressUpdatedAt(HttpHeaders headers) {
        String value = utcTimestamp(singleHeader(headers, "X-Lifecycle-Updated-At", true));
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException malformed) {
            throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
    }

    private static String utcTimestamp(String raw) {
        if (!raw.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?Z")) {
            throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
        return raw;
    }

    private static String singleHeader(HttpHeaders headers, String name, boolean required) {
        var values = headers.get(name);
        if (values == null && !required) return null;
        if (values == null || values.size() != 1) throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        return values.getFirst();
    }

    private static CatalogFailure.Rejected downstreamError(Result result) {
        String code = result.body().path("code").asString("");
        if (result.status() == 404 && "RESOURCE_NOT_FOUND".equals(code)) return CatalogFailure.TERM_NOT_READY.rejection();
        if (result.status() == 409) {
            return switch (code) {
                case "TERM_NOT_READY" -> CatalogFailure.TERM_NOT_READY.rejection();
                case "REGISTRATION_NOT_OPEN" -> CatalogFailure.REGISTRATION_NOT_OPEN.rejection();
                case "REGISTRATION_CLOSED" -> CatalogFailure.REGISTRATION_CLOSED.rejection();
                case "CLOSING_NOT_ALLOWED_YET" -> CatalogFailure.CLOSING_NOT_ALLOWED_YET.rejection();
                default -> CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
            };
        }
        if (result.status() == 503 && "RESOURCE_INTEGRITY_BLOCKED".equals(code)) {
            return CatalogFailure.RESOURCE_INTEGRITY_BLOCKED.rejection();
        }
        if (result.status() == 503 && "CONCURRENT_UPDATE_RETRY".equals(code)) {
            return CatalogFailure.CONCURRENT_UPDATE_RETRY.rejection();
        }
        return CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
    }

    private static URI endpoint(String address, boolean https) {
        var uri = URI.create(address);
        String scheme = uri.getScheme();
        if (!("https".equals(scheme) || (!https && "http".equals(scheme))) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getFragment() != null || uri.getQuery() != null) {
            throw new IllegalArgumentException("Invalid configured service address");
        }
        return uri;
    }

    public record LifecycleProgress(String status, long version, int expectedSections, int receivedSections,
                                    UUID closureId, String lastErrorCode, Instant updatedAt) {}

    private record Result(int status, JsonNode body, HttpHeaders headers) {}
}
