package vn.sdu.infrastructure;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import com.rabbitmq.client.MessageProperties;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FoundationSmokeIT {
    @Test
    void postgresAcceptsQuery() throws Exception {
        try (PostgreSQLContainer<?> postgres =
                new PostgreSQLContainer<>(DockerImageName.parse("postgres:16.11"))) {
            postgres.start();
            try (Connection connection = DriverManager.getConnection(
                         postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("SELECT 42")) {
                assertTrue(result.next());
                assertEquals(42, result.getInt(1));
                assertFalse(result.next());
            }
        }
    }

    @Test
    void rabbitmqRoundTrip() throws Exception {
        try (RabbitMQContainer rabbitmq =
                new RabbitMQContainer(DockerImageName.parse("rabbitmq:4.1.4-management"))) {
            rabbitmq.start();
            ConnectionFactory factory = new ConnectionFactory();
            factory.setUri(rabbitmq.getAmqpUrl());
            factory.setConnectionTimeout(5_000);
            factory.setChannelRpcTimeout(5_000);
            factory.setAutomaticRecoveryEnabled(false);

            try (com.rabbitmq.client.Connection connection = factory.newConnection();
                 Channel channel = connection.createChannel()) {
                String queue = "sdu.foundation.smoke";
                byte[] payload = "foundation-smoke".getBytes(StandardCharsets.UTF_8);
                channel.queueDeclare(queue, true, false, false, Map.of("x-queue-type", "quorum"));
                channel.confirmSelect();
                channel.basicPublish("", queue, MessageProperties.PERSISTENT_BASIC, payload);
                channel.waitForConfirmsOrDie(5_000);

                GetResponse received = channel.basicGet(queue, false);
                assertNotNull(received, "The confirmed message must be readable from the queue");
                assertArrayEquals(payload, received.getBody());
                channel.basicAck(received.getEnvelope().getDeliveryTag(), false);
                assertEquals(0, channel.messageCount(queue));
            }
        }
    }
}
