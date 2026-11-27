package vn.sdu.student.security;

import io.netty.handler.ssl.SslContextBuilder;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.ReactiveAuthorizationManager;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.authorization.AuthorizationContext;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import vn.sdu.student.api.StudentHttp;
import vn.sdu.student.domain.StudentSubject;

@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
class StudentSecurity {
    @Bean
    SecurityWebFilterChain studentFilterChain(ServerHttpSecurity http) {
        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .exceptionHandling(errors -> errors.authenticationEntryPoint((exchange, failure) ->
                                unauthorized(exchange))
                        .accessDeniedHandler((exchange, failure) ->
                                StudentHttp.error(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN")))
                .authorizeExchange(routes -> routes
                        .pathMatchers(HttpMethod.GET, "/api/v1/me").access(access(StudentSecurity::studentUser))
                        .pathMatchers(HttpMethod.GET, "/internal/v1/students/by-sub/_")
                        .access(service("student.identity.read", Set.of("enrollment", "billing", "analytics", "integration")))
                        .pathMatchers(HttpMethod.GET, "/internal/v1/students/*/eligibility")
                        .access(service("student.eligibility.read", Set.of("enrollment")))
                        .pathMatchers(HttpMethod.GET, "/internal/v1/students")
                        .access(service("student.cohort.read", Set.of("analytics")))
                        .pathMatchers(HttpMethod.GET, "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .anyExchange().denyAll())
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint((exchange, failure) -> unauthorized(exchange))
                        .jwt(jwt -> {}))
                .build();
    }

    @Bean
    ReactiveJwtDecoder studentJwtDecoder(@Value("${SDU_STUDENT_ISSUER}") String issuer,
                                         @Value("${SDU_STUDENT_JWKS_URI}") String jwksUri,
                                         @Value("${SDU_STUDENT_ISSUER_CA}") Resource ca) throws Exception {
        requireHttps(issuer);
        requireHttps(jwksUri);
        try (var certificate = ca.getInputStream()) {
            var ssl = SslContextBuilder.forClient().trustManager(certificate).build();
            var client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(
                    HttpClient.create().secure(spec -> spec.sslContext(ssl)))).build();
            var decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwksUri).webClient(client).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtIssuerValidator(issuer),
                    new JwtTimestampValidator(Duration.ZERO),
                    jwt -> jwt.getAudience() != null && jwt.getAudience().contains("student")
                            && StudentSubject.isValid(jwt.getSubject()) && jwt.getExpiresAt() != null
                            ? OAuth2TokenValidatorResult.success()
                            : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"))));
            return decoder;
        }
    }

    private static void requireHttps(String address) {
        var uri = URI.create(address);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getFragment() != null || uri.getQuery() != null) {
            throw new IllegalArgumentException("Student issuer and JWKS must use configured HTTPS addresses");
        }
    }

    private static boolean studentUser(Jwt jwt) {
        Map<String, Object> realm = jwt.getClaimAsMap("realm_access");
        return "sdu-web".equals(jwt.getClaimAsString("azp")) && realm != null
                && realm.get("roles") instanceof List<?> roles && roles.contains("STUDENT");
    }

    private static ReactiveAuthorizationManager<AuthorizationContext> service(String scope, Set<String> callers) {
        return access(jwt -> {
            String client = jwt.getClaimAsString("azp");
            String scopes = jwt.getClaimAsString("scope");
            return client != null && callers.contains(client) && scopes != null
                    && List.of(scopes.split(" ")).contains(scope);
        });
    }

    private static ReactiveAuthorizationManager<AuthorizationContext> access(
            java.util.function.Predicate<Jwt> authorized) {
        return (authentication, context) -> authentication.ofType(JwtAuthenticationToken.class)
                .<AuthorizationResult>map(token -> new AuthorizationDecision(authorized.test(token.getToken())))
                .defaultIfEmpty(new AuthorizationDecision(false));
    }

    private static Mono<Void> unauthorized(ServerWebExchange exchange) {
        String code = exchange.getRequest().getHeaders().containsHeader(HttpHeaders.AUTHORIZATION)
                ? "INVALID_TOKEN" : "UNAUTHENTICATED";
        return StudentHttp.error(exchange, HttpStatus.UNAUTHORIZED, code);
    }
}
