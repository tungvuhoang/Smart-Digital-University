package vn.sdu.enrollment.config;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import vn.sdu.enrollment.adapters.http.StudentClient;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "SDU_ENROLLMENT_STUDENT_BASE_URL")
class StudentClientConfiguration {
    @Bean
    StudentClient studentClient(@Value("${SDU_ENROLLMENT_STUDENT_BASE_URL}") String student,
                                @Value("${SDU_ENROLLMENT_ISSUER}") String issuer,
                                @Value("${SDU_ENROLLMENT_ISSUER_CA}") Resource issuerCa,
                                @Value("${SDU_ENROLLMENT_CLIENT_SECRET_FILE}") Path secret) throws Exception {
        return new StudentClient(student, issuer, issuerCa, Files.readString(secret).strip());
    }
}
