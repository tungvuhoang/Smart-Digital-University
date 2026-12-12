package vn.sdu.analytics.adapters.http;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;
import vn.sdu.analytics.domain.ActiveCohort;
import vn.sdu.analytics.domain.FinalSnapshotPage;

@Component
@ConditionalOnProperty(name = "SDU_ANALYTICS_ENROLLMENT_BASE_URL")
public class AcademicAuthorities {
    private final AnalyticsServiceClient client;
    private final URI enrollment;
    private final URI student;

    public AcademicAuthorities(@Value("${SDU_ANALYTICS_ENROLLMENT_BASE_URL}") String enrollment,
                              @Value("${SDU_ANALYTICS_STUDENT_BASE_URL}") String student,
                              @Value("${SDU_ANALYTICS_ISSUER}") String issuer,
                              @Value("${SDU_ANALYTICS_ISSUER_CA}") Resource ca,
                              @Value("${SDU_ANALYTICS_CLIENT_SECRET_FILE}") Path credential) throws Exception {
        this.enrollment = AnalyticsServiceClient.address(enrollment,false);
        this.student = AnalyticsServiceClient.address(student,false);
        client = new AnalyticsServiceClient(issuer,ca,Files.readString(credential).strip());
    }

    public FinalSnapshotPage snapshot(UUID term, UUID closure, String cursor, UUID correlation) {
        String suffix = cursor == null ? "" : "&cursor=" + UriUtils.encode(cursor, StandardCharsets.UTF_8);
        var uri = enrollment.resolve("/internal/v1/terms/" + term + "/registrations?closureId=" + closure + "&size=100" + suffix);
        return FinalSnapshotPage.parse(get(uri,"enrollment.snapshot.read",correlation));
    }

    public ActiveCohort cohort(UUID correlation) {
        return ActiveCohort.parse(get(student.resolve("/internal/v1/students?status=ACTIVE"),"student.cohort.read",correlation));
    }

    private JsonNode get(URI uri, String scope, UUID correlation) {
        var response = client.get(uri,scope,correlation).block();
        if (response != null && response.status().value() == 400 && response.body() != null
                && "INVALID_CURSOR".equals(response.body().path("code").asString(""))) {
            throw new InvalidCursor();
        }
        if (response == null || response.status().value() != 200 || response.body() == null) {
            throw new IllegalStateException("Academic authority did not return a complete response");
        }
        return response.body();
    }

    public static final class InvalidCursor extends IllegalArgumentException {}
}
