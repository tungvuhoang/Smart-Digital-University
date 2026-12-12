package vn.sdu.analytics.adapters.http;

import io.netty.channel.ChannelOption;
import io.netty.handler.ssl.SslContextBuilder;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class AnalyticsServiceClient {
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private final URI tokenEndpoint;
    private final String secret;
    private final WebClient plain;
    private final WebClient secure;

    public AnalyticsServiceClient(String issuer, Resource ca, String secret) throws Exception {
        URI identity = address(issuer, true);
        tokenEndpoint = URI.create(identity.toString().replaceFirst("/$", "") + "/protocol/openid-connect/token");
        if (secret.isBlank()) throw new IllegalArgumentException("Analytics service credential is empty");
        this.secret = secret;
        try (var certificate = ca.getInputStream()) {
            var tls = SslContextBuilder.forClient().trustManager(certificate).build();
            var transport = HttpClient.create().option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2000).responseTimeout(TIMEOUT);
            plain = WebClient.builder().clientConnector(new ReactorClientHttpConnector(transport)).build();
            secure = WebClient.builder().clientConnector(new ReactorClientHttpConnector(
                    transport.secure(spec -> spec.sslContext(tls)))).build();
        }
    }

    static URI address(String value, boolean httpsOnly) {
        URI uri = URI.create(value);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("https".equals(uri.getScheme()) || (!httpsOnly && "http".equals(uri.getScheme())))) {
            throw new IllegalArgumentException("Invalid configured Analytics service address");
        }
        return uri;
    }

    Mono<Response> get(URI uri, String scope, UUID correlation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Analytics service lookup requires a call outside the transaction");
        }
        WebClient peer = "https".equals(uri.getScheme()) ? secure : plain;
        return secure.post().uri(tokenEndpoint).headers(headers -> {
                    headers.setBasicAuth("analytics", secret);
                    headers.set("X-Correlation-Id", correlation.toString());
                }).body(BodyInserters.fromFormData("grant_type", "client_credentials").with("scope", scope))
                .retrieve().bodyToMono(byte[].class).map(bytes -> JSON.readTree(bytes).required("access_token").asString())
                .flatMap(token -> peer.get().uri(uri).headers(headers -> {
                    headers.setBearerAuth(token);
                    headers.set("X-Correlation-Id", correlation.toString());
                }).exchangeToMono(response -> response.bodyToMono(byte[].class)
                        .map(bytes -> new Response(response.statusCode(), JSON.readTree(bytes)))
                        .defaultIfEmpty(new Response(response.statusCode(), null))))
                .timeout(TIMEOUT);
    }

    record Response(HttpStatusCode status, JsonNode body) {}
}
