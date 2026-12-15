package vn.sdu.gateway.security;

import java.net.URI;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import org.springframework.cloud.gateway.config.HttpClientCustomizer;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpMethod.*;

@Configuration(proxyBeanMethods = false)
class S1GatewayRoutes {
    private static final List<String> STUDENT = List.of("STUDENT");
    private static final List<String> ACADEMIC = List.of("ACADEMIC_ADMIN");
    private static final List<String> FINANCE = List.of("FINANCE_ADMIN");
    private static final List<String> CATALOG_READERS = List.of("STUDENT", "ACADEMIC_ADMIN");
    private static final List<String> SYSTEM = List.of("SYSTEM_ADMIN");
    private static final List<String> ANALYTICS_READERS = List.of("ACADEMIC_ADMIN", "FINANCE_ADMIN", "SYSTEM_ADMIN");
    private static final List<PublicRoute> ANALYTICS_ROUTES = List.of(
            new PublicRoute("getDashboard", Owner.ANALYTICS, GET, "/api/v1/dashboard", ANALYTICS_READERS),
            new PublicRoute("listAlerts", Owner.ANALYTICS, GET, "/api/v1/alerts", ANALYTICS_READERS));

    private static final List<PublicRoute> INTEGRATION_ROUTES = List.of(
            new PublicRoute("getRegistrationSyncStatus", Owner.INTEGRATION, GET,
                    "/api/v1/registrations/{id}/sync-status", List.of("STUDENT", "SYSTEM_ADMIN")),
            new PublicRoute("getInvoiceSyncStatus", Owner.INTEGRATION, GET,
                    "/api/v1/invoices/{id}/sync-status", List.of("STUDENT", "FINANCE_ADMIN", "SYSTEM_ADMIN")),
            new PublicRoute("listIntegrationTasks", Owner.INTEGRATION, GET, "/api/v1/integrations/tasks", SYSTEM),
            new PublicRoute("getIntegrationTask", Owner.INTEGRATION, GET, "/api/v1/integrations/tasks/{id}", SYSTEM),
            new PublicRoute("replayIntegrationTask", Owner.INTEGRATION, POST, "/api/v1/integrations/tasks/{id}/replay", SYSTEM),
            new PublicRoute("listMappings", Owner.INTEGRATION, GET, "/api/v1/integrations/mappings", SYSTEM),
            new PublicRoute("putMapping", Owner.INTEGRATION, PUT,
                    "/api/v1/integrations/mappings/{entityType}/{internalId}", SYSTEM),
            new PublicRoute("listDeadMessages", Owner.INTEGRATION, GET, "/api/v1/integrations/dead-messages", SYSTEM),
            new PublicRoute("listIntegrationAudit", Owner.INTEGRATION, GET, "/api/v1/integrations/audit", SYSTEM),
            new PublicRoute("scheduleReconciliation", Owner.INTEGRATION, POST, "/api/v1/integrations/reconcile", SYSTEM));

    static final List<PublicRoute> ROUTES = List.of(
            new PublicRoute("putFeePolicy", Owner.BILLING, PUT, "/api/v1/admin/terms/{id}/fee-policy", FINANCE),
            new PublicRoute("getAdminFeePolicy", Owner.BILLING, GET, "/api/v1/admin/terms/{id}/fee-policy", FINANCE),
            new PublicRoute("listMyInvoices", Owner.BILLING, GET, "/api/v1/invoices/me", STUDENT),
            new PublicRoute("listInvoices", Owner.BILLING, GET, "/api/v1/admin/invoices", FINANCE),
            new PublicRoute("finalizeInvoices", Owner.BILLING, POST, "/api/v1/admin/terms/{id}/finalize-invoices", FINANCE),
            new PublicRoute("getFinalizationStatus", Owner.BILLING, GET, "/api/v1/admin/terms/{id}/finalization-status", FINANCE),
            new PublicRoute("simulatePayment", Owner.BILLING, POST, "/api/v1/invoices/{id}/simulate-payment", FINANCE),
            new PublicRoute("getAvailability", Owner.ENROLLMENT, GET, "/api/v1/sections/{id}/availability", CATALOG_READERS),
            new PublicRoute("getMe", Owner.STUDENT, GET, "/api/v1/me", STUDENT),
            new PublicRoute("createRegistration", Owner.ENROLLMENT, POST, "/api/v1/registrations", STUDENT),
            new PublicRoute("cancelRegistration", Owner.ENROLLMENT, DELETE, "/api/v1/registrations/{id}", STUDENT),
            new PublicRoute("listRegistrations", Owner.ENROLLMENT, GET, "/api/v1/registrations/me", STUDENT),
            new PublicRoute("listTerms", Owner.CATALOG, GET, "/api/v1/terms", CATALOG_READERS),
            new PublicRoute("listSections", Owner.CATALOG, GET, "/api/v1/sections", CATALOG_READERS),
            new PublicRoute("createTerm", Owner.CATALOG, POST, "/api/v1/admin/terms", ACADEMIC),
            new PublicRoute("patchTerm", Owner.CATALOG, PATCH, "/api/v1/admin/terms/{id}", ACADEMIC),
            new PublicRoute("createCourse", Owner.CATALOG, POST, "/api/v1/admin/courses", ACADEMIC),
            new PublicRoute("listAdminCourses", Owner.CATALOG, GET, "/api/v1/admin/courses", ACADEMIC),
            new PublicRoute("listAdminTermOptions", Owner.CATALOG, GET, "/api/v1/admin/term-options", List.of("FINANCE_ADMIN", "SYSTEM_ADMIN")),
            new PublicRoute("patchCourse", Owner.CATALOG, PATCH, "/api/v1/admin/courses/{id}", ACADEMIC),
            new PublicRoute("createSection", Owner.CATALOG, POST, "/api/v1/admin/sections", ACADEMIC),
            new PublicRoute("patchSection", Owner.CATALOG, PATCH, "/api/v1/admin/sections/{id}", ACADEMIC),
            new PublicRoute("publishSection", Owner.CATALOG, POST, "/api/v1/admin/sections/{id}/publish", ACADEMIC),
            new PublicRoute("prepareTerm", Owner.CATALOG, POST, "/api/v1/admin/terms/{id}/prepare", ACADEMIC),
            new PublicRoute("openTerm", Owner.CATALOG, POST, "/api/v1/admin/terms/{id}/open", ACADEMIC),
            new PublicRoute("closeTerm", Owner.CATALOG, POST, "/api/v1/admin/terms/{id}/close", ACADEMIC),
            new PublicRoute("getRegistrationStatus", Owner.CATALOG, GET, "/api/v1/admin/terms/{id}/registration-status", ACADEMIC));

