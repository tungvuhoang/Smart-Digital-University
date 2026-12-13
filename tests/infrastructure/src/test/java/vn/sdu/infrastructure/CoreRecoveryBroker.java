package vn.sdu.infrastructure;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.github.dockerjava.api.model.ExposedPort;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

final class CoreRecoveryBroker implements AutoCloseable {
    static final String EXCHANGE = "sdu.domain.events.v1";
    static final String ENROLLMENT = "sdu.enrollment.events.v1";
    static final String INTEGRATION = "sdu.integration.events.v1";
    static final String SECTION = "university.catalog.section-published.v1";
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final String ADMIN = "core_recovery_it";
    private static final JsonMapper JSON = new JsonMapper();
    private final Path secrets;
    private final String adminPassword = UUID.randomUUID().toString();
    private RabbitMQContainer rabbit;
    private ConnectionFactory client;
    private int amqpPort;
    private int managementPort;

    CoreRecoveryBroker(Path secrets) {
        this.secrets = secrets;
    }

    void start() throws Exception {
        Files.createDirectory(secrets);
        for (String service : List.of("student", "catalog", "enrollment", "billing", "analytics", "integration", "observer")) {
            Files.writeString(secrets.resolve(service), UUID.randomUUID().toString());
        }
        rabbit = new RabbitMQContainer(LockedImages.rabbitmq()).withAdminUser(ADMIN).withAdminPassword(adminPassword)
                .withEnv("SDU_RABBIT_PASSWORD_DIR", "/run/secrets/sdu-rabbit")
                .withCopyFileToContainer(MountableFile.forHostPath(secrets), "/run/secrets/sdu-rabbit")
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/rabbitmq/definitions.json")),
                        "/opt/sdu/rabbitmq/definitions.json")
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/rabbitmq/bootstrap.sh"), 0755),
                        "/opt/sdu/rabbitmq/bootstrap.sh");
        rabbit.start();
        var boot = rabbit.execInContainer("bash", "/opt/sdu/rabbitmq/bootstrap.sh");
        assertEquals(0, boot.getExitCode(), "RabbitMQ topology and runtime accounts must bootstrap");
        control("set_permissions", "-p", "sdu", ADMIN, ".*", ".*", ".*");
        amqpPort = rabbit.getAmqpPort();
        managementPort = rabbit.getHttpPort();
        client = new ConnectionFactory();
        client.setHost(rabbit.getHost());
        client.setPort(amqpPort);
        client.setVirtualHost("sdu");
        client.setUsername(ADMIN);
        client.setPassword(adminPassword);
        client.setConnectionTimeout(2_000);
        client.setAutomaticRecoveryEnabled(false);
    }

    Map<String, String> environment(String service) {
        String prefix = "SDU_" + service.toUpperCase(Locale.ROOT) + "_";
        return new HashMap<>(Map.of("SDU_RABBIT_HOST", rabbit.getHost(),
                "SDU_RABBIT_PORT", Integer.toString(amqpPort),
                "SDU_RABBIT_MANAGEMENT_URI", "http://" + rabbit.getHost() + ":" + managementPort,
                "SDU_RABBIT_OBSERVER_PASSWORD_FILE", secrets.resolve("observer").toString(),
                prefix + "RABBIT_PASSWORD_FILE", secrets.resolve(service).toString()));
    }

    Connection connect() throws Exception {
        return client.newConnection();
    }

    String installQuorumObserver() throws Exception {
        String password = UUID.randomUUID().toString();
        Files.writeString(secrets.resolve("quorum-observer"), password);
        rabbit.copyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/rabbitmq/observer")),
                "/opt/sdu/rabbitmq/observer");
        rabbit.copyFileToContainer(MountableFile.forHostPath(secrets.resolve("quorum-observer"), 0440),
                "/run/secrets/sdu-rabbit/quorum-observer");
        assertEquals(0, rabbit.execInContainer("chown", "rabbitmq:rabbitmq",
                "/run/secrets/sdu-rabbit/quorum-observer").getExitCode());
        var install = rabbit.execInContainer("bash", "/opt/sdu/rabbitmq/observer/install.sh");
        assertEquals(0, install.getExitCode(), install.getStdout() + install.getStderr());
        return password;
    }

    void freeze(boolean frozen) {
        var docker = DockerClientFactory.instance().client();
        if (frozen) docker.pauseContainerCmd(rabbit.getContainerId()).exec();
        else docker.unpauseContainerCmd(rabbit.getContainerId()).exec();
    }

    int ready(String queue) throws Exception {
        try (var connection = connect(); var channel = connection.createChannel()) {
            return channel.queueDeclarePassive(queue).getMessageCount();
        }
    }

    int depth(String queue) throws Exception {
        String result = control("list_queues", "-p", "sdu", "name", "messages", "--formatter", "json");
        return JSON.readTree(result).valueStream().filter(item -> queue.equals(item.required("name").asString()))
                .findFirst().orElseThrow().required("messages").asInt();
    }

    void pause() throws Exception {
        control("stop_app");
    }

    void resume() throws Exception {
        control("start_app");
    }

    boolean restart() throws Exception {
        var docker = DockerClientFactory.instance().client();
        docker.restartContainerCmd(rabbit.getContainerId()).withTimeout(20).exec();
        int previousAmqp = amqpPort;
        int previousManagement = managementPort;
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        do {
            var running = rabbit.execInContainer("rabbitmq-diagnostics", "-q", "check_running");
            if (running.getExitCode() == 0) {
                var bindings = docker.inspectContainerCmd(rabbit.getContainerId()).exec()
                        .getNetworkSettings().getPorts().getBindings();
                amqpPort = Integer.parseInt(bindings.get(ExposedPort.tcp(5672))[0].getHostPortSpec());
                managementPort = Integer.parseInt(bindings.get(ExposedPort.tcp(15672))[0].getHostPortSpec());
                client.setPort(amqpPort);
                try {
                    ready(INTEGRATION);
                    return previousAmqp != amqpPort || previousManagement != managementPort;
                } catch (IOException notReady) {
                    // Wait for the AMQP listener and the durable queue after the node starts.
                }
            }
            Thread.sleep(500);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("RabbitMQ did not restore its AMQP listener and durable queue after restart");
    }

    void sectionBinding(boolean enabled) throws Exception {
        try (var connection = connect(); var channel = connection.createChannel()) {
            if (enabled) channel.queueBind(ENROLLMENT, EXCHANGE, SECTION);
            else channel.queueUnbind(ENROLLMENT, EXCHANGE, SECTION);
        }
    }

    void replay(Channel channel, String route, AMQP.BasicProperties properties, byte[] payload) throws Exception {
        var returned = new AtomicBoolean();
        var listener = channel.addReturnListener(reply -> returned.set(true));
        try {
            channel.confirmSelect();
            channel.basicPublish(EXCHANGE, route, true, properties, payload);
            channel.waitForConfirmsOrDie(5_000);
            assertFalse(returned.get(), "Archive replay must route to the repaired topology");
        } finally {
            channel.removeReturnListener(listener);
        }
    }

    private String control(String... arguments) throws Exception {
        var command = new java.util.ArrayList<>(List.of("rabbitmqctl", "-q"));
        command.addAll(List.of(arguments));
        var result = rabbit.execInContainer(command.toArray(String[]::new));
        assertEquals(0, result.getExitCode(), () -> "RabbitMQ command failed: " + arguments[0]);
        return result.getStdout();
    }

    @Override
    public void close() {
        if (rabbit != null) rabbit.stop();
    }
}
