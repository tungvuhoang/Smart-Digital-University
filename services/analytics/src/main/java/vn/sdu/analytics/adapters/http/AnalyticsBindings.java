package vn.sdu.analytics.adapters.http;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class AnalyticsBindings {
    private static final String EXCHANGE = "sdu.domain.events.v1";
    private static final String QUEUE = "sdu.analytics.events.v1";
    private static final JsonMapper JSON = new JsonMapper();
    private final URI endpoint;
    private final WebClient client;
    private final Set<String> expected;

    public AnalyticsBindings(String broker, String secret) throws IOException {
        endpoint = AnalyticsServiceClient.address(broker, false)
                .resolve("/api/bindings/sdu/e/" + EXCHANGE + "/q/" + QUEUE);
        client = WebClient.builder().defaultHeaders(h -> h.setBasicAuth("sdu_observer", secret)).build();
        try (var definitions = new ClassPathResource("rabbitmq/definitions.json").getInputStream()) {
            expected = routes(JSON.readTree(definitions).required("bindings"));
        }
        if (secret.isBlank() || expected.size() != 9) {
            throw new IllegalArgumentException("Analytics binding observer configuration is incomplete");
        }
    }

    // Null means the topology could not be observed. An observed mismatch opens a durable gap.
    public Boolean verified() {
        try {
            byte[] body = client.get().uri(endpoint).retrieve().bodyToMono(byte[].class).block(Duration.ofSeconds(3));
            JsonNode data = body == null ? null : JSON.readTree(body);
            return data != null && data.isArray() ? routes(data).equals(expected) : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static Set<String> routes(JsonNode nodes) {
        var routes = new HashSet<String>();
        nodes.forEach(binding -> {
            if ("sdu".equals(binding.path("vhost").asString()) && EXCHANGE.equals(binding.path("source").asString())
                    && QUEUE.equals(binding.path("destination").asString())
                    && "queue".equals(binding.path("destination_type").asString())
                    && binding.path("arguments").isObject() && binding.path("arguments").isEmpty()) {
                routes.add(binding.required("routing_key").asString());
            }
        });
        return Set.copyOf(routes);
    }
}
