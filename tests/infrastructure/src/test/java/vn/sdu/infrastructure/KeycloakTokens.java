package vn.sdu.infrastructure;

import java.math.BigInteger;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class KeycloakTokens {
    static final String ISSUER = "https://sdu.local/realms/sdu";
    private static final String OIDC = "/realms/sdu/protocol/openid-connect";
    private static final String REDIRECT = "https://web.sdu.local/callback";
    private static final JsonMapper JSON = new JsonMapper();
    private static final Base64.Decoder BASE64 = Base64.getUrlDecoder();
    private final String endpoint;
    private final String issuer;
    private final String redirectUri;
    private final HttpClient client;

    KeycloakTokens(int port, Path tls) throws Exception {
        this("https://localhost:" + port, tls, "fixture-tls-password", ISSUER, REDIRECT);
    }

    KeycloakTokens(String endpoint, Path tls, String tlsPassword, String issuer, String redirectUri) throws Exception {
        this.endpoint = endpoint;
        this.issuer = issuer;
        this.redirectUri = redirectUri;
        var fixture = KeyStore.getInstance("PKCS12");
        try (var stream = Files.newInputStream(tls)) {
            fixture.load(stream, tlsPassword.toCharArray());
        }
        var trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        trustStore.setCertificateEntry("fixture", fixture.getCertificate("sdu"));
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(trustStore);
        var context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        client = HttpClient.newBuilder().sslContext(context).cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(5)).build();
    }

    void awaitIssuer() throws Exception {
        var deadline = Instant.now().plusSeconds(30);
        HttpResponse<String> discovery;
        do {
            discovery = send("/realms/sdu/.well-known/openid-configuration", null);
            if (discovery.statusCode() != 503) {
                break;
            }
            Thread.sleep(500);
        } while (Instant.now().isBefore(deadline));
        assertEquals(200, discovery.statusCode());
        assertEquals(issuer, JSON.readTree(discovery.body()).required("issuer").asString());
    }

    JsonNode user(String username, String password) throws Exception {
        return verifiedToken(login(username, password));
    }

    String userAccessToken(String username, String password) throws Exception {
        return accessToken(login(username, password));
    }

    private HttpResponse<String> login(String username, String password) throws Exception {
        String verifier = UUID.randomUUID() + UUID.randomUUID().toString();
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        String state = UUID.randomUUID().toString();
        var authorize = Map.of("client_id", "sdu-web", "redirect_uri", redirectUri, "response_type", "code",
                "scope", "openid", "state", state, "code_challenge_method", "S256", "code_challenge", challenge);
        var login = send(OIDC + "/auth?" + form(authorize), null);
        assertEquals(200, login.statusCode());
        var action = Pattern.compile("id=\"kc-form-login\"[^>]*action=\"([^\"]+)\"").matcher(login.body());
        assertTrue(action.find(), "Keycloak login form did not expose a form action");
        var actionUri = URI.create(action.group(1).replace("&amp;", "&"));
        var result = send(actionUri.getRawPath() + "?" + actionUri.getRawQuery(),
                Map.of("username", username, "password", password));
        assertEquals(302, result.statusCode());
        var redirect = URI.create(result.headers().firstValue("Location").orElseThrow());
        assertEquals(URI.create(redirectUri).getPath(), redirect.getPath(),
                "Unexpected post-login redirect path");
        Map<String, String> params = List.of(redirect.getQuery().split("&")).stream()
                .map(part -> part.split("=", 2)).collect(Collectors.toMap(parts -> parts[0], parts -> parts[1]));
        assertEquals(state, params.get("state"), () -> "OAuth redirect fields: " + params.keySet());
        assertNotNull(params.get("code"));
        return send(OIDC + "/token", Map.of("grant_type", "authorization_code", "client_id", "sdu-web",
                "redirect_uri", redirectUri, "code", params.get("code"), "code_verifier", verifier));
    }

    void rejectsPlainPkce() throws Exception {
        var result = send(OIDC + "/auth?" + form(Map.of("client_id", "sdu-web", "redirect_uri", REDIRECT,
                "response_type", "code", "scope", "openid", "code_challenge_method", "plain",
                "code_challenge", UUID.randomUUID() + UUID.randomUUID().toString())), null);
        assertEquals(302, result.statusCode());
        assertTrue(URI.create(result.headers().firstValue("Location").orElseThrow())
                .getQuery().contains("error=invalid_request"));
    }

    HttpResponse<String> service(String clientId, String secret, String scope) throws Exception {
        return send(OIDC + "/token", Map.of("grant_type", "client_credentials", "client_id", clientId,
                "client_secret", secret, "scope", scope));
    }

    JsonNode verifiedToken(HttpResponse<String> response) throws Exception {
        String[] token = accessToken(response).split("\\.");
        assertEquals(3, token.length);
        var header = JSON.readTree(BASE64.decode(token[0]));
        assertEquals("RS256", header.required("alg").asString());
        var jwks = send(OIDC + "/certs", null);
        assertEquals(200, jwks.statusCode());
        var key = JSON.readTree(jwks.body()).required("keys").valueStream()
                .filter(jwk -> jwk.path("kid").asString().equals(header.path("kid").asString()))
                .findFirst().orElseThrow();
        var rsa = new RSAPublicKeySpec(new BigInteger(1, BASE64.decode(key.required("n").asString())),
                new BigInteger(1, BASE64.decode(key.required("e").asString())));
        var verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(KeyFactory.getInstance("RSA").generatePublic(rsa));
        verifier.update((token[0] + "." + token[1]).getBytes(StandardCharsets.US_ASCII));
        assertTrue(verifier.verify(BASE64.decode(token[2])));

        var claims = JSON.readTree(BASE64.decode(token[1]));
        assertEquals(issuer, claims.required("iss").asString());
        long now = Instant.now().getEpochSecond();
        assertTrue(claims.required("exp").asLong() > now);
        assertTrue(claims.path("nbf").asLong(0) <= now);
        return claims;
    }

    String serviceAccessToken(String clientId, String secret, String scope) throws Exception {
        return accessToken(service(clientId, secret, scope));
    }

    private static String accessToken(HttpResponse<String> response) {
        assertEquals(200, response.statusCode());
        return JSON.readTree(response.body()).required("access_token").asString();
    }

    int status(String method, String path, String token, String body, String origin) throws Exception {
        return status(method, path, token, body, origin, false);
    }

    int status(String method, String path, String token, String body, String origin, boolean chunked) throws Exception {
        var headers = origin == null ? Map.<String, String>of() :
                Map.of("Origin", origin, "Access-Control-Request-Method", "GET");
        return request(method, path, token, body, headers, chunked).statusCode();
    }

    HttpResponse<String> request(String method, String path, String token, String body, Map<String, String> headers,
                                 boolean chunked) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(endpoint + path)).timeout(Duration.ofSeconds(10));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        headers.forEach(request::header);
        var publisher = HttpRequest.BodyPublishers.noBody();
        if (body != null) {
            request.header("Content-Type", "application/json");
            publisher = chunked ? HttpRequest.BodyPublishers.ofInputStream(() ->
                    new java.io.ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
                    : HttpRequest.BodyPublishers.ofString(body);
        }
        return client.send(request.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
    }

    static Set<String> audiences(JsonNode claims) {
        var aud = claims.required("aud");
        return aud.isArray() ? aud.valueStream().map(JsonNode::asString).collect(Collectors.toSet())
                : Set.of(aud.asString());
    }

    private HttpResponse<String> send(String path, Map<String, String> data) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(endpoint + path)).timeout(Duration.ofSeconds(20));
        if (data != null) {
            request.header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form(data)));
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String form(Map<String, String> data) {
        return data.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
