package vn.sdu.billing.domain;

import java.time.Instant;
import java.util.UUID;

public record FeePolicy(UUID feePolicyId, UUID termId, long unitPriceVnd, String currency, String status,
                        long version, Instant frozenAt) {
    public static final long MAX_UNIT_PRICE = 375_299_968_947_541L;

    public boolean frozen() {
        return "FROZEN".equals(status);
    }
}
