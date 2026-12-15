package vn.sdu.integration.api;

import io.netty.handler.ssl.SslContextBuilder;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpHeaders;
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

import static org.springframework.http.HttpMethod.*;

@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
class IntegrationSecurity {
    @Bean
    IntegrationHttp integrationHttp() {
        return new IntegrationHttp();
    }

    @Bean
    SecurityWebFilterChain integrationFilterChain(ServerHttpSecurity http, ObjectProvider<ReactiveJwtDecoder> decoders) {
        var decoder = decoders.getIfAvailable();
        http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .exceptionHandling(errors -> errors.authenticationEntryPoint((exchange, failure) -> unauthorized(exchange))
                        .accessDeniedHandler((exchange, failure) ->
                                IntegrationHttp.error(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN")))
                .authorizeExchange(access -> {
                    access.pathMatchers(GET, "/actuator/health/liveness", "/actuator/health/readiness",
                            "/actuator/health/remotes", "/actuator/health/remotes/*", "/actuator/health/messaging",
                            "/actuator/metrics", "/actuator/metrics/*").permitAll();
                    if (decoder != null) {
                        access.pathMatchers(GET, "/api/v1/registrations/{id}/sync-status")
                                .access(roles("STUDENT", "SYSTEM_ADMIN"))
                                .pathMatchers(GET, "/api/v1/invoices/{id}/sync-status")
                                .access(roles("STUDENT", "FINANCE_ADMIN", "SYSTEM_ADMIN"))
                                .pathMatchers(GET, "/api/v1/integrations/tasks", "/api/v1/integrations/tasks/{id}",
                                        "/api/v1/integrations/mappings", "/api/v1/integrations/dead-messages",
                                        "/api/v1/integrations/audit")
                                .access(roles("SYSTEM_ADMIN"))
                                .pathMatchers(POST, "/api/v1/integrations/tasks/{id}/replay",
                                        "/api/v1/integrations/reconcile").access(roles("SYSTEM_ADMIN"))
                                .pathMatchers(PUT, "/api/v1/integrations/mappings/{entityType}/{internalId}")
                                .access(roles("SYSTEM_ADMIN"));
                    }
                    access.anyExchange().denyAll();
                });
        if (decoder != null) {
            http.oauth2ResourceServer(resource -> resource.authenticationEntryPoint((exchange, failure) ->
                    unauthorized(exchange)).jwt(jwt -> jwt.jwtDecoder(decoder)));
        }
        return http.build();
    }

    @Bean
    @ConditionalOnProperty(name = "SDU_INTEGRATION_ISSUER")
    ReactiveJwtDecoder integrationJwtDecoder(Environment env, ResourceLoader resources) throws Exception {
        String issuer = env.getRequiredProperty("SDU_INTEGRATION_ISSUER");
        String jwks = env.getRequiredProperty("SDU_INTEGRATION_JWKS_URI");
        requireHttps(issuer);
        requireHttps(jwks);
        var ca = resources.getResource(env.getRequiredProperty("SDU_INTEGRATION_ISSUER_CA"));
        try (var certificate = ca.getInputStream()) {
            var tls = SslContextBuilder.forClient().trustManager(certificate).build();
            var transport = HttpClient.create().disableRetry(true).secure(spec -> spec.sslContext(tls));
            var client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(transport)).build();
            var decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwks).webClient(client).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtIssuerValidator(issuer),
                    new JwtTimestampValidator(Duration.ZERO),
                    jwt -> jwt.getAudience() != null && jwt.getAudience().contains("integration")
                            && jwt.getSubject() != null && !jwt.getSubject().isBlank()
                            && jwt.getSubject().length() <= 255 && jwt.getExpiresAt() != null
                            ? OAuth2TokenValidatorResult.success()
                            : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"))));
            return decoder;
        }
    }

    private static ReactiveAuthorizationManager<AuthorizationContext> roles(String... accepted) {
        return (authentication, context) -> authentication.ofType(JwtAuthenticationToken.class)
                .<AuthorizationResult>map(token -> new AuthorizationDecision("sdu-web".equals(token.getToken().getClaimAsString("azp"))
                        && Arrays.stream(accepted).anyMatch(role -> hasRole(token.getToken(), role))))
                .defaultIfEmpty(new AuthorizationDecision(false));
    }

    static boolean hasRole(Jwt jwt, String role) {
        var realm = jwt.getClaimAsMap("realm_access");
        return realm != null && realm.get("roles") instanceof List<?> roles && roles.contains(role);
    }

    private static void requireHttps(String address) {
        var uri = URI.create(address);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Integration issuer and JWKS must use configured HTTPS addresses");
        }
    }

    private static Mono<Void> unauthorized(ServerWebExchange exchange) {
        String code = exchange.getRequest().getHeaders().containsHeader(HttpHeaders.AUTHORIZATION)
                ? "INVALID_TOKEN" : "UNAUTHENTICATED";
        return IntegrationHttp.error(exchange, HttpStatus.UNAUTHORIZED, code);
    }
}
