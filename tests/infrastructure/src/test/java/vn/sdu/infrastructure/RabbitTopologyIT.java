package vn.sdu.infrastructure;

import com.github.dockerjava.api.model.ExposedPort;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import com.rabbitmq.client.MessageProperties;
import com.rabbitmq.client.ShutdownSignalException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class RabbitTopologyIT {
    private static final String ADMIN = "sdu_test_admin";
    private static final String ADMIN_PASSWORD = UUID.randomUUID().toString();
    private static final String TOPIC = "sdu.domain.events.v1";
    private static final String DLX = "sdu.dead-letter.v1";
    private static final String ENROLLMENT = "sdu.enrollment.events.v1";
    private static final String DLQ = "sdu.enrollment.dlq.v1";
    private static final String ROUTING = "university.catalog.term-prepared.v1";
    private static final String DEAD_ROUTING = "dead.enrollment";
    private static final String PROVISION = "/opt/sdu/rabbitmq/bootstrap.sh";
    private static final List<String> IDENTITIES = List.of(
            "student", "catalog", "enrollment", "billing", "analytics", "integration", "observer");
    private static final Map<String, String> PASSWORDS = new HashMap<>();
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2)).build();
    private static RabbitMQContainer rabbit;
    private static JsonNode definitions;
    private static int managementPort;
    private static int amqpPort;

    @TempDir
    static Path secrets;

    @BeforeAll
    static void startBroker() throws Exception {
        Path root = Path.of(System.getProperty("sdu.repository.root"), "infra/rabbitmq");
        definitions = JSON.readTree(root.resolve("definitions.json").toFile());
        Path script = root.resolve("bootstrap.sh");
        for (String user : IDENTITIES) {
            String password = UUID.randomUUID().toString();
            PASSWORDS.put("sdu_" + user, password);
            Files.writeString(secrets.resolve(user), password);
        }
        rabbit = new RabbitMQContainer(LockedImages.rabbitmq())
                .withAdminUser(ADMIN)
                .withAdminPassword(ADMIN_PASSWORD)
                .withCopyFileToContainer(MountableFile.forHostPath(script, 0755), PROVISION)
                .withCopyFileToContainer(MountableFile.forHostPath(root.resolve("definitions.json")),
                        "/opt/sdu/rabbitmq/definitions.json")
                .withCopyFileToContainer(MountableFile.forHostPath(secrets), "/run/secrets/sdu-rabbit")
                .withEnv("SDU_RABBIT_PASSWORD_DIR", "/run/secrets/sdu-rabbit")
                .withEnv("RABBITMQ_SERVER_ADDITIONAL_ERL_ARGS",
                        "-rabbit dead_letter_worker_publisher_confirm_timeout 1500");
        rabbit.start();
        var result = rabbit.execInContainer("bash", PROVISION);
        assertEquals(0, result.getExitCode(), () -> "Broker provisioning failed: " + result.getStderr());
        assertEquals(0, rabbit.execInContainer("rabbitmqctl", "-q", "set_permissions", "-p",
                "sdu", ADMIN, ".*", ".*", ".*").getExitCode());
        awaitBroker();
    }

    @AfterAll
    static void stopBroker() {
        if (rabbit != null) {
            rabbit.stop();
        }
    }

    @Test
    void allBindingsAndPolicies() throws Exception {
        assertEquals(expectedBindings(), actualBindings());
        for (JsonNode model : definitions.path("queues")) {
            String name = model.path("name").asText();
            JsonNode actual = management("/api/queues/sdu/" + name, ADMIN);
            assertEquals("quorum", actual.path("type").asText());
            assertTrue(actual.path("durable").asBoolean());
            assertFalse(actual.path("auto_delete").asBoolean());
            assertEquals(model.path("arguments"), actual.path("arguments"));
        }
        assertEquals(10, management("/api/queues/sdu", ADMIN).size());
        for (JsonNode model : definitions.path("policies")) {
            JsonNode actual = management("/api/policies/sdu/" + model.path("name").asText(), ADMIN);
            assertEquals(model.path("pattern"), actual.path("pattern"));
            assertEquals(model.path("apply-to"), actual.path("apply-to"));
            assertEquals(model.path("definition"), actual.path("definition"));
        }
        assertEquals(5, management("/api/policies/sdu", ADMIN).size());
        assertEquals(10, management("/api/queues/sdu", "sdu_observer").size());
    }

    @Test
    void runtimeAccountsHaveScopedPermissions() throws Exception {
        try (var catalog = connection("sdu_catalog");
             var channel = catalog.createChannel()) {
            publish(channel, ROUTING, "allowed".getBytes(StandardCharsets.UTF_8));
        }
        try (var admin = connection(ADMIN);
             var channel = admin.createChannel()) {
            assertNotNull(awaitMessage(channel, ENROLLMENT));
        }
        try (var catalog = connection("sdu_catalog")) {
            var forbiddenPublish = catalog.createChannel();
            forbiddenPublish.confirmSelect();
            forbiddenPublish.basicPublish(TOPIC, "university.enrollment.created.v1",
                    MessageProperties.PERSISTENT_BASIC, new byte[0]);
            assertForbidden(assertThrows(ShutdownSignalException.class,
                    () -> forbiddenPublish.waitForConfirmsOrDie(5000)));
        }
        try (var catalog = connection("sdu_catalog")) {
            var forbiddenRead = catalog.createChannel();
            assertForbidden(assertThrows(IOException.class, () -> forbiddenRead.basicGet(ENROLLMENT, false))
                    .getCause());
        }
        try (var catalog = connection("sdu_catalog")) {
            var forbiddenDeclare = catalog.createChannel();
            assertForbidden(assertThrows(IOException.class,
                    () -> forbiddenDeclare.queueDeclare("catalog-forbidden", true, false, false, Map.of()))
                    .getCause());
        }
    }

    @Test
    void missingBindingDetected() throws Exception {
        try (var admin = connection(ADMIN);
             var channel = admin.createChannel()) {
            channel.queueUnbind(ENROLLMENT, TOPIC, ROUTING);
            try {
                Set<Binding> missing = expectedBindings();
                missing.removeAll(actualBindings());
                assertEquals(Set.of(new Binding(TOPIC, ENROLLMENT, ROUTING)), missing);
            } finally {
                channel.queueBind(ENROLLMENT, TOPIC, ROUTING);
            }
            assertEquals(expectedBindings(), actualBindings());
        }
    }

    @Test
    void quorumQueuesPersistOnRestart() throws Exception {
        byte[] payload = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
        try (var admin = connection(ADMIN);
             var channel = admin.createChannel()) {
            publish(channel, ROUTING, payload);
        }
        DockerClientFactory.instance().client().restartContainerCmd(rabbit.getContainerId()).exec();
        awaitBroker();
        try (var admin = connection(ADMIN);
             var channel = admin.createChannel()) {
            assertArrayEquals(payload, awaitMessage(channel, ENROLLMENT).getBody());
        }
    }

    @Test
    void dlqDestinationUnavailableRetainsMessage() throws Exception {
        byte[] payload = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
        try (var admin = connection(ADMIN);
             var channel = admin.createChannel()) {
            channel.queueUnbind(DLQ, DLX, DEAD_ROUTING);
            try {
                publish(channel, ROUTING, payload);
                GetResponse original = channel.basicGet(ENROLLMENT, false);
                assertNotNull(original);
                assertArrayEquals(payload, original.getBody());
                channel.basicReject(original.getEnvelope().getDeliveryTag(), false);
                Instant deadline = Instant.now().plusSeconds(10);
                while (!rabbit.getLogs().contains("Cannot forward any dead-letter messages")
                        && Instant.now().isBefore(deadline)) {
                    Thread.sleep(100);
                }
                assertTrue(rabbit.getLogs().contains("Cannot forward any dead-letter messages"));
                assertEquals(0, channel.messageCount(DLQ));
            } finally {
                channel.queueBind(DLQ, DLX, DEAD_ROUTING);
            }
            assertArrayEquals(payload, awaitMessage(channel, DLQ).getBody());
        }
    }

    private static void publish(Channel channel, String key, byte[] payload) throws Exception {
        channel.confirmSelect();
        channel.basicPublish(TOPIC, key, true, MessageProperties.PERSISTENT_BASIC, payload);
        channel.waitForConfirmsOrDie(5000);
    }

    private static GetResponse awaitMessage(Channel channel, String queue) throws Exception {
        Instant deadline = Instant.now().plusSeconds(45);
        while (Instant.now().isBefore(deadline)) {
            GetResponse message = channel.basicGet(queue, false);
            if (message != null) {
                channel.basicAck(message.getEnvelope().getDeliveryTag(), false);
                return message;
            }
            Thread.sleep(250);
        }
        return fail("Message was not recoverable from " + queue);
    }

    private static void assertForbidden(Throwable failure) {
        assertNotNull(failure);
        assertTrue(failure.toString().contains("ACCESS_REFUSED"), failure::toString);
    }

    private static Set<Binding> expectedBindings() {
        Set<Binding> expected = new HashSet<>();
        definitions.path("bindings").forEach(binding -> expected.add(fromJson(binding)));
        return expected;
    }

    private static Set<Binding> actualBindings() throws Exception {
        Set<Binding> actual = new HashSet<>();
        management("/api/bindings/sdu", ADMIN).forEach(binding -> {
            if (Set.of(TOPIC, DLX).contains(binding.path("source").asText())) {
                actual.add(fromJson(binding));
            }
        });
        return actual;
    }

    private static Binding fromJson(JsonNode binding) {
        return new Binding(binding.path("source").asText(), binding.path("destination").asText(),
                binding.path("routing_key").asText());
    }

    private static JsonNode management(String path, String user) throws Exception {
        String credentials = user + ":" + password(user);
        var request = HttpRequest.newBuilder(URI.create("http://" + rabbit.getHost() + ":" + managementPort + path))
                .timeout(Duration.ofSeconds(3))
                .header("Authorization", "Basic " + Base64.getEncoder()
                        .encodeToString(credentials.getBytes(StandardCharsets.UTF_8)))
                .build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Broker management HTTP " + response.statusCode() + " at " + path);
        }
        return JSON.readTree(response.body());
    }

    private static void awaitBroker() throws Exception {
        Instant deadline = Instant.now().plusSeconds(45);
        IOException lastFailure = null;
        while (Instant.now().isBefore(deadline)) {
            try {
                if (refreshPorts() && management("/api/queues/sdu", ADMIN).size() == 10) {
                    try (var ready = connection(ADMIN)) {
                        if (ready.isOpen()) {
                            return;
                        }
                    }
                }
            } catch (IOException failure) {
                lastFailure = failure;
            }
            Thread.sleep(250);
        }
        fail("RabbitMQ topology did not become available on port " + managementPort, lastFailure);
    }

    private static boolean refreshPorts() {
        var inspection = DockerClientFactory.instance().client().inspectContainerCmd(rabbit.getContainerId()).exec();
        var bindings = inspection.getNetworkSettings().getPorts().getBindings();
        var management = bindings.get(ExposedPort.tcp(15672));
        var amqp = bindings.get(ExposedPort.tcp(5672));
        if (management == null || management.length == 0 || amqp == null || amqp.length == 0) {
            return false;
        }
        managementPort = Integer.parseInt(management[0].getHostPortSpec());
        amqpPort = Integer.parseInt(amqp[0].getHostPortSpec());
        return true;
    }

    private static Connection connection(String user) throws Exception {
        var factory = new ConnectionFactory();
        factory.setHost(rabbit.getHost());
        factory.setPort(amqpPort);
        factory.setVirtualHost("sdu");
        factory.setUsername(user);
        factory.setPassword(password(user));
        factory.setConnectionTimeout(5000);
        factory.setChannelRpcTimeout(5000);
        factory.setAutomaticRecoveryEnabled(false);
        return factory.newConnection();
    }

    private static String password(String user) {
        return ADMIN.equals(user) ? ADMIN_PASSWORD : PASSWORDS.get(user);
    }

    @Nested
    class TopologyContractIT {
        @Test
        void everySubscriberBound() throws Exception {
            Set<EventContractTest.Binding> expected = EventContractTest.sddSubscriptions();
            assertEquals(21, expected.size());
            assertEquals(expected, EventContractTest.asyncSubscriptions());
            assertEquals(expected, domainBindings(expectedBindings()));
            assertEquals(expected, domainBindings(actualBindings()));
        }

        private static Set<EventContractTest.Binding> domainBindings(Set<Binding> bindings) {
            return bindings.stream().filter(binding -> TOPIC.equals(binding.exchange()))
                    .map(binding -> new EventContractTest.Binding(binding.exchange(), binding.queue(), binding.key()))
                    .collect(java.util.stream.Collectors.toSet());
        }
    }

    private record Binding(String exchange, String queue, String key) {
    }
}
