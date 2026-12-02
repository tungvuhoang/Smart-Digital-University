package vn.sdu.enrollment.adapters.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import javax.sql.DataSource;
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
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "SDU_ENROLLMENT_OUTBOX_ENABLED", havingValue = "true")
class OutboxConfiguration {
    @Bean
    CachingConnectionFactory outboxConnectionFactory(@Value("${SDU_RABBIT_HOST}") String host,
            @Value("${SDU_RABBIT_PORT:5672}") int port,
            @Value("${SDU_ENROLLMENT_RABBIT_PASSWORD_FILE}") Path secret) throws Exception {
        var amqp = new com.rabbitmq.client.ConnectionFactory();
        amqp.setHost(host);
        amqp.setPort(port);
        amqp.setVirtualHost("sdu");
        amqp.setUsername("sdu_enrollment");
        amqp.setPassword(Files.readString(secret).strip());
        amqp.setConnectionTimeout(2000);
        amqp.setAutomaticRecoveryEnabled(false);
        var connection = new CachingConnectionFactory(amqp);
        connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connection.setPublisherReturns(true);
        return connection;
    }

    @Bean
    ThreadPoolTaskScheduler outboxScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("enrollment-outbox-");
        return scheduler;
    }

    @Bean
    OutboxPublisher outboxPublisher(DataSource dataSource,
            @Qualifier("outboxConnectionFactory") CachingConnectionFactory connection, MeterRegistry metrics,
            @Value("${SDU_RABBIT_MANAGEMENT_URI}") URI management,
            @Value("${SDU_RABBIT_OBSERVER_PASSWORD_FILE}") Path observerSecret) throws Exception {
        var rabbit = new RabbitTemplate(connection);
        rabbit.setMandatory(true);
        var topology = new OutboxTopology(management, "sdu_observer", Files.readString(observerSecret).strip(),
                new ClassPathResource("rabbitmq/definitions.json").getInputStream(), "university.enrollment.");
        var store = new OutboxStore(new JdbcTemplate(dataSource), new JdbcTransactionManager(dataSource));
        return new OutboxPublisher(store, new OutboxSender(rabbit, Duration.ofSeconds(5)), topology, metrics);
    }
}
