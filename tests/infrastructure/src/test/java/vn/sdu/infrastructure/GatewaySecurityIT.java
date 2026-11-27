package vn.sdu.infrastructure;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GatewaySecurityIT {
    @TempDir
    Path directory;

    @Test
    void foundationRejectsInvalidAudienceInternalAndWrongRole() throws Exception {
        try (var foundation = new FoundationCompose(directory)) {
            foundation.up();
            var student = foundation.studentToken();
            var service = foundation.serviceToken();

            assertEquals(403, foundation.status("GET", "/internal/v1/students", student, null, null));
            assertEquals(401, foundation.status("GET", "/api/v1/me", service, null, null));
            assertEquals(403, foundation.status("POST", "/api/v1/admin/courses", student, "{}", null));
            assertEquals(413, foundation.status("POST", "/api/v1/registrations", student, " ".repeat(65537), null));
            assertEquals(413, foundation.chunkedPostStatus("/api/v1/registrations", student, " ".repeat(65537)));
            assertEquals(403, foundation.status("OPTIONS", "/api/v1/me", null, null, "https://unapproved.example"));
            assertEquals(404, foundation.status("POST", "/api/v1/registrations", student,
                    "{" + " ".repeat(65534) + "}", null));
            for (int i = 0; i < 9; i++) {
                int status = foundation.status("POST", "/api/v1/registrations", student, "{}", null);
                assertEquals(404, status);
            }
            assertEquals(429, foundation.status("POST", "/api/v1/registrations", student, "{}", null));
        }
    }
}
