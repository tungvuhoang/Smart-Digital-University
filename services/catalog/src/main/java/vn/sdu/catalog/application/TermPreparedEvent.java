package vn.sdu.catalog.application;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import vn.sdu.catalog.domain.CatalogRecords.FrozenFeePolicy;

record TermPreparedEvent(UUID id, String body, String hash) {
    static TermPreparedEvent create(PreparationManifest manifest, String manifestHash, long version,
                                    OffsetDateTime at, FrozenFeePolicy policy, UUID correlationId) {
        var id = UUID.randomUUID();
        var data = manifest.fields();
        data.put("manifestHash", manifestHash);
        data.put("feePolicy", new TreeMap<>(Map.of(
                "feePolicyId", policy.id().toString(),
                "unitPriceVnd", policy.unitPriceVnd(),
                "currency", "VND",
                "status", "FROZEN",
                "version", policy.version())));
        var envelope = new TreeMap<String, Object>();
        envelope.put("eventId", id.toString());
        envelope.put("eventType", "TermRegistrationPrepared.v1");
        envelope.put("occurredAt", at.toInstant().toString());
        envelope.put("correlationId", correlationId.toString());
        envelope.put("causationId", null);
        envelope.put("producer", "catalog-service");
        envelope.put("aggregateType", "CatalogTerm");
        envelope.put("aggregateId", manifest.termId().toString());
        envelope.put("aggregateVersion", version);
        envelope.put("data", data);
        String body = PreparationManifest.json(envelope);
        return new TermPreparedEvent(id, body, PreparationManifest.hash(body));
    }
}
