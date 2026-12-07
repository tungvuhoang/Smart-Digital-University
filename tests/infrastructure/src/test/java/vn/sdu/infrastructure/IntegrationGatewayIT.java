package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import static vn.sdu.infrastructure.BillingGatewayIT.expect;
import static vn.sdu.infrastructure.BillingGatewayIT.expectJson;
import static vn.sdu.infrastructure.IntegrationApiIT.request;

class IntegrationGatewayIT {
    @TempDir(cleanup = CleanupMode.ON_SUCCESS) Path directory;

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
