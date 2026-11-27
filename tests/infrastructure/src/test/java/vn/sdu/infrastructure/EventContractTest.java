package vn.sdu.infrastructure;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.erdtman.jcs.JsonCanonicalizer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventContractTest {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Path DIRECTORY = ROOT.resolve("contracts/json-schema");
    private static final JsonMapper JSON = new JsonMapper();
    private static final YAMLMapper YAML = new YAMLMapper();
    private static final SchemaRegistry SCHEMAS = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    private static final Schema META_SCHEMA = SCHEMAS.getSchema(
            SchemaLocation.of("https://json-schema.org/draft/2020-12/schema"));
    private static final String DATA_FORMAT = "application/schema+json;version=draft-2020-12";
    private static final Pattern EVENT_ROW = Pattern.compile(
            "^\\| (\\w+\\.v1) \\| (\\w+) \\| ([\\w, ]+) \\| (university\\.[\\w.-]+) \\|$", Pattern.MULTILINE);
    private static final Map<String, String> STATES = Map.of(
            "TermRegistrationReady", "status", "TermRegistrationOpened", "status", "TermRegistrationClosed", "status",
            "EnrollmentCreated", "status", "EnrollmentCancelled", "status", "InvoiceIssued", "status",
            "PaymentRecorded", "status", "IntegrationStatusChanged", "syncStatus", "StudentStatusChanged", "status");

    @Test
    void allSchemasValid() throws Exception {
        verifyInventory();
        JsonNode envelope = definition("event-envelope-v1.json");
        assertValid(META_SCHEMA, envelope);
        Schema envelopeSchema = compile(envelope);
        for (Event event : registry()) {
            JsonNode eventSchema = definition(event.filename());
            assertValid(META_SCHEMA, eventSchema);
            JsonNode fixture = fixture(event.filename());
            assertValid(envelopeSchema, fixture);
            assertValid(compile(eventSchema), fixture);
        }
    }

    static void verifyInventory() throws Exception {
        var inventory = Pattern.compile("contracts/json-schema/([a-z-]+-v1\\.json)")
                .matcher(sdd().split("# 32. Implementation Roadmap", 2)[1].split("## S1 ", 2)[0])
                .results().map(result -> result.group(1)).collect(Collectors.toSet());
        try (var files = Files.list(DIRECTORY)) {
            assertEquals(12, inventory.size());
            assertEquals(inventory, files.filter(Files::isRegularFile).map(path -> path.getFileName().toString())
                    .collect(Collectors.toSet()));
        }
        var async = asyncApi();
        assertEquals("3.0.0", async.required("asyncapi").asString());
        var components = async.required("components").required("messages");
        var events = registry();
        Set<String> names = events.stream().map(Event::key).collect(Collectors.toSet());
        assertEquals(11, events.size());
        assertEquals(names, Set.copyOf(components.propertyNames()));
        assertEquals(names, Set.copyOf(async.required("channels").propertyNames()));

        JsonNode envelope = definition("event-envelope-v1.json");
        assertEquals(events.stream().map(Event::identity).collect(Collectors.toSet()),
                envelope.required("properties").required("eventType").required("enum").valueStream()
                        .map(JsonNode::asString).collect(Collectors.toSet()));
        for (Event event : events) {
            JsonNode message = components.required(event.key());
            assertEquals(event.identity(), message.required("name").asString());
            JsonNode payload = message.required("payload");
            assertEquals(DATA_FORMAT, payload.required("schemaFormat").asString());
            assertEquals("../json-schema/" + event.filename(), payload.required("schema").required("$ref").asString());
            JsonNode channel = async.required("channels").required(event.key());
            assertEquals("#/components/messages/" + event.key(),
                    channel.required("messages").required(event.key()).required("$ref").asString());
            assertEquals(event.route(), channel.required("address").asString());

            JsonNode eventSchema = definition(event.filename());
            assertEquals(event.identity(), eventSchema.required("properties").required("eventType").required("const").asString());
            assertEquals(event.producer() + "-service",
                    eventSchema.required("properties").required("producer").required("const").asString());
        }
    }

    @Test
    void rejectUnknownField() throws Exception {
        for (Event event : registry()) {
            Schema schema = compile(definition(event.filename()));
            ObjectNode fixture = fixture(event.filename());
            assertInvalid(schema, fixture.deepCopy().put("unexpected", true));
            ObjectNode payload = fixture.deepCopy();
            ((ObjectNode) payload.required("data")).put("unexpected", true);
            assertInvalid(schema, payload);
            assertInvalid(schema, fixture.deepCopy().put("eventId", "not-a-uuid"));
            assertInvalid(schema, fixture.deepCopy().put("occurredAt", "2026-02-30T00:00:00Z"));
            checkRequired(schema, fixture, false);
            checkRequired(schema, fixture, true);
        }
    }

    @Test
    void wrongVersionRejected() throws Exception {
        var envelope = compile(definition("event-envelope-v1.json"));
        for (Event event : registry()) {
            Schema schema = compile(definition(event.filename()));
            ObjectNode fixture = fixture(event.filename());
            ObjectNode version = fixture.deepCopy().put("eventType", event.key() + ".v2");
            assertInvalid(schema, version);
            assertInvalid(envelope, version);
            assertInvalid(schema, fixture.deepCopy().put("aggregateVersion", 0));
            String field = STATES.get(event.key());
            if (field != null) {
                ObjectNode state = fixture.deepCopy();
                ((ObjectNode) state.required("data")).put(field, "UNSUPPORTED");
                assertInvalid(schema, state);
            }
        }
        assertInvalid(compile(definition("enrollment-created-v1.json")),
                fixture("enrollment-created-v1.json").put("aggregateVersion", 2));
        assertInvalid(compile(definition("enrollment-cancelled-v1.json")),
                fixture("enrollment-cancelled-v1.json").put("aggregateVersion", 1));
    }

    @Test
    void canonicalHashesMatch() throws Exception {
        ObjectNode section = (ObjectNode) fixture("section-published-v1.json").required("data");
        var sectionInput = select(section, "sectionId", "termId", "courseId", "sectionCode", "courseCode",
                "courseName", "credits", "capacity", "snapshotVersion", "scheduleSlots");
        Comparator<JsonNode> slotOrder = Comparator.comparingInt((JsonNode slot) -> slot.required("dayOfWeek").asInt())
                .thenComparing(slot -> slot.required("startTime").asString())
                .thenComparing(slot -> slot.required("endTime").asString());
        sectionInput.set("scheduleSlots", sorted(sectionInput.required("scheduleSlots"), slotOrder));
        assertEquals(section.required("snapshotHash").asString(), hash(sectionInput));

        JsonNode manifest = fixture("term-registration-prepared-v1.json").required("data");
        var manifestInput = select(manifest, "termId", "manifestVersion", "registrationOpenAt",
                "registrationCloseAt", "paymentDueAt", "expectedSections");
        JsonNode sections = sorted(manifestInput.required("expectedSections"), Comparator.comparing(
                value -> value.required("sectionId").asString()));
        manifestInput.set("expectedSections", sections);
        assertEquals(section.required("snapshotHash").asString(), sections.required(0).required("snapshotHash").asString());
        assertEquals(manifest.required("manifestHash").asString(), hash(manifestInput));

        JsonNode closed = fixture("term-registration-closed-v1.json").required("data");
        assertEquals(0, closed.required("registrationCount").asInt());
        assertEquals("4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945",
                closed.required("snapshotHash").asString());
        assertEquals(closed.required("snapshotHash").asString(), hash(JSON.createArrayNode()));

        ObjectNode original = fixture("enrollment-created-v1.json");
        ObjectNode reordered = JSON.createObjectNode();
        List<String> fieldOrder = original.propertyNames().stream().sorted(Comparator.reverseOrder()).toList();
        fieldOrder.forEach(field -> reordered.set(field, original.required(field)));
        assertEquals(hash(original), hash(reordered));
        reordered.put("eventId", "90000000-0000-4000-8000-000000000001");
        assertFalse(hash(original).equals(hash(reordered)));
        assertEquals(hash(original.required("data")), hash(reordered.required("data")));
    }

    static Set<Binding> asyncSubscriptions() throws Exception {
        JsonNode async = asyncApi();
        var channels = async.required("channels");
        Set<Binding> subscriptions = new HashSet<>();
        Set<String> publishers = new HashSet<>();
        for (JsonNode operation : async.required("operations")) {
            String channelRef = operation.required("channel").required("$ref").asString();
            assertTrue(channelRef.startsWith("#/channels/"));
            String key = channelRef.substring("#/channels/".length());
            JsonNode channel = channels.required(key);
            assertEquals(1, operation.required("messages").size());
            assertEquals(channelRef + "/messages/" + key,
                    operation.required("messages").required(0).required("$ref").asString());
            switch (operation.required("action").asString()) {
                case "send" -> assertTrue(publishers.add(key));
                case "receive" -> {
                    String description = operation.required("description").asString();
                    assertTrue(description.startsWith("Queue "));
                    String queue = description.substring("Queue ".length());
                    String exchange = channel.required("bindings").required("amqp").required("exchange")
                            .required("name").asString();
                    assertTrue(subscriptions.add(new Binding(exchange, queue, channel.required("address").asString())));
                }
                default -> throw new IllegalArgumentException("Unsupported AsyncAPI operation action");
            }
        }
        assertEquals(Set.copyOf(channels.propertyNames()), publishers);
        return subscriptions;
    }

    static Set<Binding> sddSubscriptions() throws Exception {
        return registry().stream().flatMap(event -> event.consumers().stream().map(consumer ->
                new Binding("sdu.domain.events.v1", "sdu." + consumer + ".events.v1", event.route())))
                .collect(Collectors.toSet());
    }

    private static List<Event> registry() throws Exception {
        String table = sdd().split("## 18.1. Event Registry", 2)[1].split("## 18.2.", 2)[0];
        return EVENT_ROW.matcher(table).results().map(row -> new Event(row.group(1),
                row.group(2).toLowerCase(Locale.ROOT),
                List.of(row.group(3).toLowerCase(Locale.ROOT).split(", ")), row.group(4))).toList();
    }

    private static String sdd() throws Exception {
        return Files.readString(ROOT.resolve("docs/sdd/SDD-v2.0.md"));
    }

    private static JsonNode asyncApi() {
        return YAML.readTree(ROOT.resolve("contracts/asyncapi/university-events-v1.yaml").toFile());
    }

    private static JsonNode definition(String name) {
        return JSON.readTree(DIRECTORY.resolve(name).toFile());
    }

    private static ObjectNode fixture(String name) {
        return (ObjectNode) JSON.readTree(ROOT.resolve("contracts/examples").resolve(name).toFile());
    }

    private static Schema compile(JsonNode schema) {
        return SCHEMAS.getSchema(schema.toString(), InputFormat.JSON);
    }

    private static void checkRequired(Schema schema, ObjectNode fixture, boolean nested) {
        ObjectNode object = nested ? (ObjectNode) fixture.required("data") : fixture;
        for (String field : object.propertyNames()) {
            ObjectNode missing = fixture.deepCopy();
            (nested ? (ObjectNode) missing.required("data") : missing).remove(field);
            assertInvalid(schema, missing);
        }
    }

    private static void assertValid(Schema schema, JsonNode data) {
        var errors = schema.validate(data.toString(), InputFormat.JSON,
                context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
        assertTrue(errors.isEmpty(), errors::toString);
    }

    private static void assertInvalid(Schema schema, JsonNode data) {
        var errors = schema.validate(data.toString(), InputFormat.JSON,
                context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
        assertFalse(errors.isEmpty(), data::toString);
    }

    private static ObjectNode select(JsonNode source, String... fields) {
        var result = JSON.createObjectNode();
        for (String field : fields) {
            result.set(field, source.required(field));
        }
        return result;
    }

    private static JsonNode sorted(JsonNode source, Comparator<JsonNode> order) {
        var result = JSON.createArrayNode();
        source.valueStream().sorted(order).forEach(result::add);
        return result;
    }

    private static String hash(JsonNode value) throws Exception {
        byte[] canonical = new JsonCanonicalizer(value.toString()).getEncodedUTF8();
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
    }

    record Binding(String exchange, String queue, String routingKey) {}

    private record Event(String identity, String producer, List<String> consumers, String route) {
        String key() {
            return identity.substring(0, identity.length() - ".v1".length());
        }

        String filename() {
            return key().replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT) + "-v1.json";
        }
    }
}
