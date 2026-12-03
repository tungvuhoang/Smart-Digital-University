package vn.sdu.enrollment.adapters.messaging;

@FunctionalInterface
public interface InboxHandler {
    // Implementations participate in the caller's transaction and acquire further domain locks in the approved order.
    void apply(InboxEvent event);

    // Check immutable state under the inbox locks before inserting the receipt or writing local effects.
    default Runnable prepare(InboxEvent event) {
        return () -> apply(event);
    }

    // Older or equal versions still have to be valid snapshots before receiving an ignored outcome.
    default void validateIgnored(InboxEvent event) {}

    // Runs in the quarantine transaction so evidence and any integrity block commit together.
    default void recordRejection(InboxEvent event, String reason) {}

    default void recordRejectionUnderTermLock(InboxEvent event, String reason) {
        recordRejection(event, reason);
    }

    // Permanent domain rejection. The processor rolls back all effects before persisting quarantine.
    final class Rejected extends RuntimeException {
        public Rejected(String reason) {
            super(reason);
        }
    }
}
