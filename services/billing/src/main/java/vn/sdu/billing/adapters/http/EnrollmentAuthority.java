package vn.sdu.billing.adapters.http;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.web.util.UriUtils;
import tools.jackson.core.JacksonException;
import vn.sdu.billing.application.BillingFailure;
import vn.sdu.billing.domain.EnrollmentLifecycle;
import vn.sdu.billing.domain.FinalSnapshotPage;

public final class EnrollmentAuthority {
    private final BillingServiceClient client;
    private final String address;

    public EnrollmentAuthority(BillingServiceClient client, String address) {
        this.client = client;
        this.address = BillingServiceClient.address(address, false).toString().replaceFirst("/$", "");
    }

    public EnrollmentLifecycle lifecycle(UUID term, UUID correlation) {
        var response = lifecycleResponse(term, correlation);
        if (response == null || response.status().value() != 200 || response.body() == null) {
            throw new IllegalStateException("Enrollment lifecycle unavailable");
        }
        return EnrollmentLifecycle.fromAuthority(response.body(), term);
    }

    public EnrollmentLifecycle finalizationLifecycle(UUID term, UUID correlation) {
        try {
            var response = lifecycleResponse(term, correlation);
            if (response != null && response.status().value() == 404) {
                throw BillingFailure.RESOURCE_NOT_FOUND.rejection();
            }
            if (response == null || response.status().value() != 200 || response.body() == null) {
                throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
            }
            return EnrollmentLifecycle.fromLifecycleResponse(response.body(), term);
        } catch (BillingFailure.Rejected rejection) {
            throw rejection;
        } catch (EnrollmentLifecycle.InvalidDueDate invalid) {
            throw BillingFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        } catch (EnrollmentLifecycle.InvalidClosure invalid) {
            throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        } catch (RuntimeException unavailable) {
            throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
    }

    private BillingServiceClient.Response lifecycleResponse(UUID term, UUID correlation) {
        var uri = URI.create(address + "/internal/v1/terms/" + term + "/registration-status");
        return client.get(uri, "enrollment.term.read", correlation).block();
    }

    public FinalSnapshotPage snapshot(UUID term, UUID closure, String cursor, UUID correlation) {
        String encoded = cursor == null ? "" : "&cursor=" + UriUtils.encode(cursor, StandardCharsets.UTF_8);
        var uri = URI.create(address + "/internal/v1/terms/" + term + "/registrations?closureId=" + closure
                + "&size=" + FinalSnapshotPage.MAX_SIZE + encoded);
        BillingServiceClient.Response response;
        try {
            response = client.get(uri, "enrollment.snapshot.read", correlation).block();
        } catch (JacksonException invalid) {
            throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        } catch (RuntimeException dependency) {
            throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
        if (response == null) throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
        int status = response.status().value();
        if (status == 400 && response.body() != null
                && "INVALID_CURSOR".equals(response.body().path("code").asString(""))) {
            throw BillingFailure.INVALID_CURSOR.rejection();
        }
        if (status == 409 || status == 404) throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        if (status != 200) throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
        if (response.body() == null) throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        try {
            return FinalSnapshotPage.parse(response.body());
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "SDU_BILLING_ENROLLMENT_BASE_URL")
    static class EnrollmentAuthorityConfiguration {
        @Bean
        EnrollmentAuthority billingEnrollmentAuthority(@Value("${SDU_BILLING_ENROLLMENT_BASE_URL}") String enrollment,
                @Value("${SDU_BILLING_ISSUER}") String issuer, @Value("${SDU_BILLING_ISSUER_CA}") Resource ca,
                @Value("${SDU_BILLING_CLIENT_SECRET_FILE}") Path secret) throws Exception {
            return new EnrollmentAuthority(new BillingServiceClient(issuer, ca, Files.readString(secret).strip()),
                    enrollment);
        }
    }
}
