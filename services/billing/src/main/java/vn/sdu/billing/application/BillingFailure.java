package vn.sdu.billing.application;

public enum BillingFailure {
    INVALID_REQUEST(400),
    INVALID_CURSOR(400),
    RESOURCE_NOT_FOUND(404),
    IMMUTABLE_RESOURCE(409),
    TERM_NOT_CLOSED(409),
    SNAPSHOT_CONFLICT(409),
    VERSION_MISMATCH(412),
    REQUEST_TOO_LARGE(413),
    INVALID_BUSINESS_CONFIGURATION(422),
    PRECONDITION_REQUIRED(428),
    INTERNAL_ERROR(500),
    CONCURRENT_UPDATE_RETRY(503),
    DEPENDENCY_UNAVAILABLE(503);

    private final int status;

    BillingFailure(int status) {
        this.status = status;
    }

    public Rejected rejection() {
        return new Rejected(this);
    }

    public static final class Rejected extends RuntimeException {
        private final BillingFailure failure;

        private Rejected(BillingFailure failure) {
            super(failure.name());
            this.failure = failure;
        }

        public int status() {
            return failure.status;
        }

        public String code() {
            return failure.name();
        }
    }
}
