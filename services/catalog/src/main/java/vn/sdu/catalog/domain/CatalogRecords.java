package vn.sdu.catalog.domain;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.UUID;

public final class CatalogRecords {
    private CatalogRecords() {}

    public record Term(UUID id, String code, String name, OffsetDateTime openAt, OffsetDateTime closeAt,
                       OffsetDateTime paymentDueAt, String preparationStatus, String registrationStatus,
                       long registrationVersion, long manifestVersion, String manifestHash, String manifestPayload,
                       UUID feePolicyId, UUID closureId, long version) {}

    public record Course(UUID id, String code, String name, int defaultCredits, long version) {}

    public record Section(UUID id, UUID termId, UUID courseId, String code, String courseCodeSnapshot,
                          String courseNameSnapshot, int credits, int capacity, String publicationStatus,
                          String snapshotHash, OffsetDateTime publishedAt, long version) {}

    public record Slot(UUID id, int dayOfWeek, LocalTime startTime, LocalTime endTime) {}

    public record ManifestSection(UUID sectionId, long snapshotVersion, String snapshotHash) {}

    public record PreparationJob(UUID id, UUID termId, String status, String manifestHash, int attempts,
                                 OffsetDateTime nextAttemptAt, OffsetDateTime leaseUntil, UUID claimToken,
                                 String lastErrorCode, OffsetDateTime updatedAt) {}

    public record PreparationOrigin(String issuer, String subject, UUID correlationId) {}

    public record FrozenFeePolicy(UUID id, long unitPriceVnd, long version) {}
}
