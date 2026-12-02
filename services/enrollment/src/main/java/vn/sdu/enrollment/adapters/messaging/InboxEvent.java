package vn.sdu.enrollment.adapters.messaging;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record InboxEvent(UUID eventId, String type, String producer, String aggregateType, UUID aggregateId,
                         UUID termId, long version, UUID correlationId, JsonNode data, String dataHash,
                         String envelopeHash) {}
