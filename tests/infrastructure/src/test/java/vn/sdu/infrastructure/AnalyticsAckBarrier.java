package vn.sdu.infrastructure;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Forwards the AMQP stream, holding the first Basic.Ack before it can reach RabbitMQ. */
final class AnalyticsAckBarrier implements AutoCloseable {
    private final ServerSocket listener;
    private final CountDownLatch closed = new CountDownLatch(1);
    private final CompletableFuture<Void> ack = new CompletableFuture<>();
    private volatile Socket downstream;
    private volatile Socket upstream;

    AnalyticsAckBarrier(String brokerHost, int brokerPort) throws IOException {
        listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(() -> forward(brokerHost, brokerPort));
    }

    int port() {
        return listener.getLocalPort();
    }

    void awaitAck() throws Exception {
        ack.get(25, TimeUnit.SECONDS);
    }

    private void forward(String brokerHost, int brokerPort) {
        try (var client = listener.accept(); var broker = new Socket(brokerHost, brokerPort)) {
            downstream = client;
            upstream = broker;
            Thread.ofVirtual().start(() -> {
                try {
                    broker.getInputStream().transferTo(client.getOutputStream());
                } catch (IOException disconnected) {
                    ack.completeExceptionally(disconnected);
                }
            });
            var input = new DataInputStream(client.getInputStream());
            var output = new DataOutputStream(broker.getOutputStream());
            output.write(input.readNBytes(8)); // AMQP protocol header
            output.flush();
            while (closed.getCount() > 0) {
                int frameType = input.readUnsignedByte();
                int channel = input.readUnsignedShort();
                int length = input.readInt();
                byte[] payload = input.readNBytes(length);
                int end = input.readUnsignedByte();
                if (frameType == 1 && payload.length >= 4 && payload[0] == 0 && payload[1] == 60
                        && payload[2] == 0 && payload[3] == 80) {
                    ack.complete(null);
                    closed.await();
                    return;
                }
                output.writeByte(frameType);
                output.writeShort(channel);
                output.writeInt(length);
                output.write(payload);
                output.writeByte(end);
                output.flush();
            }
        } catch (IOException | InterruptedException failure) {
            ack.completeExceptionally(failure);
        }
    }

    @Override
    public void close() throws IOException {
        closed.countDown();
        listener.close();
        if (upstream != null) {
            upstream.close();
        }
        if (downstream != null) {
            downstream.close();
        }
    }
}
