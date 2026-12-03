package vn.sdu.catalog.application;

public enum CatalogFailure {
    INVALID_REQUEST(400),
    RESOURCE_NOT_FOUND(404),
    TERM_NOT_READY(409),
    REGISTRATION_NOT_OPEN(409),
    REGISTRATION_CLOSED(409),
    CLOSING_NOT_ALLOWED_YET(409),
    DUPLICATE_CODE(409),
    IMMUTABLE_RESOURCE(409),
    VERSION_MISMATCH(412),
    REQUEST_TOO_LARGE(413),
    INVALID_BUSINESS_CONFIGURATION(422),
    PRECONDITION_REQUIRED(428),
    INTERNAL_ERROR(500),
    CONCURRENT_UPDATE_RETRY(503),
    DEPENDENCY_UNAVAILABLE(503),
    RESOURCE_INTEGRITY_BLOCKED(503);

    private final int status;

    CatalogFailure(int status) {
        this.status = status;
    }

    public Rejected rejection() {
        return new Rejected(this);
    }

    public static final class Rejected extends RuntimeException {
        private final CatalogFailure failure;

        private Rejected(CatalogFailure failure) {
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
