package vn.sdu.fixtures;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.util.matcher.PathPatternParserServerWebExchangeMatcher;
import vn.sdu.enrollment.EnrollmentApplication;

/** Loopback test fixture for observing metrics from the real endpoint. */
public final class RegistrationProbeApplication {
    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        new SpringApplication(EnrollmentApplication.class, MetricsAccess.class).run(args);
    }

    @Configuration(proxyBeanMethods = false)
    static class MetricsAccess {
        @Bean
        @Order(0)
        SecurityWebFilterChain probeMetrics(ServerHttpSecurity http) {
            return http.securityMatcher(new PathPatternParserServerWebExchangeMatcher("/actuator/metrics/**"))
                    .authorizeExchange(routes -> routes.anyExchange().permitAll()).build();
        }
    }
}
