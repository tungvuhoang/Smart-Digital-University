package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ComposeSmokeIT {
    @TempDir
    Path directory;

    @Test
    void foundationHealthy() throws Exception {
        try (var foundation = new FoundationCompose(directory)) {
            foundation.up();
            assertEquals(foundation.origin() + "/realms/sdu", foundation.issuer());
            foundation.assertPrivate("postgres", 5432);
            foundation.assertPrivate("rabbitmq", 5672);
            foundation.assertPrivate("rabbitmq", 15672);
            foundation.assertPrivate("keycloak", 8443);
        }
    }

    @Test
    void s1ProfileStartsPrivateCoreServices() throws Exception {
        try (var foundation = new FoundationCompose(directory, null, true)) {
            foundation.upS1();
            var student = foundation.studentToken();
            assertEquals(200, foundation.status("GET", "/api/v1/me", student, null, null));
            assertEquals(200, foundation.status("GET", "/api/v1/terms", student, null, null));
            assertEquals(200, foundation.status("GET", "/api/v1/registrations/me", student, null, null));
            assertEquals(201, foundation.status("PUT", "/api/v1/admin/terms/" + UUID.randomUUID() + "/fee-policy",
                    foundation.financeAdminToken(), "{\"unitPriceVnd\":480000,\"currency\":\"VND\"}", null));
            for (String service : FoundationCompose.S1_SERVICES) foundation.assertPrivate(service, 8080);
            foundation.assertPrivate("postgres", 5432);
            foundation.assertPrivate("rabbitmq", 5672);
            foundation.assertPrivate("keycloak", 8443);
        }
    }
}
