package vn.sdu.analytics.security;

import io.netty.channel.ChannelOption;
import io.netty.handler.ssl.SslContextBuilder;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
import vn.sdu.analytics.api.AnalyticsHttp;
import vn.sdu.analytics.application.AnalyticsVisibility;

@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
class AnalyticsSecurity {
    private static final String[] HEALTH = {"/actuator/health/liveness", "/actuator/health/readiness"};

    @Bean
    @ConditionalOnProperty(name = "SDU_ANALYTICS_ISSUER")
    SecurityWebFilterChain analyticsApi(ServerHttpSecurity http, ReactiveJwtDecoder decoder) {
        var converter = new ReactiveJwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            var realm = jwt.getClaimAsMap("realm_access");
            return Flux.fromIterable(AnalyticsVisibility.allowed(realm == null ? null : realm.get("roles")))
                    .map(role -> new SimpleGrantedAuthority(role.name()));
        });
        return stateless(http).authorizeExchange(routes -> routes.pathMatchers(HttpMethod.GET, HEALTH).permitAll()
                        .pathMatchers(HttpMethod.GET, "/actuator/metrics", "/actuator/metrics/**", "/actuator/health/messaging")
                        .hasAuthority("SYSTEM_ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/v1/dashboard", "/api/v1/alerts")
                        .hasAnyAuthority("ACADEMIC_ADMIN", "FINANCE_ADMIN", "SYSTEM_ADMIN")
                        .anyExchange().denyAll())
                .oauth2ResourceServer(resource -> resource.authenticationEntryPoint((exchange, failure) -> unauthorized(exchange))
                        .jwt(jwt -> jwt.jwtDecoder(decoder).jwtAuthenticationConverter(converter)))
                .build();
    }

    @Bean
    @ConditionalOnMissingBean(SecurityWebFilterChain.class)
    SecurityWebFilterChain analyticsWorker(ServerHttpSecurity http) {
        return stateless(http).authorizeExchange(routes -> routes.pathMatchers(HttpMethod.GET, HEALTH).permitAll()
                .anyExchange().denyAll()).build();
    }

    @Bean
    @ConditionalOnProperty(name = "SDU_ANALYTICS_ISSUER")
    ReactiveJwtDecoder analyticsJwtDecoder(@Value("${SDU_ANALYTICS_ISSUER}") String issuer,
                                           @Value("${SDU_ANALYTICS_JWKS_URI}") String jwks,
                                           @Value("${SDU_ANALYTICS_ISSUER_CA}") Resource ca) throws Exception {
        requireHttps(issuer);
        requireHttps(jwks);
        try (var certificate = ca.getInputStream()) {
            var ssl = SslContextBuilder.forClient().trustManager(certificate).build();
            var transport = HttpClient.create().option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2000)
                    .responseTimeout(Duration.ofSeconds(2)).secure(spec -> spec.sslContext(ssl));
            var client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(transport)).build();
            var decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwks).webClient(client).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtIssuerValidator(issuer),
                    new JwtTimestampValidator(Duration.ZERO), jwt ->
                    jwt.getAudience() != null && jwt.getAudience().contains("analytics")
                            && "sdu-web".equals(jwt.getClaimAsString("azp"))
                            && jwt.getSubject() != null && !jwt.getSubject().isBlank() && jwt.getExpiresAt() != null
                            ? OAuth2TokenValidatorResult.success()
                            : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"))));
            return decoder;
        }
    }

    private static ServerHttpSecurity stateless(ServerHttpSecurity http) {
        return http.csrf(ServerHttpSecurity.CsrfSpec::disable).requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .exceptionHandling(errors -> errors.authenticationEntryPoint((exchange, failure) -> unauthorized(exchange))
                        .accessDeniedHandler((exchange, failure) ->
                                AnalyticsHttp.error(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN")));
    }

    private static void requireHttps(String input) {
        var uri = URI.create(input);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Analytics issuer and JWKS must use configured HTTPS addresses");
        }
    }

    private static Mono<Void> unauthorized(ServerWebExchange exchange) {
        String code = exchange.getRequest().getHeaders().containsHeader(HttpHeaders.AUTHORIZATION)
                ? "INVALID_TOKEN" : "UNAUTHENTICATED";
        return AnalyticsHttp.error(exchange, HttpStatus.UNAUTHORIZED, code);
    }
}
