package vn.sdu.integration.application;

import java.util.UUID;

public record IntegrationEvent(UUID eventId, String eventType, UUID correlationId, String aggregateType,
                               UUID aggregateId, long aggregateVersion, String routingKey, UUID studentId,
                               UUID termId, String target, String resourceKey, long desiredVersion,
                               String desiredState, String operation, String payload, String dataHash,
                               String envelopeHash) {}
