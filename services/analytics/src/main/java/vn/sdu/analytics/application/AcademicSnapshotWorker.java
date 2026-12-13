package vn.sdu.analytics.application;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.analytics.adapters.http.AcademicAuthorities;
import vn.sdu.analytics.adapters.persistence.CohortRepository;
import vn.sdu.analytics.adapters.persistence.SnapshotRepository;
import vn.sdu.analytics.domain.FinalSnapshotPage;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "SDU_ANALYTICS_ENROLLMENT_BASE_URL")
public class AcademicSnapshotWorker {
    private static final System.Logger LOG = System.getLogger(AcademicSnapshotWorker.class.getName());
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final AcademicAuthorities authorities;
    private final SnapshotRepository staging;
    private final CohortRepository cohorts;

    public AcademicSnapshotWorker(JdbcTemplate jdbc, JdbcTransactionManager manager, AcademicAuthorities authorities) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.authorities = authorities;
        staging = new SnapshotRepository(jdbc);
        cohorts = new CohortRepository(jdbc);
    }

    @Scheduled(fixedDelay = 1000)
    public void work() {
        Claim claim = tx.execute(status -> claim());
        if (claim == null) return;
        try {
            if (claim.verified()) {
                var cohort = authorities.cohort(claim.token());
                tx.executeWithoutResult(status -> {
                    if (current(claim)) {
                        if (cohort.asOf().isBefore(claim.closedAt().toInstant()))
                            throw new IllegalArgumentException("Cohort predates closure");
                        cohorts.capture(claim.term(),claim.closure(),cohort);
                        release(claim,false);
                    }
                });
            } else {
                var page = authorities.snapshot(claim.term(),claim.closure(),claim.cursor(),claim.token());
                tx.executeWithoutResult(status -> {
                    if (current(claim)) apply(claim,page);
                });
            }
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING,"Academic snapshot retry closure={0} type={1}",
                    claim.closure(),failure.getClass().getSimpleName());
            tx.executeWithoutResult(status -> { if (current(claim)) release(claim,true); });
        }
    }

    private Claim claim() {
        var token = UUID.randomUUID();
        return jdbc.query("""
                WITH due AS (
                    SELECT w.closure_id FROM snapshot_work w
                    JOIN term_projection t USING(closure_id)
                    JOIN term_closures c USING(closure_id)
                    WHERE t.lifecycle_status='CLOSED' AND t.cohort_as_of IS NULL
                    AND (t.snapshot_status<>'VERIFIED' OR analytics_capture_allowed(c.closed_at))
                    AND w.next_attempt_at <= clock_timestamp()
                    AND (w.lease_until IS NULL OR w.lease_until <= clock_timestamp())
                    ORDER BY w.next_attempt_at,w.closure_id LIMIT 1 FOR UPDATE OF w SKIP LOCKED
                ), claimed AS (
                    UPDATE snapshot_work w SET claim_token=?,lease_until=clock_timestamp()+interval '15 seconds'
                    FROM due WHERE w.closure_id=due.closure_id RETURNING w.*
                )
                SELECT c.term_id,c.closure_id,c.closed_at,c.expected_registration_count,c.expected_snapshot_hash,
                       w.cursor,t.snapshot_status='VERIFIED' AS verified
                FROM claimed w JOIN term_closures c USING(closure_id) JOIN term_projection t USING(term_id,closure_id)
                """, (row,i) -> new Claim(row.getObject(1,UUID.class),row.getObject(2,UUID.class),
                row.getObject(3,OffsetDateTime.class),row.getLong(4),row.getString(5),row.getString(6),
                row.getBoolean(7),token),token).stream().findFirst().orElse(null);
    }

    private boolean current(Claim c) {
        return !jdbc.queryForList("""
                SELECT w.closure_id FROM snapshot_work w JOIN term_projection t USING(closure_id)
                JOIN term_closures closure USING(closure_id)
                WHERE w.closure_id=? AND t.term_id=? AND t.lifecycle_status='CLOSED' AND t.cohort_as_of IS NULL
                  AND (t.snapshot_status<>'VERIFIED' OR analytics_capture_allowed(closure.closed_at))
                  AND (t.snapshot_status='VERIFIED')=? AND w.claim_token=? AND w.lease_until>clock_timestamp()
                FOR UPDATE OF w,t
                """,UUID.class,c.closure(),c.term(),c.verified(),c.token()).isEmpty();
    }

    private void apply(Claim c, FinalSnapshotPage page) {
        if (!c.term().equals(page.termId()) || !c.closure().equals(page.closureId()) || c.count()!=page.totalRegistrations())
            throw conflict();
        UUID last = staging.lastRegistration(c.closure());
        String previous = null;
        int inserted = 0;
        for (var row : page.rows()) {
            String id = row.registrationId().toString();
            if (!row.termId().equals(c.term()) || previous != null && previous.compareTo(id)>0) throw conflict();
            previous = id;
            if (last != null && last.toString().compareTo(id)>=0) {
                if (!row.equals(staging.row(c.closure(),row.registrationId()))) throw conflict();
            } else {
                staging.insert(c.closure(),row);
                last = row.registrationId();
                inserted++;
            }
        }
        if (page.nextCursor()!=null) {
            long loaded = jdbc.queryForObject("SELECT count(*) FROM snapshot_staging WHERE closure_id=?",Long.class,c.closure());
            if (inserted==0 || loaded>=c.count() || Objects.equals(c.cursor(),page.nextCursor())) throw conflict();
            jdbc.update("UPDATE snapshot_work SET cursor=? WHERE closure_id=?",page.nextCursor(),c.closure());
            jdbc.update("UPDATE term_projection SET snapshot_status='LOADING' WHERE closure_id=?",c.closure());
        } else {
            var digest = staging.digest(c.closure());
            if (digest.count()!=c.count() || !digest.hash().equals(c.hash()) || staging.violatesInvariants(c.closure()))
                throw conflict();
            jdbc.update("""
                    INSERT INTO final_term_registrations(closure_id,registration_id,student_id,term_id,section_id,course_id,credits)
                    SELECT closure_id,registration_id,student_id,term_id,section_id,course_id,credits
                    FROM snapshot_staging WHERE closure_id=?
                    """,c.closure());
            jdbc.update("UPDATE term_projection SET snapshot_status='VERIFIED' WHERE closure_id=?",c.closure());
            jdbc.update("UPDATE snapshot_work SET cursor=NULL WHERE closure_id=?",c.closure());
        }
        release(c,false);
    }

    private void release(Claim c, boolean retry) {
        jdbc.update("""
                UPDATE snapshot_work SET claim_token=NULL,lease_until=NULL,
                    next_attempt_at=clock_timestamp() + CASE WHEN ? THEN interval '2 seconds' ELSE interval '0' END
                WHERE closure_id=? AND claim_token=?
                """,retry,c.closure(),c.token());
    }

    private static IllegalArgumentException conflict() {
        return new IllegalArgumentException("Final snapshot conflict");
    }

    private record Claim(UUID term, UUID closure, OffsetDateTime closedAt, long count, String hash, String cursor,
                         boolean verified, UUID token) {}
}
