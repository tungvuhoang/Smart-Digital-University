package vn.sdu.analytics.adapters.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import vn.sdu.analytics.adapters.persistence.AcademicProjection;
import vn.sdu.analytics.adapters.persistence.FinanceProjection;
import vn.sdu.analytics.adapters.persistence.IntegrationProjection;
import vn.sdu.analytics.adapters.persistence.InboxRepository;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "SDU_ANALYTICS_INBOX_ENABLED", havingValue = "true")
class InboxConfiguration {
    private static final Logger LOG = LoggerFactory.getLogger(InboxConfiguration.class);

    @Bean(destroyMethod = "destroy")
    CachingConnectionFactory analyticsRabbit(@Value("${SDU_RABBIT_HOST}") String host,
                                            @Value("${SDU_RABBIT_PORT:5672}") int port,
                                            @Value("${SDU_ANALYTICS_RABBIT_PASSWORD_FILE}") Path secret) throws Exception {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(host);
        client.setPort(port);
        client.setVirtualHost("sdu");
        client.setUsername("sdu_analytics");
        client.setPassword(Files.readString(secret).strip());
        client.setConnectionTimeout(2_000);
        client.setAutomaticRecoveryEnabled(false);
        return new CachingConnectionFactory(client);
    }

    @Bean
    AtomicBoolean analyticsInboxRetrying() {
        return new AtomicBoolean();
    }

    @Bean
    SimpleMessageListenerContainer analyticsInbox(CachingConnectionFactory connection, JdbcTemplate jdbc,
                                                  JdbcTransactionManager manager, MeterRegistry metrics,
                                                  AtomicBoolean analyticsInboxRetrying) throws Exception {
        var validator = new InboxEventValidator();
        var processor = new InboxProcessor(new InboxRepository(jdbc, InboxEventValidator.QUEUE),
                validator, new AcademicProjection(jdbc), new FinanceProjection(jdbc),
                new IntegrationProjection(jdbc), manager, metrics);
        var failures = metrics.counter("sdu.inbox.processing.failures");
        var container = new SimpleMessageListenerContainer(connection);
        container.setQueueNames(InboxEventValidator.QUEUE);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setPrefetchCount(1);
        container.setAutoDeclare(false);
        container.setMissingQueuesFatal(false);
        container.setMessageListener((ChannelAwareMessageListener) (delivery, channel) -> {
            int delaySeconds = 1;
            try {
                while (channel.isOpen()) {
                    try {
                        processor.process(delivery);
                    } catch (RuntimeException failure) {
                        analyticsInboxRetrying.set(true);
                        failures.increment();
                        LOG.warn("Analytics delivery remains unacknowledged after {}. Retrying in {} seconds.",
                                failure.getClass().getSimpleName(), delaySeconds);
                        Thread.sleep(delaySeconds * 1000L);
                        delaySeconds = Math.min(60, delaySeconds * 2);
                        continue;
                    }
                    channel.basicAck(delivery.getMessageProperties().getDeliveryTag(), false);
                    return;
                }
            } finally {
                analyticsInboxRetrying.set(false);
            }
        });
        return container;
    }
}
