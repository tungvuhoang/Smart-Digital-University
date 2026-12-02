package vn.sdu.catalog.adapters.http;

import io.netty.channel.ChannelOption;
import io.netty.handler.ssl.SslContextBuilder;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.springframework.core.io.Resource;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.catalog.domain.CatalogRecords.FrozenFeePolicy;

public final class BillingFeePolicyClient {
    private static final Duration TOKEN_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration FREEZE_TIMEOUT = Duration.ofSeconds(5);
    private static final long MAX_UNIT_PRICE = 375_299_968_947_541L;
    private static final long MAX_VERSION = 9_007_199_254_740_991L;
    private static final Pattern UTC_TIME = Pattern.compile(
            "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?Z");
    private static final Set<String> POLICY_FIELDS = Set.of(
            "feePolicyId", "termId", "unitPriceVnd", "currency", "status", "version", "frozenAt");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final WebClient client;
    private final URI billing;
    private final URI tokenEndpoint;
    private final String secret;

    public BillingFeePolicyClient(String billingAddress, String issuer, Resource issuerCa, String secret)
            throws Exception {
        billing = endpoint(billingAddress, false);
        URI issuerUri = endpoint(issuer, true);
        tokenEndpoint = URI.create(issuerUri.toString().replaceFirst("/$", "") + "/protocol/openid-connect/token");
        if (secret.isBlank()) {
            throw new IllegalArgumentException("Catalog client secret is empty");
        }
        this.secret = secret;
        try (var certificate = issuerCa.getInputStream()) {
            var tls = SslContextBuilder.forClient().trustManager(certificate).build();
            var transport = HttpClient.create().option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2000)
                    .secure(ssl -> ssl.sslContext(tls));
            client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(transport))
                    .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(65_536)).build();
        }
    }

    public FrozenFeePolicy freeze(UUID termId, UUID correlationId) {
        String token = token(correlationId);
        var request = client.post().uri(billing.resolve("/internal/v1/terms/" + termId + "/fee-policy/freeze"))
                .headers(headers -> headers.setBearerAuth(token))
                .header("X-Correlation-Id", correlationId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue("{\"manifestVersion\":1}");
        JsonNode body = response(request, FREEZE_TIMEOUT);
        try {
            if (!body.isObject() || !POLICY_FIELDS.equals(Set.copyOf(body.propertyNames()))
                    || !termId.equals(uuid(body, "termId")) || !"VND".equals(body.path("currency").asString(null))
                    || !"FROZEN".equals(body.path("status").asString(null))) {
                throw invalidResponse();
            }
            String frozenAt = body.path("frozenAt").asString("");
            if (!UTC_TIME.matcher(frozenAt).matches()) {
                throw invalidResponse();
            }
            Instant.parse(frozenAt);
            return new FrozenFeePolicy(uuid(body, "feePolicyId"), integer(body, "unitPriceVnd", MAX_UNIT_PRICE),
                    integer(body, "version", MAX_VERSION));
        } catch (IllegalArgumentException | DateTimeParseException malformed) {
            throw invalidResponse();
        }
    }

    private String token(UUID correlationId) {
        var request = client.post().uri(tokenEndpoint)
                .header("X-Correlation-Id", correlationId.toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(BodyInserters.fromFormData("grant_type", "client_credentials")
                        .with("client_id", "catalog")
                        .with("client_secret", secret)
                        .with("scope", "billing.fee-policy.freeze"));
        var body = response(request, TOKEN_TIMEOUT);
        String token = body.path("access_token").asString("");
        if (!"Bearer".equalsIgnoreCase(body.path("token_type").asString("")) || token.isBlank()) {
            throw invalidResponse();
        }
        return token;
    }

    private static JsonNode response(WebClient.RequestHeadersSpec<?> request, Duration timeout) {
        byte[] bytes;
        try {
            bytes = request.exchangeToMono(received -> {
                        int status = received.statusCode().value();
                        if (status == 200) {
                            return received.bodyToMono(byte[].class);
                        }
                        return received.releaseBody().then(Mono.error(httpFailure(status)));
                    }).timeout(timeout)
                    .onErrorMap(TimeoutException.class, failure -> unavailable())
                    .block();
        } catch (WebClientRequestException failure) {
            throw unavailable();
        } catch (DataBufferLimitException failure) {
            throw invalidResponse();
        }
        if (bytes == null) {
            throw invalidResponse();
        }
        try {
            var body = JSON.readTree(bytes);
            if (body == null) {
                throw invalidResponse();
            }
            return body;
        } catch (JacksonException malformed) {
            throw invalidResponse();
        }
    }

    private static long integer(JsonNode body, String field, long max) {
        var value = body.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw invalidResponse();
        }
        long number = value.longValue();
        if (number <= 0 || number > max) {
            throw invalidResponse();
        }
        return number;
    }

    private static UUID uuid(JsonNode body, String field) {
        String value = body.path(field).asString("");
        var id = UUID.fromString(value);
        if (!id.toString().equals(value)) {
            throw invalidResponse();
        }
        return id;
    }

    private static URI endpoint(String address, boolean httpsOnly) {
        var uri = URI.create(address);
        boolean validScheme = "https".equals(uri.getScheme()) || (!httpsOnly && "http".equals(uri.getScheme()));
        if (!validScheme || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Invalid configured Billing or issuer address");
        }
        return uri;
    }

    private static FreezeFailure httpFailure(int status) {
        if (status >= 500 || status == 408 || status == 429) {
            return unavailable();
        }
        return switch (status) {
            case 401 -> new FreezeFailure("INVALID_TOKEN", false);
            case 403 -> new FreezeFailure("FORBIDDEN", false);
            default -> invalidResponse();
        };
    }

    private static FreezeFailure unavailable() {
        return new FreezeFailure("DEPENDENCY_UNAVAILABLE", true);
    }

    private static FreezeFailure invalidResponse() {
        return new FreezeFailure("INVALID_BUSINESS_CONFIGURATION", false);
    }

    public static final class FreezeFailure extends RuntimeException {
        private final String code;
        private final boolean retryable;

        private FreezeFailure(String code, boolean retryable) {
            super(code);
            this.code = code;
            this.retryable = retryable;
        }

        public String code() {
            return code;
        }

        public boolean retryable() {
            return retryable;
        }
    }
}
