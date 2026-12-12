package vn.sdu.analytics.domain;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record ActiveCohort(UUID id, Instant asOf, List<UUID> members) {
    public static ActiveCohort parse(JsonNode body) {
        FinalSnapshotPage.requireFields(body, Set.of("cohortId","asOf","totalStudents","students"));
        UUID id = FinalSnapshotPage.uuid(body, "cohortId");
        var asOf = body.required("asOf");
        if (!asOf.isString() || !asOf.asString().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?Z"))
            throw new IllegalArgumentException("Invalid cohort timestamp");
        var students = body.required("students");
        if (!students.isArray() || students.size() != FinalSnapshotPage.count(body.required("totalStudents")))
            throw new IllegalArgumentException("Incomplete cohort");
        var members = new TreeSet<UUID>(java.util.Comparator.comparing(UUID::toString));
        for (var student : students) {
            FinalSnapshotPage.requireFields(student, Set.of("studentId"));
            if (!members.add(FinalSnapshotPage.uuid(student,"studentId")))
                throw new IllegalArgumentException("Duplicate cohort member");
        }
        return new ActiveCohort(id, java.time.OffsetDateTime.parse(asOf.asString()).toInstant(), List.copyOf(members));
    }
}
