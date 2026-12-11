package vn.sdu.integration;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component("integrationStorage")
class IntegrationStorageHealth implements HealthIndicator {
    private final JdbcTemplate jdbc;

    IntegrationStorageHealth(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Health health() {
        try {
            jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM integration_tasks)", Boolean.class);
            return Health.up().build();
        } catch (DataAccessException failure) {
            return Health.down().build();
        }
    }
}
