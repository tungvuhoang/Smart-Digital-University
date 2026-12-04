package vn.sdu.billing.adapters.http;

import java.net.URI;
import java.util.UUID;
import vn.sdu.billing.domain.EnrollmentLifecycle;

public final class EnrollmentAuthority {
    private final BillingServiceClient client;
    private final String address;

    public EnrollmentAuthority(BillingServiceClient client, String address) {
        this.client = client;
        this.address = BillingServiceClient.address(address, false).toString().replaceFirst("/$", "");
    }

    public EnrollmentLifecycle lifecycle(UUID term, UUID correlation) {
        var uri = URI.create(address + "/internal/v1/terms/" + term + "/registration-status");
        var response = client.get(uri, "enrollment.term.read", correlation).block();
        if (response == null || response.status().value() != 200 || response.body() == null) {
            throw new IllegalStateException("Enrollment lifecycle unavailable");
        }
        return EnrollmentLifecycle.fromAuthority(response.body(), term);
    }
}
