package vn.sdu.analytics.application;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.analytics.adapters.persistence.FinanceProjection;

@Component
@EnableScheduling
final class OverduePaymentScheduler {
    private final FinanceProjection finance;
    private final TransactionTemplate transaction;

    OverduePaymentScheduler(JdbcTemplate jdbc,JdbcTransactionManager manager) {
        finance = new FinanceProjection(jdbc);
        transaction = new TransactionTemplate(manager);
    }

    @Scheduled(fixedRate = 60_000)
    void evaluate() {
        while (Boolean.TRUE.equals(transaction.execute(status -> finance.evaluateDue() == 100))) {
            // Release invoice locks between batches so payments can progress.
        }
    }
}
