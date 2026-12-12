package vn.sdu.analytics.adapters.messaging;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record InboxEvent(UUID id, String type, String aggregateType, UUID aggregateId, long version,
                         String occurredAt, JsonNode data, String dataHash, String envelopeHash) {}
