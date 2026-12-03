package vn.sdu.enrollment.security;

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
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import vn.sdu.enrollment.api.EnrollmentHttp;

@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
class EnrollmentSecurity {
    private static final String MANAGE_TERM = "enrollment.term.manage";
    private static final String READ_TERM = "enrollment.term.read";
    private static final String READ_SNAPSHOT = "enrollment.snapshot.read";
    private static final String READ_OWNERSHIP = "enrollment.ownership.read";
    private static final Map<String, Set<String>> SERVICE_SCOPES = Map.of(
            "catalog", Set.of(MANAGE_TERM, READ_TERM),
            "billing", Set.of(READ_TERM, READ_SNAPSHOT),
            "analytics", Set.of(READ_TERM, READ_SNAPSHOT),
            "integration", Set.of(READ_OWNERSHIP));

    @Bean
    SecurityWebFilterChain enrollmentFilterChain(ServerHttpSecurity http) {
        var converter = new ReactiveJwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            String client = jwt.getClaimAsString("azp");
            if ("sdu-web".equals(client)
                    && jwt.getClaims().get("realm_access") instanceof Map<?, ?> realm
                    && realm.get("roles") instanceof List<?> roles) {
                return Flux.just("STUDENT", "ACADEMIC_ADMIN").filter(roles::contains)
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role));
            }
            String scopes = jwt.getClaimAsString("scope");
            if (client == null || scopes == null) return Flux.empty();
            var allowed = SERVICE_SCOPES.getOrDefault(client, Set.of());
            return Flux.fromArray(scopes.split(" ")).filter(allowed::contains).distinct()
                    .map(SimpleGrantedAuthority::new);
        });
        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .exceptionHandling(errors -> errors.authenticationEntryPoint((exchange, failure) -> unauthorized(exchange))
                        .accessDeniedHandler((exchange, failure) -> EnrollmentHttp.writeError(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN")))
                .authorizeExchange(routes -> routes
                        .pathMatchers(HttpMethod.POST, "/internal/v1/terms/*/open", "/internal/v1/terms/*/close")
                        .hasAuthority(MANAGE_TERM)
                        .pathMatchers(HttpMethod.POST, "/api/v1/registrations").hasRole("STUDENT")
                        .pathMatchers(HttpMethod.DELETE, "/api/v1/registrations/*").hasRole("STUDENT")
                        .pathMatchers(HttpMethod.GET, "/api/v1/registrations/me").hasRole("STUDENT")
                        .pathMatchers(HttpMethod.GET, "/api/v1/sections/*/availability")
                        .hasAnyRole("STUDENT", "ACADEMIC_ADMIN")
                        .pathMatchers(HttpMethod.GET, "/internal/v1/terms/*/registration-status").hasAuthority(READ_TERM)
                        .pathMatchers(HttpMethod.GET, "/internal/v1/terms/*/registrations").hasAuthority(READ_SNAPSHOT)
                        .pathMatchers(HttpMethod.GET, "/internal/v1/registrations/*/ownership").hasAuthority(READ_OWNERSHIP)
                        .pathMatchers(HttpMethod.GET, "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .anyExchange().denyAll())
                .oauth2ResourceServer(resource -> resource.authenticationEntryPoint((exchange, failure) -> unauthorized(exchange))
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
                .build();
    }

    @Bean
    ReactiveJwtDecoder enrollmentJwtDecoder(@Value("${SDU_ENROLLMENT_ISSUER}") String issuer,
            @Value("${SDU_ENROLLMENT_JWKS_URI}") String jwksUri,
            @Value("${SDU_ENROLLMENT_ISSUER_CA}") Resource ca) throws Exception {
        requireHttps(issuer);
        requireHttps(jwksUri);
        try (var certificate = ca.getInputStream()) {
            var ssl = SslContextBuilder.forClient().trustManager(certificate).build();
            var client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(
                    HttpClient.create().secure(spec -> spec.sslContext(ssl)))).build();
            var decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwksUri).webClient(client).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtIssuerValidator(issuer),
                    new JwtTimestampValidator(Duration.ZERO),
                    jwt -> jwt.getAudience() != null && jwt.getAudience().contains("enrollment")
                            && jwt.getExpiresAt() != null && jwt.getSubject() != null && !jwt.getSubject().isBlank()
                            && jwt.getSubject().length() <= 255
                            ? OAuth2TokenValidatorResult.success()
                            : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"))));
            return decoder;
        }
    }

    private static void requireHttps(String address) {
        var uri = URI.create(address);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getFragment() != null || uri.getQuery() != null) {
            throw new IllegalArgumentException("Enrollment issuer and JWKS must use configured HTTPS addresses");
        }
    }

    private static Mono<Void> unauthorized(ServerWebExchange exchange) {
        String code = exchange.getRequest().getHeaders().containsHeader(HttpHeaders.AUTHORIZATION)
                ? "INVALID_TOKEN" : "UNAUTHENTICATED";
        return EnrollmentHttp.writeError(exchange, HttpStatus.UNAUTHORIZED, code);
    }
}
