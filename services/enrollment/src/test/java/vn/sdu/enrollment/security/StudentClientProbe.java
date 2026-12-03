package vn.sdu.enrollment.security;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.springframework.core.io.FileSystemResource;
import vn.sdu.enrollment.adapters.http.StudentClient;
import vn.sdu.enrollment.api.RegistrationCreate;
import vn.sdu.enrollment.application.RegistrationDeadline;
import vn.sdu.enrollment.application.RegistrationValidation.Rejected;

/** Invoked by the infrastructure integration fixture through the packaged runtime classpath. */
public final class StudentClientProbe {
    public static void main(String[] args) throws Exception {
        String issuer = args[0];
        var ca = new FileSystemResource(args[1]);
        var decoder = new EnrollmentSecurity().enrollmentJwtDecoder(issuer, issuer + "/protocol/openid-connect/certs", ca);
        var jwt = decoder.decode(System.getenv("SDU_PROBE_USER_TOKEN")).block(Duration.ofSeconds(10));
        var client = new StudentClient(args[2], issuer, ca, Files.readString(Path.of(args[3])).strip());
        long start = System.nanoTime();
        var deadline = RegistrationDeadline.start();
        try {
            RegistrationCreate.parse(System.getenv("SDU_PROBE_BODY").getBytes(StandardCharsets.UTF_8));
            var evidence = client.prepare(jwt, UUID.fromString(args[4]), deadline);
            System.out.printf("PROBE_RESULT 200 %s %d%n", evidence.studentId(), evidence.statusVersion());
        } catch (Rejected rejection) {
            System.out.printf("PROBE_RESULT %d %s %d%n", rejection.failure().status(), rejection.failure(),
                    Duration.ofNanos(System.nanoTime() - start).toMillis());
        }
    }
}
