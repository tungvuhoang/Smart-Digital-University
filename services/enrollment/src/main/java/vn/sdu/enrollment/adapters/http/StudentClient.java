package vn.sdu.enrollment.adapters.http;

import io.netty.channel.ChannelOption;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriUtils;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.enrollment.application.RegistrationDeadline;
import vn.sdu.enrollment.application.RegistrationValidation.Evidence;
import vn.sdu.enrollment.application.RegistrationValidation.Rejected;

import static vn.sdu.enrollment.application.RegistrationValidation.Failure.*;

public final class StudentClient {
    private static final Logger LOG = LoggerFactory.getLogger(StudentClient.class);
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Set<String> IDENTITY_FIELDS = Set.of("studentId", "issuer", "subject");
    private static final Set<String> ELIGIBILITY_FIELDS = Set.of("studentId", "status", "eligible", "statusVersion", "checkedAt");
    private static final String IDENTITY_SCOPE = "student.identity.read";
    private static final String REGISTRATION_SCOPE = IDENTITY_SCOPE + " student.eligibility.read";

    private final URI studentAddress;
    private final URI tokenEndpoint;
    private final String issuer;
    private final String secret;
    private final WebClient student;
    private final WebClient identityProvider;
    private final Mono<ServiceToken> registrationToken;

    public StudentClient(String studentAddress, String issuer, Resource issuerCa, String secret) throws Exception {
        this.studentAddress = address(studentAddress, false);
        var issuerAddress = address(issuer, true);
        this.issuer = issuer;
        tokenEndpoint = URI.create(issuerAddress.toString().replaceFirst("/$", "") + "/protocol/openid-connect/token");
        if (secret.isBlank()) throw new IllegalArgumentException("Enrollment service credential is empty");
        this.secret = secret;
        try (var certificate = issuerCa.getInputStream()) {
            var tls = SslContextBuilder.forClient().trustManager(certificate).build();
            identityProvider = client(tls);
            student = client("https".equals(this.studentAddress.getScheme()) ? tls : null);
        }
        // A concurrent burst shares a refresh. Each caller still observes its own preflight deadline.
        registrationToken = Mono.deferContextual(context -> {
            UUID correlation = context.get(UUID.class);
            return reportFailure(issueServiceToken(correlation, REGISTRATION_SCOPE).timeout(Duration.ofSeconds(2)),
                    "token", correlation);
        })
                .cache(ServiceToken::reuseFor, error -> Duration.ZERO, () -> Duration.ZERO);
    }

    // The resource server verifies the JWT. Invoke after syntax and the committed-result
    // lookup, on a blocking worker, before entering Enrollment's write transaction.
    public Evidence prepare(Jwt caller, UUID correlation, RegistrationDeadline deadline) {
        return lookup(caller, correlation, deadline, subject ->
                registrationToken.contextWrite(context -> context.put(UUID.class, correlation))
                        .timeout(deadline.studentTimeout()).map(ServiceToken::value)
                        .flatMap(token -> identity(subject, correlation, deadline, token)
                                .flatMap(id -> eligibility(id, correlation, deadline, token))));
    }

    public UUID resolveIdentity(Jwt caller, UUID correlation, RegistrationDeadline deadline) {
        return lookup(caller, correlation, deadline, subject -> reportFailure(issueServiceToken(correlation, IDENTITY_SCOPE)
                .timeout(deadline.studentTimeout()), "token", correlation).map(ServiceToken::value)
                .flatMap(token -> identity(subject, correlation, deadline, token)));
    }

