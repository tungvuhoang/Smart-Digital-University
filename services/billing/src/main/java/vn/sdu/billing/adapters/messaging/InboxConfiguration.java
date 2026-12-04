package vn.sdu.billing.adapters.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import vn.sdu.billing.adapters.http.BillingServiceClient;
import vn.sdu.billing.adapters.http.EnrollmentAuthority;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository;
import vn.sdu.billing.adapters.persistence.DraftRepository;
import vn.sdu.billing.application.DraftReconciliation;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "SDU_BILLING_INBOX_ENABLED", havingValue = "true")
class InboxConfiguration {
    @Bean(destroyMethod = "destroy")
    CachingConnectionFactory billingInboxConnectionFactory(@Value("${SDU_RABBIT_HOST}") String host,
            @Value("${SDU_RABBIT_PORT:5672}") int port,
            @Value("${SDU_BILLING_RABBIT_PASSWORD_FILE}") Path secret) throws Exception {
        var amqp = new com.rabbitmq.client.ConnectionFactory();
        amqp.setHost(host);
        amqp.setPort(port);
        amqp.setVirtualHost("sdu");
        amqp.setUsername("sdu_billing");
        amqp.setPassword(Files.readString(secret).strip());
        amqp.setConnectionTimeout(2000);
        amqp.setAutomaticRecoveryEnabled(false);
        return new CachingConnectionFactory(amqp);
    }

    @Bean
    SimpleMessageListenerContainer billingInboxContainer(CachingConnectionFactory billingInboxConnectionFactory,
            DataSource dataSource, MeterRegistry metrics, @Value("${SDU_BILLING_ENROLLMENT_BASE_URL}") String enrollment,
            @Value("${SDU_BILLING_ISSUER}") String issuer, @Value("${SDU_BILLING_ISSUER_CA}") Resource ca,
            @Value("${SDU_BILLING_CLIENT_SECRET_FILE}") Path secret) throws Exception {
        var jdbc = new JdbcTemplate(dataSource);
        var repository = new BillingInboxRepository(jdbc);
        var drafts = new DraftRepository(jdbc);
        metrics.gauge("sdu.billing.draft.reconciliation.pending", drafts, DraftRepository::pendingCount);
        metrics.gauge("sdu.billing.draft.reconciliation.oldest.seconds", drafts, DraftRepository::oldestPendingSeconds);
        var client = new BillingServiceClient(issuer, ca, Files.readString(secret).strip());
        var processor = new InboxProcessor(repository, new DraftReconciliation(drafts, repository), new EnrollmentAuthority(client, enrollment),
                new InboxEventValidator(), new JdbcTransactionManager(dataSource), metrics);
        var listener = new SimpleMessageListenerContainer(billingInboxConnectionFactory);
        listener.setQueueNames(InboxEventValidator.QUEUE);
        listener.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        listener.setConcurrentConsumers(2);
        listener.setPrefetchCount(1);
        listener.setAutoDeclare(false);
        listener.setMissingQueuesFatal(false);
        listener.setMessageListener(new InboxListener(processor, metrics));
        return listener;
    }
}
