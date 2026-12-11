package vn.sdu.integration.adapters.messaging;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "SDU_INTEGRATION_OUTBOX_ENABLED", havingValue = "true")
class StatusOutboxRoute {
    @Bean(destroyMethod = "destroy")
    CachingConnectionFactory statusPublisherBroker(@Value("${SDU_RABBIT_HOST}") String host,
            @Value("${SDU_RABBIT_PORT:5672}") int port,
            @Value("${SDU_INTEGRATION_RABBIT_PASSWORD_FILE}") Path secret) throws Exception {
        var amqp = new com.rabbitmq.client.ConnectionFactory();
        amqp.setHost(host);
        amqp.setPort(port);
        amqp.setVirtualHost("sdu");
        amqp.setUsername("sdu_integration");
        amqp.setPassword(Files.readString(secret).strip());
        amqp.setConnectionTimeout(2000);
        amqp.setAutomaticRecoveryEnabled(false);
        var broker = new CachingConnectionFactory(amqp);
        broker.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        broker.setPublisherReturns(true);
        return broker;
    }

    @Bean
    OutboxPublisher statusOutboxPublisher(JdbcTemplate jdbc, JdbcTransactionManager manager,
            @Qualifier("statusPublisherBroker") CachingConnectionFactory broker, MeterRegistry metrics,
            @Value("${SDU_RABBIT_MANAGEMENT_URI}") URI management,
            @Value("${SDU_RABBIT_OBSERVER_PASSWORD_FILE}") Path observerSecret) throws Exception {
        var rabbit = new RabbitTemplate(broker);
        rabbit.setMandatory(true);
        var topology = new OutboxTopology(management, "sdu_observer", Files.readString(observerSecret).strip(),
                new ClassPathResource("rabbitmq/definitions.json").getInputStream(), "university.integration.");
        for (String queue : List.of(InboxEventValidator.QUEUE, InboxEventValidator.DLQ)) {
            Gauge.builder("sdu.rabbit.queue.depth", topology, value -> value.queueDepth(queue))
                    .tag("queue", queue).register(metrics);
        }
        return new OutboxPublisher(new OutboxStore(jdbc, manager), new OutboxSender(rabbit, Duration.ofSeconds(5)),
                topology, metrics);
    }

    @Bean
    RouteBuilder integrationStatusOutboxRoute(OutboxPublisher publisher) {
        return new RouteBuilder() {
            @Override
            public void configure() {
                errorHandler(noErrorHandler());
                from("timer:integration-status-outbox?period=500").routeId("sdu-integration-status-outbox")
                        .process(exchange -> publisher.runOnce());
            }
        };
    }
}
