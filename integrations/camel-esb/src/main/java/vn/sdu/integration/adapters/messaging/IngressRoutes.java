package vn.sdu.integration.adapters.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.camel.Exchange;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.sdu.integration.application.IntegrationEvent;
import vn.sdu.integration.application.IntegrationIngress;
import vn.sdu.integration.domain.EventJson;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "SDU_INTEGRATION_INBOX_ENABLED", havingValue = "true")
class IngressRoutes extends RouteBuilder {
    private static final System.Logger LOG = System.getLogger(IngressRoutes.class.getName());
    private static final String DOMAIN_INPUT = "direct:domain-delivery";
    private static final String DLQ_INPUT = "direct:dead-letter-delivery";
    private static final String DELIVERY = "integrationDelivery";
    private final IntegrationIngress ingress;
    private final InboxEventValidator validator;
    private final Counter failures;

    IngressRoutes(IntegrationIngress ingress, MeterRegistry meters) throws IOException {
        this.ingress = ingress;
        validator = new InboxEventValidator();
        failures = meters.counter("sdu.inbox.processing.failures");
    }

    @Override
    public void configure() {
        errorHandler(noErrorHandler());
        from(DOMAIN_INPUT).routeId("sdu-event-ingress")
                .process(this::decode)
                .choice()
                    .when(body().isInstanceOf(IntegrationEvent.class)).process(this::apply)
                    .otherwise().process(this::quarantine);
        from(DLQ_INPUT).routeId("sdu-dlq-ingress").process(this::recordDeadLetter);
    }

    private void decode(Exchange exchange) {
        var message = exchange.getMessage();
        var delivery = message.getBody(Message.class);
        exchange.setProperty(DELIVERY, delivery);
        try {
            message.setBody(validator.read(delivery));
        } catch (InboxEventValidator.Invalid invalid) {
            message.setBody(invalid);
        }
    }

    private void apply(Exchange exchange) {
        var delivery = exchange.getProperty(DELIVERY, Message.class);
        ingress.accept(exchange.getMessage().getBody(IntegrationEvent.class),
                delivery.getMessageProperties().getConsumerQueue(), EventJson.hash(delivery.getBody()));
    }

    private void quarantine(Exchange exchange) {
        var delivery = exchange.getProperty(DELIVERY, Message.class);
        var headers = delivery.getMessageProperties();
        var invalid = exchange.getMessage().getBody(InboxEventValidator.Invalid.class);
        ingress.quarantine(invalid.id, headers.getConsumerQueue(), headers.getReceivedRoutingKey(),
                EventJson.hash(delivery.getBody()), invalid.getMessage());
    }

    private void recordDeadLetter(Exchange exchange) {
        var delivery = exchange.getMessage().getBody(Message.class);
        var headers = delivery.getMessageProperties();
        String source = headers.getConsumerQueue();
        String route = headers.getReceivedRoutingKey();
        for (var death : headers.getXDeathHeader()) {
            if (!InboxEventValidator.QUEUE.equals(String.valueOf(death.get("queue")))) continue;
            source = InboxEventValidator.QUEUE;
            if (death.get("routing-keys") instanceof List<?> keys && !keys.isEmpty()) {
                route = String.valueOf(keys.getFirst());
            }
            break;
        }
        ingress.quarantine(InboxEventValidator.tryUuid(headers.getMessageId()), source, route,
                EventJson.hash(delivery.getBody()), "BROKER_DEAD_LETTER");
    }

    @Bean(destroyMethod = "destroy")
    CachingConnectionFactory integrationBroker(@Value("${SDU_RABBIT_HOST}") String host,
            @Value("${SDU_RABBIT_PORT:5672}") int port,
            @Value("${SDU_INTEGRATION_RABBIT_PASSWORD_FILE}") Path password) throws IOException {
        var factory = new com.rabbitmq.client.ConnectionFactory();
        factory.setHost(host);
        factory.setPort(port);
        factory.setVirtualHost("sdu");
        factory.setUsername("sdu_integration");
        factory.setPassword(Files.readString(password).strip());
        factory.setConnectionTimeout(2000);
        factory.setAutomaticRecoveryEnabled(false);
        return new CachingConnectionFactory(factory);
    }

    @Bean
    SimpleMessageListenerContainer domainDeliveries(
            @Qualifier("integrationBroker") CachingConnectionFactory integrationBroker, ProducerTemplate camel) {
        return listener(integrationBroker, camel, InboxEventValidator.QUEUE, DOMAIN_INPUT);
    }

    @Bean
    SimpleMessageListenerContainer deadLetterDeliveries(
            @Qualifier("integrationBroker") CachingConnectionFactory integrationBroker, ProducerTemplate camel) {
        return listener(integrationBroker, camel, InboxEventValidator.DLQ, DLQ_INPUT);
    }

    private SimpleMessageListenerContainer listener(CachingConnectionFactory broker, ProducerTemplate camel,
                                                            String queue, String endpoint) {
        var listener = new SimpleMessageListenerContainer(broker);
        listener.setQueueNames(queue);
        listener.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        listener.setAutoDeclare(false);
        listener.setMissingQueuesFatal(false);
        listener.setPrefetchCount(10);
        listener.setMessageListener((ChannelAwareMessageListener) (message, channel) -> {
            int delay = 1;
            while (channel.isOpen()) {
                try {
                    camel.requestBody(endpoint, message);
                } catch (RuntimeException failure) {
                    failures.increment();
                    if (delay == 1) {
                        LOG.log(System.Logger.Level.WARNING, "Integration delivery delayed ({0})",
                                failure.getClass().getSimpleName());
                    }
                    try {
                        Thread.sleep(delay * 1000L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw interrupted;
                    }
                    delay = Math.min(60, delay * 2);
                    continue;
                }
                channel.basicAck(message.getMessageProperties().getDeliveryTag(), false);
                return;
            }
        });
        return listener;
    }
}