    @Bean
    @Profile("s1")
    RouteLocator s1Routes(RouteLocatorBuilder builder, Environment environment) {
        var publicRoutes = enabledRoutes(environment);
        var upstreams = new EnumMap<Owner, URI>(Owner.class);
        for (Owner owner : publicRoutes.stream().map(PublicRoute::owner).distinct().toList()) {
            String key = "SDU_GATEWAY_" + owner.name() + "_BASE_URL";
            var uri = URI.create(environment.getRequiredProperty(key));
            if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                    || !(uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))
                    || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException(key + " must be an HTTP or HTTPS service origin");
            }
            upstreams.put(owner, uri);
        }

        var routes = builder.routes();
        for (int index = 0; index < publicRoutes.size(); index++) {
            var route = publicRoutes.get(index);
            int order = index;
            routes.route(route.id(), spec -> {
                var target = spec.order(order).method(route.method()).and().path(false, route.path())
                        .filters(filters -> {
                            filters.removeRequestHeader("X-Student-Id");
                            if (operationalApi(route.owner())) {
                                filters.filter((exchange, chain) -> chain.filter(exchange).onErrorResume(
                                        S1GatewayRoutes::upstreamUnavailable, failure ->
                                                GatewaySecurity.error(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                                                        "DEPENDENCY_UNAVAILABLE")));
                            }
                            return filters;
                        });
                if (operationalApi(route.owner())) target.metadata("connect-timeout", 2_000);
                if (!GET.equals(route.method()) || operationalApi(route.owner())) {
                    target.metadata("response-timeout", 7_000);
                }
                return target.uri(upstreams.get(route.owner()));
            });
        }
        return routes.build();
    }

    static List<PublicRoute> enabledRoutes(Environment environment) {
        var routes = new ArrayList<>(ROUTES);
        if (environment.containsProperty("SDU_GATEWAY_INTEGRATION_BASE_URL")) routes.addAll(INTEGRATION_ROUTES);
        if (environment.containsProperty("SDU_GATEWAY_ANALYTICS_BASE_URL")) routes.addAll(ANALYTICS_ROUTES);
        return List.copyOf(routes);
    }

    private static boolean operationalApi(Owner owner) {
        return owner == Owner.INTEGRATION || owner == Owner.ANALYTICS;
    }

    private static boolean upstreamUnavailable(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.io.IOException || cause instanceof java.util.concurrent.TimeoutException
                    || cause instanceof io.netty.handler.timeout.ReadTimeoutException
                    || cause instanceof ResponseStatusException status
                    && (status.getStatusCode().value() == 504 || status.getStatusCode().value() == 502)) return true;
        }
        return false;
    }

    @Bean
    HttpClientCustomizer disableGatewayTransportRetry() {
        return client -> client.disableRetry(true);
    }

    enum Owner { STUDENT, CATALOG, ENROLLMENT, BILLING, INTEGRATION, ANALYTICS }

    record PublicRoute(String id, Owner owner, HttpMethod method, String path, List<String> roles) {}
}
