package vn.sdu.gateway.security;

import io.netty.handler.ssl.SslContextBuilder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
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
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
class GatewaySecurity {
    @Bean
    SecurityWebFilterChain gatewayFilterChain(ServerHttpSecurity http, CorsConfigurationSource cors) {
        var roles = new ReactiveJwtAuthenticationConverter();
        roles.setJwtGrantedAuthoritiesConverter(jwt -> {
            Map<String, Object> claims = jwt.getClaimAsMap("realm_access");
            if (claims == null || !(claims.get("roles") instanceof List<?> names)) {
                return Flux.empty();
            }
            return Flux.fromIterable(names).ofType(String.class).map(SimpleGrantedAuthority::new);
        });

        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                .securityContextRepository(
                        org.springframework.security.web.server.context.NoOpServerSecurityContextRepository.getInstance())
                .cors(spec -> spec.configurationSource(cors))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((exchange, failure) -> unauthenticated(exchange))
                        .accessDeniedHandler((exchange, failure) -> error(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN")))
                .authorizeExchange(access -> access
                        .pathMatchers("/internal", "/internal/**").denyAll()
                        .pathMatchers("/api/v1/admin/terms/*/fee-policy").hasAuthority("FINANCE_ADMIN")
                        .pathMatchers("/api/v1/admin/terms", "/api/v1/admin/terms/**",
                                "/api/v1/admin/courses", "/api/v1/admin/courses/**",
                                "/api/v1/admin/sections", "/api/v1/admin/sections/**").hasAuthority("ACADEMIC_ADMIN")
                        .pathMatchers("/api/v1/me", "/api/v1/registrations", "/api/v1/registrations/**")
                                .hasAuthority("STUDENT")
                        .pathMatchers("/api/v1/terms", "/api/v1/sections", "/api/v1/sections/*/availability")
                                .hasAnyAuthority("STUDENT", "ACADEMIC_ADMIN")
                        .pathMatchers("/api/v1/**").denyAll()
                        .anyExchange().permitAll())
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint((exchange, failure) -> unauthenticated(exchange))
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(roles)))
                .addFilterAfter(new GatewayRequestPolicy(), SecurityWebFiltersOrder.AUTHORIZATION)
                .build();
    }

    @Bean
    ReactiveJwtDecoder jwtDecoder(@Value("${sdu.gateway.issuer}") String issuer,
                                  @Value("${sdu.gateway.jwks-uri}") String jwksUri,
                                  @Value("${sdu.gateway.issuer-ca}") Resource ca) throws Exception {
        if (!issuer.startsWith("https://") || !jwksUri.startsWith("https://")) {
            throw new IllegalArgumentException("Gateway issuer and JWKS URI must use HTTPS");
        }
        var ssl = SslContextBuilder.forClient().trustManager(ca.getFile()).build();
        var client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(
                HttpClient.create().secure(spec -> spec.sslContext(ssl)))).build();
        var decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwksUri).webClient(client).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtIssuerValidator(issuer),
                new JwtTimestampValidator(Duration.ZERO),
                jwt -> jwt.getAudience() != null && jwt.getAudience().contains("gateway")
                        && jwt.getSubject() != null && !jwt.getSubject().isBlank() && jwt.getExpiresAt() != null
                        ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"))));
        return decoder;
    }

    @Bean
    CorsConfigurationSource gatewayCors(@Value("${sdu.gateway.web-origin}") String origin) {
        var parsed = java.net.URI.create(origin);
        if (!"https".equals(parsed.getScheme()) || parsed.getHost() == null || !parsed.getPath().isEmpty()
                || parsed.getRawQuery() != null || parsed.getRawFragment() != null || parsed.getUserInfo() != null) {
            throw new IllegalArgumentException("Configure one exact HTTPS web origin");
        }
        var configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.of(origin));
        configuration.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key",
                "X-Correlation-Id", "If-Match"));
        configuration.setExposedHeaders(List.of("ETag", "Location", "X-Correlation-Id"));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/**", configuration);
        return source;
    }

    private Mono<Void> unauthenticated(ServerWebExchange exchange) {
        exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        String code = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION) != null
                ? "INVALID_TOKEN" : "UNAUTHENTICATED";
        return error(exchange, HttpStatus.UNAUTHORIZED, code);
    }

    static Mono<Void> error(ServerWebExchange exchange, HttpStatus status, String code) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String traceId = UUID.randomUUID().toString();
        byte[] body = ("""
                {"code":"%s","message":"%s","traceId":"%s"}
                """.formatted(code, status.getReasonPhrase(), traceId)).getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
    }
}
