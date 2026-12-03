package vn.sdu.catalog.adapters.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import vn.sdu.catalog.adapters.persistence.CatalogRepository;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "SDU_CATALOG_INBOX_ENABLED", havingValue = "true")
class InboxConfiguration {
    @Bean("TermRegistrationReady.v1")
    InboxHandler termReady(CatalogRepository repository) {
        return new TermLifecycleProjection(repository);
    }

    @Bean("TermRegistrationOpened.v1")
    InboxHandler termOpened(CatalogRepository repository) {
        return new TermLifecycleProjection(repository);
    }

    @Bean("TermRegistrationClosed.v1")
    InboxHandler termClosed(CatalogRepository repository) {
        return new TermLifecycleProjection(repository);
    }

    @Bean(destroyMethod = "destroy")
    CachingConnectionFactory inboxConnectionFactory(@Value("${SDU_RABBIT_HOST}") String host,
            @Value("${SDU_RABBIT_PORT:5672}") int port,
            @Value("${SDU_CATALOG_RABBIT_PASSWORD_FILE}") Path secret) throws Exception {
        var amqp = new com.rabbitmq.client.ConnectionFactory();
        amqp.setHost(host);
        amqp.setPort(port);
        amqp.setVirtualHost("sdu");
        amqp.setUsername("sdu_catalog");
        amqp.setPassword(Files.readString(secret).strip());
        amqp.setConnectionTimeout(2000);
        amqp.setAutomaticRecoveryEnabled(false);
        return new CachingConnectionFactory(amqp);
    }

    @Bean
    SimpleMessageListenerContainer inboxContainer(DataSource dataSource,
            @Qualifier("inboxConnectionFactory") CachingConnectionFactory inboxConnectionFactory,
            Map<String, InboxHandler> handlers, MeterRegistry metrics) throws Exception {
        var validator = new InboxEventValidator();
        // Spring maps handler bean names to the exact event type identifiers.
        if (!handlers.keySet().equals(validator.eventTypes())) {
            throw new IllegalStateException("Inbox needs a handler for every event assigned to its queue");
        }
        var processor = new InboxProcessor(new JdbcTemplate(dataSource), new JdbcTransactionManager(dataSource),
                validator, handlers, metrics);
        var listener = new SimpleMessageListenerContainer(inboxConnectionFactory);
        listener.setQueueNames(InboxEventValidator.QUEUE);
        listener.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        listener.setPrefetchCount(10);
        listener.setAutoDeclare(false);
        listener.setMissingQueuesFatal(false);
        listener.setMessageListener(new InboxListener(processor, metrics));
        return listener;
    }
}
