package vn.sdu.billing.adapters.http;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.util.UriUtils;
import vn.sdu.billing.application.BillingFailure;

public final class StudentIdentity {
    private static final Set<String> FIELDS = Set.of("studentId", "issuer", "subject");
    private final BillingServiceClient client;
    private final URI address;

    private StudentIdentity(BillingServiceClient client, String address) {
        this.client = client;
        this.address = BillingServiceClient.address(address, false);
    }

    public UUID resolve(Jwt caller, UUID correlation) {
        String issuer = caller.getIssuer().toString();
        String subject = caller.getSubject();
        String segment = UriUtils.encode(subject, StandardCharsets.UTF_8).replace(".", "%2E");
        String query = UriUtils.encode(issuer, StandardCharsets.UTF_8);
        URI target = address.resolve("/internal/v1/students/by-sub/" + segment + "?issuer=" + query);
        try {
            var response = client.get(target, "student.identity.read", correlation).block();
            if (response == null || response.body() == null) throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
            var body = response.body();
            if (response.status().value() == 404 && "RESOURCE_NOT_FOUND".equals(body.path("code").asString(""))) {
                throw BillingFailure.RESOURCE_NOT_FOUND.rejection();
            }
            if (response.status().value() != 200 || !body.isObject() || !Set.copyOf(body.propertyNames()).equals(FIELDS)
                    || !issuer.equals(body.path("issuer").asString("")) || !subject.equals(body.path("subject").asString(""))) {
                throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
            }
            String raw = body.required("studentId").asString();
            UUID studentId = UUID.fromString(raw);
            if (!studentId.toString().equals(raw)) throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
            return studentId;
        } catch (BillingFailure.Rejected rejection) {
            throw rejection;
        } catch (RuntimeException dependencyFailure) {
            throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "SDU_BILLING_STUDENT_BASE_URL")
    static class StudentIdentityConfiguration {
        @Bean
        StudentIdentity billingStudentIdentity(@Value("${SDU_BILLING_STUDENT_BASE_URL}") String student,
                @Value("${SDU_BILLING_ISSUER}") String issuer, @Value("${SDU_BILLING_ISSUER_CA}") Resource ca,
                @Value("${SDU_BILLING_CLIENT_SECRET_FILE}") Path secretFile) throws Exception {
            return new StudentIdentity(new BillingServiceClient(issuer, ca, Files.readString(secretFile).strip()), student);
        }
    }
}
