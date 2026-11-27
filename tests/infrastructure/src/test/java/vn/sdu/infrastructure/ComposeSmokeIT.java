package vn.sdu.infrastructure;

import java.nio.file.Path;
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
}
