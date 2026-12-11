package vn.sdu.integration;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.sdu.integration.adapters.messaging.OutboxPublisher;
import vn.sdu.integration.application.IntegrationCircuits;

@Configuration(proxyBeanMethods = false)
class IntegrationObservability {
    IntegrationObservability(JdbcTemplate jdbc, MeterRegistry meters, IntegrationCircuits circuits) {
        for (String state : List.of("PENDING", "RETRYING", "PROCESSING", "SUCCESS", "FAILED",
                "FAILED_NONRETRYABLE", "SUPERSEDED")) {
            Gauge.builder("sdu.integration.tasks", jdbc, db -> value(db,
                            "SELECT count(*) FROM integration_tasks WHERE status=?", state))
                    .tag("state", state).register(meters);
        }
        count(jdbc, meters, "sdu.integration.retries", """
                SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_TASK_COMPLETED' AND outcome='RETRYING'
                """);
        count(jdbc, meters, "sdu.integration.expired.leases", """
                SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_LEASE_RECOVERED'
                """);
        count(jdbc, meters, "sdu.integration.reconciliation.drift", """
                SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_DRIFT_VERIFIED'
                """);
        count(jdbc, meters, "sdu.integration.accounting.conflicts", """
                SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_INTEGRITY_INCIDENT'
                """);
        count(jdbc, meters, "sdu.inbox.quarantine", "SELECT count(*) FROM dead_messages");
        for (String target : List.of("MOODLE", "ACCOUNTING")) {
            Gauge.builder("sdu.integration.breaker.state", circuits.forTarget(target), circuit -> circuit.state())
                    .tag("target", target).register(meters);
            meters.timer("sdu.integration.sync.latency", "target", target);
        }
    }

    private static void count(JdbcTemplate jdbc, MeterRegistry meters, String name, String sql) {
        Gauge.builder(name, jdbc, db -> value(db, sql)).register(meters);
    }

    private static double value(JdbcTemplate jdbc, String sql, Object... parameters) {
        try {
            return jdbc.queryForObject(sql, Long.class, parameters);
        } catch (DataAccessException failure) {
            return Double.NaN;
        }
    }

    @Bean
    HealthIndicator moodleRemote(IntegrationCircuits circuits) {
        return () -> Health.status(circuits.forTarget("MOODLE").healthStatus()).build();
    }

    @Bean
    HealthIndicator accountingRemote(IntegrationCircuits circuits) {
        return () -> Health.status(circuits.forTarget("ACCOUNTING").healthStatus()).build();
    }

    @Bean
    HealthIndicator integrationMessaging(ObjectProvider<OutboxPublisher> publishers) {
        return () -> {
            var publisher = publishers.getIfAvailable();
            return publisher == null ? Health.unknown().build() : publisher.health();
        };
    }
}
