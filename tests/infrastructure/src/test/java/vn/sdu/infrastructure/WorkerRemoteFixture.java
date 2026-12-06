package vn.sdu.infrastructure;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class WorkerRemoteFixture {
    public static void main(String[] args) throws Exception {
        SpringApplication.run(new Class<?>[]{Class.forName("vn.sdu.integration.IntegrationApplication"),
                WorkerRemoteFixture.class}, args);
    }

    @Bean
    RouteBuilder controlledWorkerTarget() {
        var origin = URI.create(System.getenv("SDU_WORKER_FIXTURE_ORIGIN"));
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var json = new JsonMapper();
        return new RouteBuilder() {
            @Override
            public void configure() {
                errorHandler(noErrorHandler());
                for (String target : new String[]{"MOODLE", "ACCOUNTING"}) {
                    for (String operation : new String[]{"readback", "mutation"}) {
                        from("direct:integration-worker-" + target + "-" + operation)
                                .routeId("worker-fixture-" + target + "-" + operation)
                                .process(exchange -> {
                                    var message = exchange.getMessage();
                                    var request = HttpRequest.newBuilder(origin.resolve("/" + operation))
                                            .timeout(Duration.ofSeconds(10))
                                            .header("Resource-Key", message.getHeader("resourceKey", String.class))
                                            .POST(HttpRequest.BodyPublishers.noBody()).build();
                                    var result = client.send(request, HttpResponse.BodyHandlers.ofString());
                                    if (result.statusCode() != 200) throw new IllegalStateException("Fixture HTTP failure");
                                    message.setBody(json.readTree(result.body()));
                                });
                    }
                }
            }
        };
    }

    @Bean
    Clock workerFixtureClock() {
        var file = Path.of(System.getenv("SDU_WORKER_FIXTURE_CLOCK"));
        return new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
            @Override public Instant instant() {
                try {
                    var configured = Instant.parse(Files.readString(file).strip());
                    Files.writeString(file.resolveSibling("clock-observed"), configured.toString());
                    return configured;
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }
        };
    }
}
