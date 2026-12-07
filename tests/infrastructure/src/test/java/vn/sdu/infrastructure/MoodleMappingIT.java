package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.sdu.infrastructure.BillingInboxFixture.await;
import static vn.sdu.infrastructure.MoodleAdapterIT.awaitStatus;

class MoodleMappingIT {
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path directory;

    @Test
    void verifiesMappingsAndRejectsUnconditionalStaleAndDuplicateCorrections() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new MoodleAdapterIT.MoodleEndpoint((function, fields) -> user(fields))) {
            esb.start();
            var commands = launchCommands(esb, directory, remote.settings());
            var id = UUID.randomUUID();
            assertEquals("VERIFIED", put(commands, "STUDENT", id, 6, null));
            assertEquals("MAPPING_CONFLICT", put(commands, "STUDENT", UUID.randomUUID(), 6, null));
            assertEquals("PRECONDITION_REQUIRED", put(commands, "STUDENT", id, 7, null));
            assertEquals("VERSION_MISMATCH", put(commands, "STUDENT", id, 7, 2L));
            assertEquals("VERIFIED", put(commands, "STUDENT", id, 7, 1L));
            assertEquals(7L, esb.scalar("SELECT external_id FROM external_mappings WHERE internal_id=?", id));
            assertEquals(2L, esb.scalar("SELECT mapping_version FROM external_mappings WHERE internal_id=?", id));
            assertEquals(2L, esb.scalar("SELECT count(*) FROM integration_audit WHERE outcome='VERIFIED'"));
        }
    }

    @Test
    void validatesUnicodeReasonBeforeRemoteOrMutationAndAuditsTheFullValue() throws Exception {
        var remoteCalls = new AtomicInteger();
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new MoodleAdapterIT.MoodleEndpoint((function, fields) -> {
                 remoteCalls.incrementAndGet();
                 return user(fields);
             })) {
            esb.start();
            var commands = launchCommands(esb, directory, remote.settings());
            var id = UUID.randomUUID();
            String character = "\uD83D\uDE80";
            for (int length : new int[] {999, 1000}) {
                String reason = " " + character.repeat(length - 2) + " ";
                Long version = length == 999 ? null : 1L;
                assertEquals("VERIFIED", put(commands, "STUDENT", id, length, version, reason));
                assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_audit WHERE reason=?", reason));
            }
            assertEquals("Invalid Moodle mapping command",
                    put(commands, "STUDENT", id, 1001, 2L, character.repeat(1001)));
            assertEquals("Invalid Moodle mapping command",
                    put(commands, "STUDENT", id, 1001, 2L, character.repeat(1000) + " "));
            for (String invalid : java.util.List.of("", " \t", "\u2003\u3000\n", "A\0B")) {
                assertEquals("Invalid Moodle mapping command", put(commands, "STUDENT", id, 1001, 2L, invalid));
            }
            String noBreakSpace = "\u00a0";
            assertEquals("VERIFIED", put(commands, "STUDENT", id, 1001, 2L, noBreakSpace));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_audit WHERE reason=?", noBreakSpace));
            assertEquals(3, remoteCalls.get());
            assertEquals(1001L, esb.scalar("SELECT external_id FROM external_mappings WHERE internal_id=?", id));
            assertEquals(3L, esb.scalar("SELECT count(*) FROM integration_audit WHERE outcome='VERIFIED'"));
        }
    }

    @Test
    void correctionLosesAfterFreezeWhileARealHttpRequestIsInFlight() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var enrolled = new AtomicBoolean();
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new MoodleAdapterIT.MoodleEndpoint((function, fields) -> switch (function) {
                 case "core_user_get_users_by_field" -> user(fields);
                 case "core_course_get_courses_by_field" -> MoodleAdapterIT.course();
                 case "core_enrol_get_users_courses" -> fields.get("userid").equals("5") || enrolled.get()
                         ? "[{\"id\":2}]" : "[]";
                 case "enrol_manual_enrol_users" -> {
                     enrolled.set(true);
                     entered.countDown();
                     assertTrue(release.await(8, TimeUnit.SECONDS));
                     yield "null";
                 }
                 default -> throw new AssertionError(function);
             })) {
            esb.start();
            var commands = launchCommands(esb, directory, remote.settings());
            var event = IntegrationIngressFixture.event("enrollment-created");
            var data = event.required("data");
            var student = UUID.fromString(data.required("studentId").asString());
            var section = UUID.fromString(data.required("sectionId").asString());
            assertEquals("VERIFIED", put(commands, "STUDENT", student, 6, null));
            assertEquals("VERIFIED", put(commands, "SECTION", section, 2, null));
            esb.publish(IntegrationIngressFixture.CREATED, event);
            assertTrue(entered.await(15, TimeUnit.SECONDS));
            try {
                assertEquals("IMMUTABLE_RESOURCE", put(commands, "STUDENT", student, 7, 1L));
                assertEquals(6L, esb.scalar("SELECT external_id FROM external_mappings WHERE internal_id=?", student));
            } finally {
                release.countDown();
            }
            awaitStatus(esb, event, "SUCCESS");
        }
    }

    static Path launchCommands(IntegrationIngressFixture esb, Path directory, Map<String, String> settings)
            throws Exception {
        var path = Files.createDirectory(directory.resolve("mapping-commands"));
        var options = new HashMap<>(settings);
        options.put("SDU_MOODLE_TEST_COMMANDS", path.toString());
        esb.launch(options, MoodleMappingFixture.class);
        return path;
    }

    static String put(Path commands, String entity, UUID id, long externalId, Long version) throws Exception {
        return put(commands, entity, id, externalId, version, "Verified fixture");
    }

    private static String put(Path commands, String entity, UUID id, long externalId, Long version, String reason)
            throws Exception {
        var requestId = UUID.randomUUID();
        var input = JSON.createObjectNode().put("correlationId", requestId.toString())
                .put("entity", entity).put("id", id.toString()).put("externalId", externalId).put("reason", reason);
        if (version != null) input.put("version", version);
        var temporary = commands.resolve(requestId + ".tmp");
        Files.writeString(temporary, JSON.writeValueAsString(input));
        var request = commands.resolve(requestId + ".request");
        Files.move(temporary, request, StandardCopyOption.ATOMIC_MOVE);
        var result = request.resolveSibling(request.getFileName() + ".result");
        await("mapping command completed", () -> Files.isRegularFile(result));
        return Files.readString(result);
    }

    private static String user(Map<String, String> fields) {
        return "[{\"id\":" + Long.parseLong(fields.get("values[0]")) + ",\"suspended\":false,\"confirmed\":1}]";
    }
}