    private <T> T lookup(Jwt caller, UUID correlation, RegistrationDeadline deadline,
                         java.util.function.Function<String, Mono<T>> request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Student lookup requires a call outside the transaction");
        }
        String subject = requireStudent(caller);
        try {
            T result = reportFailure(request.apply(subject).timeout(deadline.remaining()), "preflight", correlation).block();
            if (result == null || deadline.remaining().isZero()) throw STUDENT_SERVICE_UNAVAILABLE.reject();
            return result;
        } catch (Rejected rejection) {
            throw rejection;
        } catch (RuntimeException failure) {
            throw STUDENT_SERVICE_UNAVAILABLE.reject();
        }
    }

    private static <T> Mono<T> reportFailure(Mono<T> call, String step, UUID correlation) {
        return call.doOnError(failure -> {
            if (failure instanceof Rejected rejected) {
                if (rejected.failure() != STUDENT_SERVICE_UNAVAILABLE || "preflight".equals(step)) return;
            } else if ("preflight".equals(step) && !(failure instanceof java.util.concurrent.TimeoutException)) {
                return;
            }
            LOG.warn("Student dependency failure step={} correlationId={} failureType={}", step, correlation,
                    failure.getClass().getSimpleName());
        });
    }

    private String requireStudent(Jwt caller) {
        Object realm = caller.getClaims().get("realm_access");
        String subject = caller.getSubject();
        if (!"sdu-web".equals(caller.getClaimAsString("azp")) || !issuer.equals(caller.getClaimAsString("iss"))
                || !(realm instanceof Map<?, ?> claims) || !(claims.get("roles") instanceof List<?> roles)
                || !roles.contains("STUDENT")
                || subject == null || !subject.matches("[\\x00-\\x7F]{1,255}")) {
            throw FORBIDDEN.reject();
        }
        return subject;
    }

    private Mono<ServiceToken> issueServiceToken(UUID correlation, String scope) {
        return identityProvider.post().uri(tokenEndpoint)
                .header("X-Correlation-Id", correlation.toString())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(BodyInserters.fromFormData("grant_type", "client_credentials").with("client_id", "enrollment")
                        .with("client_secret", secret).with("scope", scope))
                .exchangeToMono(response -> response.statusCode().value() == 200 ? response.bodyToMono(byte[].class)
                        : response.releaseBody().then(Mono.error(STUDENT_SERVICE_UNAVAILABLE.reject())))
                .map(JSON::readTree)
                .map(body -> {
                    var token = text(body, "access_token");
                    if (token.isBlank() || !"Bearer".equalsIgnoreCase(text(body, "token_type"))) {
                        throw STUDENT_SERVICE_UNAVAILABLE.reject();
                    }
                    return new ServiceToken(token, tokenReuseDuration(body.path("expires_in")));
                });
    }

    static Duration tokenReuseDuration(JsonNode expiresIn) {
        if (!expiresIn.isIntegralNumber() || !expiresIn.canConvertToLong() || expiresIn.asLong() <= 7) {
            return Duration.ZERO;
        }
        // Reserve the full five-second command budget and two seconds for token transit.
        return Duration.ofSeconds(Math.min(30, expiresIn.asLong() - 7));
    }

    private record ServiceToken(String value, Duration reuseFor) {}

    private Mono<UUID> identity(String subject, UUID correlation, RegistrationDeadline deadline, String token) {
        String segment = UriUtils.encode(subject, StandardCharsets.UTF_8).replace(".", "%2E");
        String query = UriUtils.encode(issuer, StandardCharsets.UTF_8);
        var uri = studentAddress.resolve("/internal/v1/students/by-sub/" + segment + "?issuer=" + query);
        return reportFailure(get(uri, correlation, token).map(body -> {
            requireFields(body, IDENTITY_FIELDS);
            if (!issuer.equals(text(body, "issuer")) || !subject.equals(text(body, "subject"))) {
                throw STUDENT_SERVICE_UNAVAILABLE.reject();
            }
            var rawId = text(body, "studentId");
            var id = UUID.fromString(rawId);
            if (!id.toString().equals(rawId)) throw STUDENT_SERVICE_UNAVAILABLE.reject();
            return id;
        }).timeout(deadline.studentTimeout()), "identity", correlation);
    }

    private Mono<Evidence> eligibility(UUID id, UUID correlation, RegistrationDeadline deadline, String token) {
        long requestStarted = System.nanoTime();
        return reportFailure(get(studentAddress.resolve("/internal/v1/students/" + id + "/eligibility"), correlation, token)
                .map(body -> {
                    requireFields(body, ELIGIBILITY_FIELDS);
                    String status = text(body, "status");
                    JsonNode eligible = body.path("eligible");
                    JsonNode version = body.path("statusVersion");
                    String checkedAt = text(body, "checkedAt");
                    if (!id.toString().equals(text(body, "studentId")) || !eligible.isBoolean()
                            || !version.isIntegralNumber() || !version.canConvertToLong()
                            || version.asLong() < 1 || version.asLong() > 9_007_199_254_740_991L
                            || !checkedAt.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?Z")) {
                        throw STUDENT_SERVICE_UNAVAILABLE.reject();
                    }
                    Instant checked = Instant.parse(checkedAt);
                    if ("INACTIVE".equals(status) && !eligible.asBoolean()) throw STUDENT_INACTIVE.reject();
                    if (!"ACTIVE".equals(status) || !eligible.asBoolean()) throw STUDENT_SERVICE_UNAVAILABLE.reject();
                    return new Evidence(id, version.asLong(), checked, requestStarted);
                }).timeout(deadline.studentTimeout()), "eligibility", correlation);
    }

    private Mono<JsonNode> get(URI uri, UUID correlation, String token) {
        return student.get().uri(uri).headers(headers -> headers.setBearerAuth(token))
                .header("X-Correlation-Id", correlation.toString()).accept(MediaType.APPLICATION_JSON)
                .exchangeToMono(response -> response.bodyToMono(byte[].class).map(JSON::readTree).map(body -> {
                    if (response.statusCode().value() == 200) return body;
                    if (response.statusCode().value() == 404 && "RESOURCE_NOT_FOUND".equals(body.path("code").asString(""))) {
                        throw RESOURCE_NOT_FOUND.reject();
                    }
                    throw STUDENT_SERVICE_UNAVAILABLE.reject();
                }).switchIfEmpty(Mono.error(STUDENT_SERVICE_UNAVAILABLE.reject())));
    }

    private static String text(JsonNode body, String key) {
        var value = body.path(key);
        if (!value.isString()) throw STUDENT_SERVICE_UNAVAILABLE.reject();
        return value.asString();
    }

    private static void requireFields(JsonNode body, Set<String> fields) {
        if (!body.isObject() || !fields.equals(Set.copyOf(body.propertyNames()))) throw STUDENT_SERVICE_UNAVAILABLE.reject();
    }

    private static WebClient client(SslContext tls) {
        var transport = HttpClient.create().option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2000);
        if (tls != null) transport = transport.secure(ssl -> ssl.sslContext(tls));
        return WebClient.builder().clientConnector(new ReactorClientHttpConnector(transport))
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(65_536)).build();
    }

    private static URI address(String value, boolean httpsRequired) {
        var uri = URI.create(value);
        if (!("https".equals(uri.getScheme()) || (!httpsRequired && "http".equals(uri.getScheme())))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null || uri.getQuery() != null) {
            throw new IllegalArgumentException("Invalid configured Student or issuer address");
        }
        return uri;
    }
}
