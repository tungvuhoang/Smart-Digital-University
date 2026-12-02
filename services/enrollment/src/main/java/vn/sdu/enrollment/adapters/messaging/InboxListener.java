package vn.sdu.enrollment.adapters.messaging;

import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;

public final class InboxListener implements ChannelAwareMessageListener {
    private final InboxProcessor processor;
    private final Counter failures;

    public InboxListener(InboxProcessor processor, MeterRegistry metrics) {
        this.processor = processor;
        failures = metrics.counter("sdu.inbox.processing.failures");
    }

    @Override
    public void onMessage(Message delivery, Channel channel) throws Exception {
        int delaySeconds = 1;
        while (channel.isOpen()) {
            try {
                processor.process(delivery);
            } catch (RuntimeException failure) {
                failures.increment();
                // Keep this delivery unacknowledged while PostgreSQL is unavailable. This preserves
                // the broker delivery budget and pauses this consumer until the next bounded attempt.
                try {
                    Thread.sleep(delaySeconds * 1000L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw interrupted;
                }
                delaySeconds = Math.min(60, delaySeconds * 2);
                continue;
            }
            channel.basicAck(delivery.getMessageProperties().getDeliveryTag(), false);
            return;
        }
    }
}
