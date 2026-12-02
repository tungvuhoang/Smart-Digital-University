package vn.sdu.enrollment.adapters.messaging;

@FunctionalInterface
public interface InboxHandler {
    // Implementations participate in the caller's transaction and acquire further domain locks in the approved order.
    void apply(InboxEvent event);

    // Permanent domain rejection. The processor rolls back all effects before persisting quarantine.
    final class Rejected extends RuntimeException {
        public Rejected(String reason) {
            super(reason);
        }
    }
}
