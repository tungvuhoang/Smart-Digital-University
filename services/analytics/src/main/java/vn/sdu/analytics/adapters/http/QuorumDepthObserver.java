package vn.sdu.analytics.adapters.http;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class QuorumDepthObserver {
    private static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final JsonMapper JSON = new JsonMapper();
    private final WebClient client;
    private final URI endpoint;

    public QuorumDepthObserver(String broker, String secret) {
        if (secret.isBlank()) throw new IllegalArgumentException("Missing quorum observer credential");
        endpoint = AnalyticsServiceClient.address(broker, false).resolve("/api/sdu/analytics/quorum-depth");
        client = WebClient.builder().defaultHeaders(h -> h.setBasicAuth("sdu_quorum_observer", secret))
                .codecs(c -> c.defaultCodecs().maxInMemorySize(8192)).build();
    }

    public Optional<Sample> observe() {
        String id = UUID.randomUUID().toString().replace("-", "");
        Instant start = Instant.now();
        long ticks = System.nanoTime();
        try {
            byte[] bytes = client.get().uri(endpoint).header("X-SDU-Observation-Id", id)
                    .exchangeToMono(response -> response.statusCode().value() == 200
                            ? response.bodyToMono(byte[].class) : response.releaseBody().then(reactor.core.publisher.Mono.empty()))
                    .block(TIMEOUT);
            if (bytes == null) return Optional.empty();
            return decode(JSON.readTree(bytes), id, start, Instant.now(), Duration.ofNanos(System.nanoTime() - ticks));
        } catch (RuntimeException failure) {
            // An incomplete exchange, expired deadline or unreadable response has no measurement.
            return Optional.empty();
        }
    }

    static Optional<Sample> decode(JsonNode body, String id, Instant start, Instant finish, Duration elapsed) {
        if (body == null || !body.isObject() || finish.isBefore(start)
                || Duration.between(start, finish).compareTo(TIMEOUT) >= 0 || elapsed.compareTo(TIMEOUT) >= 0
                || !id.equals(body.path("observationId").asString(""))
                || !"sdu".equals(body.path("vhost").asString(""))
                || !"sdu.analytics.events.v1".equals(body.path("queue").asString(""))) return Optional.empty();
        var ready = body.path("ready");
        var unacked = body.path("unacked");
        if (!count(ready) || !count(unacked)) return Optional.empty();
        return Optional.of(new Sample(start, ready.longValue(), unacked.longValue()));
    }

    private static boolean count(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0;
    }

    public record Sample(Instant startedAt, long ready, long unacked) {
        public boolean empty() {
            return ready == 0 && unacked == 0;
        }
    }
}
