package vn.sdu.billing.domain;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public record EnrollmentLifecycle(UUID termId, String status, long version, Instant openAt, Instant closeAt,
                                  Instant dueAt, UUID feePolicyId, UUID closureId, Long count,
                                  String snapshotHash, Instant closedAt) {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Set<String> FIELDS = Set.of("termId", "status", "version", "registrationOpenAt",
            "registrationCloseAt", "paymentDueAt", "feePolicyId", "closureId", "registrationCount",
            "snapshotHash", "closedAt");
    private static final long MAX_SAFE = 9_007_199_254_740_991L;

    public static EnrollmentLifecycle fromEvent(JsonNode body) {
        return read(body, "termVersion");
    }

    public static EnrollmentLifecycle fromAuthority(JsonNode body, UUID term) {
        var result = fromLifecycleResponse(body, term);
        if (!List.of("OPEN", "CLOSED").contains(result.status())) {
            throw new IllegalArgumentException("Enrollment lifecycle cannot seed Billing");
        }
        return result;
    }

    public static EnrollmentLifecycle fromLifecycleResponse(JsonNode body, UUID term) {
        if (!body.isObject() || !Set.copyOf(body.propertyNames()).equals(FIELDS)) {
            throw new IllegalArgumentException("Invalid Enrollment lifecycle shape");
        }
        var result = read(body, "version");
        if (!term.equals(result.termId())
                || !List.of("PREPARING", "READY", "OPEN", "CLOSED").contains(result.status())) {
            throw new IllegalArgumentException("Invalid Enrollment lifecycle identity or status");
        }
        return result;
    }

    private static EnrollmentLifecycle read(JsonNode body, String versionField) {
        var closure = body.required("closureId");
        var count = body.required("registrationCount");
        var hash = body.required("snapshotHash");
        var closed = body.required("closedAt");
        Instant closeAt = timestamp(body.required("registrationCloseAt"));
        Instant dueAt;
        try {
            dueAt = timestamp(body.required("paymentDueAt"));
        } catch (IllegalArgumentException | java.time.DateTimeException malformed) {
            throw new InvalidDueDate();
        }
        if (!closeAt.isBefore(dueAt)) throw new InvalidDueDate();
        return validated(body, versionField, closeAt, dueAt, closure, count, hash, closed);
    }

    private static EnrollmentLifecycle validated(JsonNode body, String versionField, Instant closeAt,
            Instant dueAt, JsonNode closure, JsonNode count, JsonNode hash, JsonNode closed) {
        var result = new EnrollmentLifecycle(uuid(body.required("termId")), body.required("status").asString(),
                integer(body.required(versionField), 1), timestamp(body.required("registrationOpenAt")),
                closeAt, dueAt,
                uuid(body.required("feePolicyId")), closure.isNull() ? null : uuid(closure),
                count.isNull() ? null : integer(count, 0), hash.isNull() ? null : hash.asString(),
                closed.isNull() ? null : timestamp(closed));
        boolean completeClosure = result.closureId != null && result.count != null && result.snapshotHash != null
                && result.snapshotHash.matches("[0-9a-f]{64}") && result.closedAt != null
                && !result.closedAt.isBefore(result.closeAt);
        boolean noClosure = closure.isNull() && count.isNull() && hash.isNull() && closed.isNull();
        if (!result.openAt.isBefore(result.closeAt)) {
            throw new IllegalArgumentException("Inconsistent Enrollment lifecycle");
        }
        if (result.status.equals("CLOSED") ? !completeClosure : !noClosure) {
            throw new InvalidClosure();
        }
        return result;
    }

    public static final class InvalidDueDate extends IllegalArgumentException {}

    public static final class InvalidClosure extends IllegalArgumentException {}

    public static EnrollmentLifecycle persisted(String json) {
        return read(JSON.readTree(json), "version");
    }

    public String json() {
        var data = JSON.createObjectNode().put("termId", termId.toString()).put("status", status)
                .put("version", version).put("registrationOpenAt", openAt.toString())
                .put("registrationCloseAt", closeAt.toString()).put("paymentDueAt", dueAt.toString())
                .put("feePolicyId", feePolicyId.toString()).put("snapshotHash", snapshotHash);
        data.put("closureId", closureId == null ? null : closureId.toString());
        data.put("registrationCount", count);
        data.put("closedAt", closedAt == null ? null : closedAt.toString());
        return JSON.writeValueAsString(data);
    }

    public boolean canAdvanceTo(EnrollmentLifecycle next) {
        return !status.equals("CLOSED") && !status.equals(next.status) && openAt.equals(next.openAt)
                && closeAt.equals(next.closeAt) && dueAt.equals(next.dueAt) && feePolicyId.equals(next.feePolicyId);
    }

    private static long integer(JsonNode value, int minimum) {
        if (!value.isNumber()) throw new IllegalArgumentException("Expected lifecycle integer");
        long result = value.decimalValue().longValueExact();
        if (result < minimum || result > MAX_SAFE) throw new IllegalArgumentException("Lifecycle integer out of range");
        return result;
    }

    private static UUID uuid(JsonNode node) {
        String value = node.asString();
        UUID parsed = UUID.fromString(value);
        if (!parsed.toString().equals(value)) throw new IllegalArgumentException("Invalid lifecycle ID");
        return parsed;
    }

    private static Instant timestamp(JsonNode node) {
        String value = node.asString();
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?Z")) {
            throw new IllegalArgumentException("Invalid lifecycle timestamp");
        }
        return Instant.parse(value);
    }
}
