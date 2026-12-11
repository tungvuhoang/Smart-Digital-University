package vn.sdu.accounting;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component("accountingStorage")
class AccountingStorageHealth implements HealthIndicator {
    private final JdbcTemplate jdbc;

    AccountingStorageHealth(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Health health() {
        try {
            jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM ledger_records)", Boolean.class);
            return Health.up().build();
        } catch (DataAccessException failure) {
            return Health.down().build();
        }
    }
}
