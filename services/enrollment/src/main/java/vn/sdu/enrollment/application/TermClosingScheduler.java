package vn.sdu.enrollment.application;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository;
import vn.sdu.enrollment.application.TermOpenService.Actor;
import vn.sdu.enrollment.application.TermOpenService.Rejected;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "SDU_ENROLLMENT_CLOSE_SCHEDULER_ENABLED", havingValue = "true", matchIfMissing = true)
class TermClosingScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(TermClosingScheduler.class);
    private final TermOpenRepository repository;
    private final TermCloseService closing;
    private final String issuer;
    private final String subject;

    TermClosingScheduler(TermOpenRepository repository, TermCloseService closing,
                         @Value("${SDU_ENROLLMENT_SCHEDULER_ISSUER:urn:sdu:enrollment}") String issuer,
                         @Value("${SDU_ENROLLMENT_SCHEDULER_SUBJECT:term-close-scheduler}") String subject) {
        if (issuer.isBlank() || subject.isBlank() || issuer.length() > 500 || subject.length() > 255) {
            throw new IllegalArgumentException("Invalid configured Enrollment scheduler identity");
        }
        this.repository = repository;
        this.closing = closing;
        this.issuer = issuer;
        this.subject = subject;
    }

    @Bean
    ThreadPoolTaskScheduler termCloseScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("enrollment-term-close-");
        return scheduler;
    }

    @Scheduled(fixedRate = 1000, scheduler = "termCloseScheduler")
    void closeDueTerms() {
        List<UUID> due;
        try {
            due = repository.dueForClosing();
        } catch (DataAccessException unavailable) {
            LOG.warn("Enrollment scheduler could not scan for due terms failureType={}", unavailable.getClass().getSimpleName());
            return;
        }
        for (UUID term : due) {
            var actor = new Actor(issuer, subject, UUID.randomUUID());
            try {
                closing.close(term, actor);
            } catch (Rejected failure) {
                LOG.warn("Enrollment scheduler close failed termId={} correlationId={} code={}",
                        term, actor.correlation(), failure.code());
            }
        }
    }
}
