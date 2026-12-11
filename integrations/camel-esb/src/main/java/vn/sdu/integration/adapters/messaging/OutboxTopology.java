package vn.sdu.integration.adapters.messaging;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class OutboxTopology implements OutboxPublisher.Topology {
    private static final JsonMapper JSON = new JsonMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final URI management;
    private final String authorization;
    private final Map<String, Set<String>> expected;
    private volatile Set<String> allowed = Set.of();
    private volatile Map<String, Double> depths = Map.of();

    public OutboxTopology(URI management, String account, String password, InputStream definitions, String namespace)
            throws IOException {
        this.management = management;
        authorization = "Basic " + Base64.getEncoder().encodeToString(
                (account + ":" + password).getBytes(StandardCharsets.UTF_8));
        expected = new HashMap<>();
        try (definitions) {
            for (var binding : JSON.readTree(definitions).required("bindings")) {
                String route = binding.required("routing_key").asString();
                if (OutboxSender.EXCHANGE.equals(binding.path("source").asString()) && route.startsWith(namespace)) {
                    expected.computeIfAbsent(route, unused -> new HashSet<>())
                            .add(binding.required("destination").asString());
                }
            }
        }
        if (expected.isEmpty()) {
            throw new IllegalArgumentException("Missing outbox bindings in topology definitions");
        }
    }

    @Override
    public boolean refresh() {
        allowed = Set.of();
        try {
            var queues = new HashSet<String>();
            var observedDepths = new HashMap<String, Double>();
            for (var queue : query("/api/queues/sdu")) {
                if ("quorum".equals(queue.path("type").asString()) && queue.path("durable").asBoolean()
                        && !queue.path("auto_delete").asBoolean()) {
                    var name = queue.path("name").asString();
                    queues.add(name);
                    observedDepths.put(name, queue.path("messages").asDouble(Double.NaN));
                }
            }
            depths = Map.copyOf(observedDepths);
            var actual = new HashMap<String, Set<String>>();
            for (var binding : query("/api/bindings/sdu")) {
                String destination = binding.path("destination").asString();
                if (OutboxSender.EXCHANGE.equals(binding.path("source").asString())
                        && "queue".equals(binding.path("destination_type").asString()) && queues.contains(destination)) {
                    actual.computeIfAbsent(binding.path("routing_key").asString(), unused -> new HashSet<>())
                            .add(destination);
                }
            }
            var routes = new HashSet<String>();
            expected.forEach((route, destinations) -> {
                if (actual.getOrDefault(route, Set.of()).containsAll(destinations)) {
                    routes.add(route);
                }
            });
            allowed = Set.copyOf(routes);
            return routes.size() == expected.size();
        } catch (IOException | tools.jackson.core.JacksonException failure) {
            depths = Map.of();
            return false;
        } catch (InterruptedException interrupted) {
            depths = Map.of();
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public boolean permits(String routingKey) {
        return allowed.contains(routingKey);
    }

    double queueDepth(String queue) {
        return depths.getOrDefault(queue, Double.NaN);
    }

    private JsonNode query(String path) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(management.resolve(path)).timeout(Duration.ofSeconds(2))
                .header("Authorization", authorization).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IOException("RabbitMQ management request failed");
        }
        var data = JSON.readTree(response.body());
        if (data == null || !data.isArray()) {
            throw new IOException("Invalid RabbitMQ management result");
        }
        return data;
    }
}
