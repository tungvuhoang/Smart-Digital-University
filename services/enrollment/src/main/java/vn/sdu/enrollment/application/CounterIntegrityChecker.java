package vn.sdu.enrollment.application;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.enrollment.adapters.persistence.EnrollmentIntegrityRepository;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class CounterIntegrityChecker {
    private static final Logger LOG = LoggerFactory.getLogger(CounterIntegrityChecker.class);
    private static final String INTERVAL = "${SDU_ENROLLMENT_INTEGRITY_INTERVAL_MS:30000}";
    private final EnrollmentIntegrityRepository repository;
    private final TermOpenRepository terms;
    private final TransactionTemplate transaction;
    private final Counter discrepancies;
    private final String issuer;
    private final String subject;

    public CounterIntegrityChecker(EnrollmentIntegrityRepository repository, TermOpenRepository terms,
                                   PlatformTransactionManager manager, MeterRegistry metrics,
                                   @Value("${SDU_ENROLLMENT_SCHEDULER_ISSUER:urn:sdu:enrollment}") String issuer,
                                   @Value("${SDU_ENROLLMENT_INTEGRITY_SCHEDULER_SUBJECT:counter-integrity-scheduler}") String subject) {
        if (issuer.isBlank() || issuer.length() > 500 || subject.isBlank() || subject.length() > 255) {
            throw new IllegalArgumentException("Invalid configured Enrollment integrity scheduler identity");
        }
        this.repository = repository;
        this.terms = terms;
        this.issuer = issuer;
        this.subject = subject;
        discrepancies = metrics.counter("sdu.enrollment.integrity.discrepancies");
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Bean
    ThreadPoolTaskScheduler counterIntegrityScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("enrollment-counter-integrity-");
        return scheduler;
    }

    @Scheduled(initialDelayString = INTERVAL, fixedDelayString = INTERVAL, scheduler = "counterIntegrityScheduler")
    void checkTerms() {
        List<UUID> candidates;
        try {
            candidates = repository.checkableTerms();
        } catch (DataAccessException unavailable) {
            LOG.warn("Enrollment integrity scan failed failureType={}", unavailable.getClass().getSimpleName());
            return;
        }
        for (UUID term : candidates) {
            try {
                check(term);
            } catch (DataAccessException | TransactionException unavailable) {
                LOG.warn("Enrollment integrity check failed termId={} failureType={}", term,
                        unavailable.getClass().getSimpleName());
            }
        }
    }

    public int check(UUID term) {
        UUID correlation = UUID.randomUUID();
        int committed = transaction.execute(status -> {
            terms.boundWaits();
            var locked = terms.lock(term).orElse(null);
            if (locked == null || !("READY".equals(locked.status()) || "OPEN".equals(locked.status()))) return 0;
            int created = 0;
            for (var discrepancy : repository.discrepancies(term)) {
                if (repository.block(term, discrepancy)) {
                    terms.audit(discrepancy.resourceId(), issuer, subject, correlation,
                            "INTEGRITY_BLOCK", "SUCCESS", discrepancy.reason());
                    created++;
                }
            }
            return created;
        });
        if (committed > 0) {
            discrepancies.increment(committed);
            LOG.warn("Enrollment counter discrepancy termId={} correlationId={} blocksCreated={}", term,
                    correlation, committed);
        }
        return committed;
    }
}
