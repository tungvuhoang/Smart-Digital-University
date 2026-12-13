package vn.sdu.analytics.application;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import vn.sdu.analytics.adapters.http.AnalyticsBindings;
import vn.sdu.analytics.adapters.http.QuorumDepthObserver;

@Component("analyticsOperations")
@ConditionalOnProperty(name = "SDU_ANALYTICS_OPERATIONS_ENABLED", havingValue = "true")
public class AnalyticsOperations implements HealthIndicator {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final QuorumDepthObserver depth;
    private final AnalyticsBindings bindings;
    private final SimpleMessageListenerContainer inbox;
    private final AtomicBoolean inboxRetrying;
    private final WebClient client = WebClient.create();
    private final URI enrollment;
    private final URI student;
    private final AtomicReference<Reading> current = new AtomicReference<>(new Reading(false, null, null));

    public AnalyticsOperations(JdbcTemplate jdbc, JdbcTransactionManager manager, SimpleMessageListenerContainer inbox,
            AtomicBoolean analyticsInboxRetrying,
            MeterRegistry meters, @Value("${SDU_RABBIT_MANAGEMENT_URI}") String broker,
            @Value("${SDU_RABBIT_OBSERVER_PASSWORD_FILE}") Path topologySecret,
            @Value("${SDU_RABBIT_QUORUM_OBSERVER_PASSWORD_FILE}") Path depthSecret,
            @Value("${SDU_ANALYTICS_ENROLLMENT_BASE_URL}") URI enrollment,
            @Value("${SDU_ANALYTICS_STUDENT_BASE_URL}") URI student) throws Exception {
        this.jdbc = jdbc;
        this.inbox = inbox;
        inboxRetrying = analyticsInboxRetrying;
        transactions = new TransactionTemplate(manager);
        this.enrollment = enrollment;
        this.student = student;
        depth = new QuorumDepthObserver(broker, Files.readString(depthSecret).strip());
        bindings = new AnalyticsBindings(broker, Files.readString(topologySecret).strip());
        jdbc.update("UPDATE analytics_operational_sample SET valid=false WHERE singleton");
        meters.gauge("sdu.analytics.observation.valid", current, ref -> ref.get().current() ? 1 : 0);
        meters.gauge("sdu.analytics.queue.ready", current, ref -> ref.get().sample() == null
                ? Double.NaN : ref.get().sample().ready());
        meters.gauge("sdu.analytics.queue.unacked", current, ref -> ref.get().sample() == null
                ? Double.NaN : ref.get().sample().unacked());
    }

    @Scheduled(fixedDelay = 5000)
    public void observe() {
        var started = OffsetDateTime.now(ZoneOffset.UTC);
        Boolean topology = bindings.verified();
        boolean dependencies = Boolean.TRUE.equals(Mono.zip(ready(enrollment), ready(student), (a, b) -> a && b).block());
        var sample = depth.observe().orElse(null);
        boolean valid = Boolean.TRUE.equals(topology) && dependencies && inbox.getActiveConsumerCount() > 0
                && !inboxRetrying.get()
                && sample != null && Duration.between(started.toInstant(), Instant.now()).compareTo(Duration.ofSeconds(60)) < 0;
        transactions.executeWithoutResult(tx -> {
            if (Boolean.FALSE.equals(topology)) {
                jdbc.update("""
                        INSERT INTO analytics_recovery_gap(reason_code)
                        VALUES (?) ON CONFLICT (reason_code) WHERE repaired_by IS NULL DO NOTHING
                        """, "BINDINGS_MISMATCH");
            }
            var boundary = valid && sample.empty() ? started : null;
            jdbc.update("""
                    INSERT INTO analytics_operational_sample(singleton,observed_at,valid,ready_depth,unacked_depth,last_verified_empty_at)
                    VALUES (true, ?, ?, ?, ?, ?)
                    ON CONFLICT (singleton) DO UPDATE SET observed_at=excluded.observed_at,valid=excluded.valid,
                        ready_depth=excluded.ready_depth,unacked_depth=excluded.unacked_depth,
                        last_verified_empty_at=coalesce(excluded.last_verified_empty_at,
                            analytics_operational_sample.last_verified_empty_at)
                    WHERE excluded.observed_at>=analytics_operational_sample.observed_at
                        """, started, valid, sample == null ? null : sample.ready(),
                    sample == null ? null : sample.unacked(), boundary);
        });
        current.set(new Reading(valid, sample, started.toInstant()));
    }

    @Override
    public Health health() {
        return current.get().current() ? Health.up().build() : Health.status("DEGRADED").build();
    }

    private Mono<Boolean> ready(URI target) {
        return client.get().uri(target.resolve("/actuator/health/readiness"))
                .exchangeToMono(response -> response.releaseBody().thenReturn(response.statusCode().is2xxSuccessful()))
                .timeout(Duration.ofSeconds(2)).onErrorReturn(false);
    }

    private record Reading(boolean valid, QuorumDepthObserver.Sample sample, Instant started) {
        boolean current() {
            Instant now = Instant.now();
            return valid && !started.isAfter(now) && !started.plusSeconds(60).isBefore(now);
        }
    }
}
