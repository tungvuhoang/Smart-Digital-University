package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static vn.sdu.infrastructure.BillingGatewayIT.expect;
import static vn.sdu.infrastructure.BillingGatewayIT.expectJson;
import static vn.sdu.infrastructure.IntegrationApiIT.request;

class IntegrationGatewayIT {
    @TempDir(cleanup = CleanupMode.ON_SUCCESS) Path directory;

    @Test
    void exposesRestrictedAuditMetadataWithFiltersAndStableOrder() throws Exception {
        try (var stack = new IntegrationApiIT.Stack(directory)) {
            String path = "/api/v1/integrations/audit";
            String admin = stack.apps.foundation().systemAdminToken();
            expect(request(stack.gateway(), "GET", path, null, null, Map.of()), 401, "UNAUTHENTICATED");
            expect(request(stack.gateway(), "GET", path, stack.apps.foundation().financeAdminToken(), null,
                    Map.of()), 403, "FORBIDDEN");
            UUID correlation = UUID.randomUUID();
            UUID other = UUID.randomUUID();
            stack.esb.execute("INSERT INTO integration_audit(audit_id,actor,action,reason,correlation_id,outcome,metadata,created_at) "
                    + "VALUES ('84000000-0000-4000-8000-000000000001','private-actor','ACTION','private-reason','"
                    + correlation + "','SUCCESS','{\"secret\":\"hidden\"}','2026-12-02T03:00:04Z')");
            stack.esb.execute("INSERT INTO integration_audit(audit_id,actor,action,reason,correlation_id,outcome,metadata,created_at) "
                    + "VALUES ('84000000-0000-4000-8000-000000000002','other','ACTION','private','"
                    + other + "','SUCCESS','{}','2026-12-02T03:00:05Z')");
            var page = expectJson(request(stack.gateway(), "GET", path + "?correlationId=" + correlation,
                    admin, null, Map.of()), 200);
            assertEquals(1, page.required("totalElements").asInt());
            var row = page.at("/items/0");
            assertEquals(java.util.Set.of("auditId", "taskId", "eventId", "action", "outcome",
                    "correlationId", "createdAt"), java.util.Set.copyOf(row.propertyNames()));
            assertEquals(correlation.toString(), row.required("correlationId").asString());
            expect(request(stack.gateway(), "GET", path + "?taskId=invalid", admin, null, Map.of()),
                    400, "INVALID_REQUEST");
        }
    }

    @Test
    void forwardsCanonicalOperationsAndRejectsOtherPathsAndRoles() throws Exception {
        try (var stack = new IntegrationApiIT.Stack(directory)) {
            String gateway = stack.gateway();
            String admin = stack.apps.foundation().systemAdminToken();
            String student = stack.apps.foundation().studentToken();
            String finance = stack.apps.foundation().financeAdminToken();
            String registr = "/api/v1/registrations/" + UUID.randomUUID() + "/sync-status";
            String invoice = "/api/v1/invoices/" + UUID.randomUUID() + "/sync-status";
            String tasks = "/api/v1/integrations/tasks";
            expect(request(gateway, "GET", registr, student, null, Map.of()), 404, "RESOURCE_NOT_FOUND");
            expect(request(gateway, "GET", invoice, finance, null, Map.of()), 404, "RESOURCE_NOT_FOUND");
            expectJson(request(gateway, "GET", tasks + "?page=9007199254740991&size=100", admin, null, Map.of()), 200);
            expect(request(gateway, "GET", tasks, finance, null, Map.of()), 403, "FORBIDDEN");
            expect(request(gateway, "GET", tasks + "/raw/payload", admin, null, Map.of()), 403, "FORBIDDEN");
            expect(request(gateway, "POST", "/api/v1/integrations/reconcile", admin, " ".repeat(65537),
                    Map.of()), 413, "REQUEST_TOO_LARGE");
            stack.esb.kill();
            expect(request(gateway, "GET", tasks, admin, null, Map.of()), 503, "DEPENDENCY_UNAVAILABLE");
        }
    }
}
