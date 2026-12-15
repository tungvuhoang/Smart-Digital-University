package vn.sdu.catalog.security;

import io.netty.handler.ssl.SslContextBuilder;
import java.net.URI;
import java.time.Duration;
import java.util.List;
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
import vn.sdu.catalog.api.CatalogHttp;

@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
class CatalogSecurity {
    @Bean
    SecurityWebFilterChain catalogFilterChain(ServerHttpSecurity http) {
        var converter = new ReactiveJwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            var realm = jwt.getClaimAsMap("realm_access");
            if (!"sdu-web".equals(jwt.getClaimAsString("azp")) || realm == null
                    || !(realm.get("roles") instanceof List<?> roles)) {
                return Flux.empty();
            }
            return Flux.fromIterable(roles).ofType(String.class).map(SimpleGrantedAuthority::new);
        });
        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((exchange, failure) -> unauthorized(exchange))
                        .accessDeniedHandler((exchange, failure) ->
                                CatalogHttp.writeError(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN")))
                .authorizeExchange(routes -> routes
                        .pathMatchers(HttpMethod.POST, "/api/v1/admin/terms", "/api/v1/admin/courses",
                                "/api/v1/admin/sections", "/api/v1/admin/sections/*/publish",
                                "/api/v1/admin/terms/*/prepare", "/api/v1/admin/terms/*/open", "/api/v1/admin/terms/*/close")
                        .hasAuthority("ACADEMIC_ADMIN")
                        .pathMatchers(HttpMethod.PATCH, "/api/v1/admin/terms/*", "/api/v1/admin/courses/*",
                                "/api/v1/admin/sections/*")
                        .hasAuthority("ACADEMIC_ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/v1/terms", "/api/v1/sections")
                        .hasAnyAuthority("STUDENT", "ACADEMIC_ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/v1/admin/terms/*/registration-status")
                        .hasAuthority("ACADEMIC_ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/v1/admin/courses")
                        .hasAuthority("ACADEMIC_ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/v1/admin/term-options")
                        .hasAnyAuthority("FINANCE_ADMIN", "SYSTEM_ADMIN")
                        .pathMatchers(HttpMethod.GET, "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .anyExchange().denyAll())
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint((exchange, failure) -> unauthorized(exchange))
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
                .build();
    }

    @Bean
    ReactiveJwtDecoder catalogJwtDecoder(@Value("${SDU_CATALOG_ISSUER}") String issuer,
                                         @Value("${SDU_CATALOG_JWKS_URI}") String jwksUri,
                                         @Value("${SDU_CATALOG_ISSUER_CA}") Resource ca) throws Exception {
        requireHttps(issuer);
        requireHttps(jwksUri);
        try (var certificate = ca.getInputStream()) {
            var ssl = SslContextBuilder.forClient().trustManager(certificate).build();
            var client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(
                    HttpClient.create().secure(spec -> spec.sslContext(ssl)))).build();
            var decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwksUri).webClient(client).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtIssuerValidator(issuer),
                    new JwtTimestampValidator(Duration.ZERO),
                    jwt -> jwt.getAudience() != null && jwt.getAudience().contains("catalog")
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
            throw new IllegalArgumentException("Catalog issuer and JWKS must use configured HTTPS addresses");
        }
    }

    private static Mono<Void> unauthorized(ServerWebExchange exchange) {
        String code = exchange.getRequest().getHeaders().containsHeader(HttpHeaders.AUTHORIZATION)
                ? "INVALID_TOKEN" : "UNAUTHENTICATED";
        return CatalogHttp.writeError(exchange, HttpStatus.UNAUTHORIZED, code);
    }
}
