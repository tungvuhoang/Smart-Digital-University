package vn.sdu.infrastructure;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.sdu.infrastructure.S5PerformanceFixture.JSON;
import static vn.sdu.infrastructure.S5PerformanceFixture.PAYMENTS;
import static vn.sdu.infrastructure.S5PerformanceFixture.REGISTRATIONS;
import static vn.sdu.infrastructure.S5PerformanceFixture.TERMS;

final class S5PerformanceWindow {
    private static final long BACKGROUND_LEAD_MILLIS = 500;
    private static final long DEBIT_TIMEOUT_NANOS = Duration.ofSeconds(20).toNanos();
    private static final DateTimeFormatter APACHE_TIME =
            DateTimeFormatter.ofPattern("dd/MMM/uuuu:HH:mm:ss xx", Locale.ENGLISH);
    private static final Pattern MOODLE_POST = Pattern.compile(
            "^(\\S+) .*?\\[([^]]+)\\] \"POST /webservice/rest/server\\.php HTTP/[\\d.]+\" ([\\d]{3}) ");
    private final S5PerformanceFixture fixture;
    private final FoundationCompose stack;
    private final Path evidence;
    private final S5PerformanceFixture.Term main;
    private final S5PerformanceFixture.Term create;
    private final S5PerformanceFixture.Term cancel;
    private final S5PerformanceFixture.Term preparation;
    private final S5PerformanceFixture.Term finalization;
    private final List<UUID> cancelIds;
    private final List<UUID> invoices;
    private final List<String> studentTokens;
    private final List<UUID> studentIds;
    private final String academic;
    private final String finance;
    private final String runKey;

    S5PerformanceWindow(S5PerformanceFixture fixture, Path evidence, S5PerformanceFixture.Term main,
                        S5PerformanceFixture.Term create, S5PerformanceFixture.Term cancel,
                        S5PerformanceFixture.Term preparation, S5PerformanceFixture.Term finalization,
                        List<UUID> cancelIds, List<UUID> invoices, List<String> studentTokens, List<UUID> studentIds,
                        String academic, String finance) throws Exception {
        this.fixture = fixture;
        this.stack = fixture.stack;
        this.evidence = Files.createDirectory(evidence);
        this.main = main;
        this.create = create;
        this.cancel = cancel;
        this.preparation = preparation;
        this.finalization = finalization;
        this.cancelIds = cancelIds;
        this.invoices = invoices;
        this.studentTokens = studentTokens;
        this.studentIds = studentIds;
        this.academic = academic;
        this.finance = finance;
        runKey = fixture.tag + "-" + main.label();
    }

    Measurement measure(int size, int seats) throws Exception {
        assertEquals("0", stack.enrollmentSql("SELECT used_seats FROM seat_ledger WHERE section_id='" + main.section() + "'"));
        assertEquals(Integer.toString(seats),
                stack.enrollmentSql("SELECT capacity FROM seat_ledger WHERE section_id='" + main.section() + "'"));
        var work = workload(size);
        record("queues-before.txt", queues());
        Instant logBoundary = Instant.now();
        var requests = dispatch(work, seats == 1);
        record("requests.json", requests);
        var cohort = requests.stream().filter(request -> request.group.equals("registration")).toList();
        var latencies = cohort.stream().map(Request::elapsedNanos).sorted().toList();
        var start = cohort.stream().map(Request::started).map(Instant::parse).min(Instant::compareTo).orElseThrow();
        var finish = cohort.stream().map(Request::finished).map(Instant::parse).max(Instant::compareTo).orElseThrow();
        record("registration-latencies.json", Map.of("startedUtc", start.toString(), "finishedUtc", finish.toString(),
                "accepted", cohort.stream().filter(row -> row.status == 201).count(),
                "sectionFull", cohort.stream().filter(row -> row.status == 409 && "SECTION_FULL".equals(row.code)).count(),
                "unexpected", cohort.stream().filter(row -> row.status != 201
                        && !(row.status == 409 && "SECTION_FULL".equals(row.code))).count(),
                "p50Nanos", percentile(latencies, 50), "p95Nanos", percentile(latencies, 95), "p99Nanos", percentile(latencies, 99)));
        record("queues-after-cohort.txt", queues());
        var expected = expected(requests);
        record("expected-integration.json", expected);
        var enrollment = enrollmentCommits(expected);
        var billing = paymentCommits(expected);
        record("enrollment-commits.json", enrollment);
        record("payment-commits.json", billing);
        var tasks = observeTasks(expected);
        var reconciliation = reconcile(expected, tasks, enrollment, billing);
        record("integration-results.json", reconciliation);
        int underBudget = (int) reconciliation.stream().filter(TaskResult::underBudget).count();
        var reference = reconciliation.stream().filter(result -> !result.expected.group.equals("registration")).toList();
        int referenceUnderBudget = (int) reference.stream().filter(TaskResult::underBudget).count();
        var grouped = reconciliation.stream().collect(Collectors.groupingBy(result -> result.expected.operation,
                Collectors.groupingBy(TaskResult::status, Collectors.counting())));
        record("integration-summary.json", Map.of("expected", expected.size(), "under60s", underBudget,
                "within60s", reconciliation.stream().filter(result -> result.readBackVerified
                        && result.elapsedNanos <= Duration.ofSeconds(60).toNanos()).count(),
                "referenceExpected", reference.size(), "referenceUnder60s", referenceUnderBudget, "outcomes", grouped));
        record("queues-after-observation.txt", queues());
        var effects = coreEffects();
        record("core-effects.json", effects);
        assertRejectedEffects(cohort);
        var overlap = overlap(requests, tasks, start, finish, logBoundary, expected, billing);
        var postgresLogs = stack.command("logs", "--no-color", "--since", logBoundary.toString(), "postgres");
        long rejections = postgresLogs.lines().filter(line -> line.matches(
                "(?i).*(too many (clients|connections)|remaining connection slots|sorry, too many clients).*")).count();
        record("postgres-connection-rejections.json", Map.of("count", rejections, "sinceUtc", logBoundary.toString()));
        return new Measurement(cohort, percentile(latencies, 95), rejections, overlap, effects, expected.size(),
                underBudget, reference.size());
    }

    private List<Work> workload(int size) {
        var work = new ArrayList<Work>();
        for (int i = 0; i < size; i++) work.add(register("registration", i, main, 0));
        for (int i = 0; i < 5; i++) {
            long offset = i == 0 ? -BACKGROUND_LEAD_MILLIS : 0;
            work.add(register("reference-create", 50 + i, create, offset));
            work.add(work("reference-cancel", 55 + i, offset, "DELETE", REGISTRATIONS + "/" + cancelIds.get(i),
                    studentTokens.get(55 + i), null, cancelIds.get(i), null));
        }
        for (int i = 0; i < invoices.size(); i++) {
            UUID invoice = invoices.get(i);
            work.add(work("reference-pay", i, i == 0 ? -BACKGROUND_LEAD_MILLIS : 0, "POST", PAYMENTS + invoice + "/simulate-payment",
                    finance, Map.of(), invoice, null));
        }
        work.add(work("prepare", 0, 0, "POST", TERMS + "/" + preparation.id() + "/prepare",
                academic, Map.of(), preparation.id(), null));
        work.add(work("finalize", 0, -BACKGROUND_LEAD_MILLIS, "POST", TERMS + "/" + finalization.id() + "/finalize-invoices",
                finance, Map.of(), finalization.id(), null));
        for (int sample = 0; sample < 3; sample++) {
            for (var probe : fixture.probes(main)) {
                work.add(work("web-" + probe.role(), sample, 250L * sample, "GET", probe.apiPath(), probe.token(),
                        null, null, probe.webPath()));
            }
        }
        return work;
    }

    private Work register(String group, int student, S5PerformanceFixture.Term term, long offset) {
        return work(group, student, offset, "POST", REGISTRATIONS,
                studentTokens.get(student), Map.of("sectionId", term.section()), null, null);
    }

    private Work work(String group, int ordinal, long offset, String method, String path, String token,
                      Object data, UUID aggregate, String webPath) {
        String key = method.equals("POST") && (group.equals("reference-pay") || path.equals(REGISTRATIONS))
                ? runKey + "-" + group + "-" + ordinal : null;
        return new Work(group, ordinal, offset, method, path, token, data, key, UUID.randomUUID(), aggregate, webPath);
    }

    private List<Request> dispatch(List<Work> work, boolean synchronizeMoodle) throws Exception {
        var lead = synchronizeMoodle ? work.stream().filter(request -> request.group.equals("reference-create")
                && request.offset < 0).findFirst().orElseThrow() : null;
        var ready = new CountDownLatch(work.size() - (synchronizeMoodle ? 1 : 0));
        var release = new CountDownLatch(1);
        var clock = new AtomicLong();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = work.stream().filter(request -> request != lead).map(request -> executor.submit(() -> {
                ready.countDown();
                assertTrue(release.await(synchronizeMoodle ? 45 : 10, TimeUnit.SECONDS), "Load barrier release");
                long scheduled = clock.get() + TimeUnit.MILLISECONDS.toNanos(request.offset);
                while (System.nanoTime() < scheduled) LockSupport.parkNanos(scheduled - System.nanoTime());
                return send(request);
            })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS), "Every request reached the load barrier");
            var schedule = new LinkedHashMap<String, Object>();
            var responses = new ArrayList<Request>();
            long releaseDelayMillis = 1_000;
            if (synchronizeMoodle) {
                var leadResponse = send(lead);
                record("moodle-barrier-lead.json", leadResponse);
                assertEquals(201, leadResponse.status(), leadResponse::toString);
                schedule.put("moodleDebit", awaitMoodleDebit(lead.correlation()));
                schedule.put("moodleDebitObservedUtc", Instant.now().toString());
                responses.add(leadResponse);
                releaseDelayMillis = BACKGROUND_LEAD_MILLIS;
            }
            Instant barrier = Instant.now().plusMillis(releaseDelayMillis);
            clock.set(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(releaseDelayMillis));
            release.countDown();
            for (var item : pending) responses.add(item.get(20, TimeUnit.SECONDS));
            schedule.put("t0", barrier.toString());
            schedule.put("workers", work.size());
            schedule.put("leadMillis", BACKGROUND_LEAD_MILLIS);
            schedule.put("canarySpacingMillis", 250);
            record("schedule.json", schedule);
            return responses;
        }
    }

    private JsonNode awaitMoodleDebit(UUID correlation) throws Exception {
        long deadline = System.nanoTime() + DEBIT_TIMEOUT_NANOS;
        do {
            var debit = stack.ownerSql("integration", """
                    SELECT json_build_object('taskId',t.task_id,'eventId',a.event_id,
                        'correlationId',a.correlation_id,'commitUtc',pg_xact_commit_timestamp(a.xmin))
                    FROM integration_audit a JOIN integration_tasks t USING(task_id)
                    WHERE a.correlation_id='%s' AND t.target='MOODLE' AND t.operation='ENROL'
                      AND a.action='INTEGRATION_ATTEMPT_DEBITED' AND a.outcome='PROCESSING'
                    ORDER BY a.created_at,a.audit_id LIMIT 1
                    """.formatted(correlation));
            if (!debit.isBlank()) return JSON.readTree(debit);
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Moodle reference attempt was not debited within 20 seconds: " + correlation);
    }

    private Request send(Work work) {
        Instant start = Instant.now();
        long tick = System.nanoTime();
        int status = 0;
        int webStatus = 0;
        String code = null;
        String aggregate = work.aggregate == null ? null : work.aggregate.toString();
        String payment = null;
        String error = null;
        Instant finish;
        long elapsed;
        try {
            if (work.webPath != null) webStatus = fixture.webGet(work.webPath);
            var response = fixture.request(work.method, work.path, work.token, work.data, work.key, work.correlation);
            elapsed = System.nanoTime() - tick;
            finish = Instant.now();
            status = response.statusCode();
            if (!response.body().isBlank()) {
                var body = JSON.readTree(response.body());
                if (status >= 400) code = body.path("code").asString(null);
                if (status == 201 && work.path.equals(REGISTRATIONS)) aggregate = body.required("registrationId").asString();
                if (status == 201 && work.group.equals("reference-pay")) payment = body.required("paymentId").asString();
            }
        } catch (Exception failure) {
            elapsed = System.nanoTime() - tick;
            finish = Instant.now();
            error = failure.getClass().getSimpleName();
        }
        return new Request(work.group, work.ordinal, work.correlation.toString(), work.key, start.toString(),
                finish.toString(), elapsed, status, code, webStatus, aggregate, payment, error);
    }

    private List<Expected> expected(List<Request> requests) throws Exception {
        var expected = new ArrayList<Expected>();
        for (var row : requests) {
            switch (row.group) {
                case "registration" -> {
                    if (row.status == 201) expected.add(enrollment(row, main, "ENROL", 1));
                }
                case "reference-create" -> {
                    if (row.status == 201) expected.add(enrollment(row, create, "ENROL", 1));
                }
                case "reference-cancel" -> expected.add(enrollment(row, cancel, "UNENROL", 2));
                case "reference-pay" -> expected.add(new Expected(row.group, row.ordinal, row.aggregate,
                        "SUBMIT_PAYMENT", 1, row.payment, row.payment, null, row.correlation));
                default -> {
                    // Reads and prepare/finalize alone do not create integration tasks.
                }
            }
        }
        for (var row : requests) {
            if (row.group.startsWith("web-")) {
                assertEquals(200, row.webStatus, row::toString);
                assertEquals(200, row.status, row::toString);
            } else if (!row.group.equals("registration")) {
                int status = switch (row.group) {
                    case "prepare", "finalize" -> 202;
                    case "reference-cancel" -> 204;
                    default -> 201;
                };
                assertEquals(status, row.status, row::toString);
            }
            assertEquals(null, row.error, row::toString);
        }
        assertEquals(20, expected.stream().filter(item -> !item.group.equals("registration")).count());
        return expected;
    }

    private Expected enrollment(Request request, S5PerformanceFixture.Term term, String operation, int version) {
        return new Expected(request.group, request.ordinal, request.aggregate, operation, version,
                studentIds.get(request.ordinal) + ":" + term.section(), null, term.label(), request.correlation);
    }

    private Map<String, JsonNode> enrollmentCommits(List<Expected> items) throws Exception {
        return rows(stack.enrollmentSql("""
                SELECT json_build_object('id',r.registration_id,'coreCommit',pg_xact_commit_timestamp(r.xmin),
                    'status',r.status,'studentId',r.student_id,'sectionId',r.section_id,
                    'version',r.enrollment_pair_version,'eventId',o.event_id,'correlationId',o.payload->>'correlationId')
                FROM registrations r JOIN outbox_events o ON o.aggregate_id=r.registration_id
                    AND o.aggregate_version=r.version
                WHERE r.registration_id IN (%s)
                """.formatted(ids(items.stream().filter(item -> item.payment == null).map(Expected::aggregate).toList()))), "id");
    }

    private Map<String, JsonNode> paymentCommits(List<Expected> items) throws Exception {
        return rows(stack.billingSql("""
                SELECT json_build_object('id',p.payment_id,'coreCommit',pg_xact_commit_timestamp(p.xmin),
                    'invoiceId',p.invoice_id,'amountVnd',p.amount_vnd,'paidAt',p.paid_at,'status',i.status,
                    'eventId',o.event_id,'correlationId',o.payload->>'correlationId')
                FROM payments p JOIN invoices i USING(invoice_id)
                    JOIN outbox_events o ON o.aggregate_id=p.invoice_id AND o.event_type='PaymentRecorded.v1'
                WHERE p.payment_id IN (%s)
                """.formatted(ids(items.stream().filter(item -> item.payment != null).map(Expected::payment).toList()))), "id");
    }

    private Map<String, JsonNode> observeTasks(List<Expected> expected) throws Exception {
        var ids = ids(expected.stream().map(Expected::aggregate).toList());
        Map<String, JsonNode> tasks;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(75);
        do {
            var sample = rows(stack.ownerSql("integration", """
                    SELECT json_build_object('key',t.aggregate_id||':'||t.operation,'taskId',t.task_id,
                        'eventId',t.event_id,'correlationId',t.correlation_id,'target',t.target,'operation',t.operation,
                        'version',t.desired_version,'resourceKey',t.resource_key,'status',t.status,'lastError',t.last_error_code,
                        'lastAttempt',t.last_attempt_at,'attempts',t.attempts,'remoteReference',t.remote_reference,
                        'completionAuditId',s.audit_id,'completionCommit',s.success_commit,
                        'taskRowCommit',pg_xact_commit_timestamp(t.xmin),
                        'inboxCommit',pg_xact_commit_timestamp(i.xmin))
                    FROM integration_tasks t
                    LEFT JOIN inbox_events i ON i.consumer_name='sdu-event-ingress' AND i.event_id=t.event_id
                    LEFT JOIN LATERAL (
                        SELECT a.audit_id,pg_xact_commit_timestamp(a.xmin) AS success_commit
                        FROM integration_audit a WHERE a.task_id=t.task_id AND a.event_id=t.event_id
                            AND a.correlation_id=t.correlation_id AND a.outcome='SUCCESS'
                            AND a.action IN ('INTEGRATION_TASK_COMPLETED','INTEGRATION_RECONCILED')
                        ORDER BY a.created_at,a.audit_id LIMIT 1
                    ) s ON true
                    WHERE t.aggregate_id IN (%s)
                    """.formatted(ids)), "key");
            tasks = sample;
            if (expected.stream().allMatch(item -> {
                var task = sample.get(item.key());
                return task != null && task.hasNonNull("completionCommit");
            })) break;
            Thread.sleep(600);
        } while (System.nanoTime() < deadline);
        record("integration-owner-rows.json", tasks);
        return tasks;
    }

    private List<TaskResult> reconcile(List<Expected> expected, Map<String, JsonNode> tasks,
                                       Map<String, JsonNode> enrollment, Map<String, JsonNode> billing) throws Exception {
        var results = new ArrayList<TaskResult>();
        var membership = fixture.moodle("readback");
        record("moodle-membership.json", membership);
        var ledger = rows(stack.ownerSql("legacy_accounting", """
                SELECT json_build_object('id',payment_id,'invoiceId',invoice_id,'amountVnd',amount_vnd,'paidAt',paid_at,
                    'reference',accepted_reference,'commit',pg_xact_commit_timestamp(xmin))
                FROM ledger_records WHERE invoice_id IN (%s)
                """.formatted(ids(invoices.stream().map(UUID::toString).toList()))), "id");
        record("accounting-ledger.json", ledger);
        for (var item : expected) {
            var core = item.payment == null ? enrollment.get(item.aggregate) : billing.get(item.payment);
            assertTrue(core != null, () -> "Missing acknowledged core effect for " + item);
            assertEquals(item.correlation, core.required("correlationId").asString());
            assertEquals(item.payment != null ? "PAID" : item.operation.equals("UNENROL") ? "CANCELLED" : "ACTIVE",
                    core.required("status").asString());
            var row = tasks.get(item.key());
            if (row == null) {
                results.add(new TaskResult(item, "MISSING", core.required("coreCommit").asString(), null, -1, false, false));
                continue;
            }
            assertEquals(core.required("eventId").asString(), row.required("eventId").asString());
            assertEquals(item.correlation, row.required("correlationId").asString());
            assertEquals(item.version, row.required("version").asInt());
            assertEquals(item.resource, row.required("resourceKey").asString());
            assertEquals(item.payment == null ? "MOODLE" : "ACCOUNTING", row.required("target").asString());
            String status = row.required("status").asString();
            String committed = core.required("coreCommit").asString();
            String succeeded = row.path("completionCommit").asString(null);
            long nanos = succeeded == null ? -1 : Duration.between(time(committed), time(succeeded)).toNanos();
            assertTrue(succeeded == null || nanos >= 0);
            boolean verified = false;
            if ("SUCCESS".equals(status)) assertTrue(nanos >= 0, "SUCCESS must have a valid commit audit");
            if (succeeded != null) {
                assertTrue(row.hasNonNull("completionAuditId"), "A terminal commit requires a durable audit ID");
                if (item.payment == null) {
                    var course = membership.required("members").required(item.course);
                    assertTrue(contains(course, membership.required("witness").asLong()), "Moodle course witness");
                    assertEquals("ENROL".equals(item.operation), contains(course, fixture.externalStudent(item.ordinal)));
                } else {
                    assertPayment(item, core, ledger.get(item.payment), row);
                }
                verified = true;
            }
            results.add(new TaskResult(item, status, committed, succeeded, nanos,
                    verified && nanos < Duration.ofSeconds(60).toNanos(), verified));
        }
        return results;
    }

    private void assertPayment(Expected item, JsonNode core, JsonNode ledger, JsonNode task) throws Exception {
        assertTrue(ledger != null, "One independent ledger row by paymentId and invoiceId");
        assertEquals(item.aggregate, ledger.required("invoiceId").asString());
        assertEquals(core.required("amountVnd"), ledger.required("amountVnd"));
        assertEquals(time(core.required("paidAt").asString()), time(ledger.required("paidAt").asString()));
        String reference = ledger.required("reference").asString();
        assertFalse(reference.isBlank());
        assertEquals(reference, task.required("remoteReference").asString());
        String xml = RecoveryFixture.soapStatus(stack, UUID.fromString(item.payment), UUID.fromString(item.aggregate));
        var parser = DocumentBuilderFactory.newInstance();
        parser.setNamespaceAware(true);
        parser.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        parser.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        parser.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var response = parser.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        assertEquals(item.payment, field(response, "paymentId"));
        assertEquals(item.aggregate, field(response, "invoiceId"));
        assertEquals(core.required("amountVnd").asString(), field(response, "amountVnd"));
        assertEquals(time(core.required("paidAt").asString()), time(field(response, "paidAt")));
        assertEquals(reference, field(response, "acceptedReference"));
        record("accounting-" + item.payment + ".xml", xml);
    }

    private static String field(org.w3c.dom.Document document, String field) {
        var elements = document.getElementsByTagNameNS("*", field);
        assertEquals(1, elements.getLength(), field);
        return elements.item(0).getTextContent();
    }

    private List<Integer> coreEffects() throws Exception {
        var receipt = JSON.readTree(stack.enrollmentSql("""
                SELECT json_build_array(
                    (SELECT used_seats FROM seat_ledger WHERE section_id='%1$s'),
                    (SELECT count(*) FROM registrations WHERE term_id='%2$s' AND status='ACTIVE'),
                    (SELECT coalesce(sum(credits),0) FROM student_term_state WHERE term_id='%2$s'),
                    (SELECT count(*) FROM outbox_events WHERE event_type='EnrollmentCreated.v1'
                        AND payload->'data'->>'sectionId'='%1$s'),
                    (SELECT count(*) FROM audit_records WHERE action='REGISTRATION_CREATE' AND outcome='SUCCESS'
                        AND resource_id IN (SELECT registration_id FROM registrations WHERE term_id='%2$s')))
                """.formatted(main.section(), main.id())));
        assertEquals("t", stack.enrollmentSql("""
                SELECT NOT EXISTS(SELECT FROM student_term_state s WHERE term_id='%1$s'
                    AND credits<>(SELECT coalesce(sum(credits),0) FROM registrations r
                        WHERE r.student_id=s.student_id AND r.term_id=s.term_id AND r.status='ACTIVE'))
                    AND NOT EXISTS(SELECT FROM registrations r WHERE term_id='%1$s'
                        AND (status<>'ACTIVE' OR credits<>3 OR enrollment_pair_version<>1
                            OR NOT EXISTS(SELECT FROM enrollment_pair_state p WHERE p.latest_registration_id=r.registration_id
                                AND p.student_id=r.student_id AND p.section_id=r.section_id
                                AND p.pair_version=1 AND p.desired_status='ENROLLED')))
                """.formatted(main.id())), "Settled credit, registration and pair invariants");
        return receipt.valueStream().map(JsonNode::asInt).toList();
    }

    private void assertRejectedEffects(List<Request> requests) throws Exception {
        var rejected = requests.stream().filter(request -> "SECTION_FULL".equals(request.code)).toList();
        if (rejected.isEmpty()) return;
        var correlations = ids(rejected.stream().map(Request::correlation).toList());
        var students = ids(rejected.stream().map(row -> studentIds.get(row.ordinal).toString()).toList());
        var rejection = JSON.readTree(stack.enrollmentSql("""
                SELECT json_build_array(
                    (SELECT count(*) FROM audit_records WHERE action='REGISTRATION_CREATE' AND resource_id='%1$s'
                        AND outcome='REJECTED' AND reason='SECTION_FULL' AND correlation_id IN (%2$s)),
                    (SELECT count(*) FROM registrations WHERE section_id='%1$s' AND student_id IN (%3$s)),
                    (SELECT count(*) FROM enrollment_pair_state WHERE section_id='%1$s' AND student_id IN (%3$s)),
                    (SELECT count(*) FROM outbox_events WHERE payload->>'correlationId' IN (%4$s)))
                """.formatted(main.section(), correlations, students,
                        rejected.stream().map(row -> "'" + UUID.fromString(row.correlation) + "'").collect(Collectors.joining(",")))));
        record("section-full-effects.json", rejection);
        assertEquals(List.of(rejected.size(), 0, 0, 0), rejection.valueStream().map(JsonNode::asInt).toList());
    }

    private Map<String, Boolean> overlap(List<Request> requests, Map<String, JsonNode> tasks, Instant start, Instant finish,
                                         Instant logBoundary, List<Expected> expected, Map<String, JsonNode> billing) throws Exception {
        fixture.waitFinalization(finalization);
        S5PerformanceFixture.waitFor("Catalog preparation completed", 75, () -> "SUCCESS".equals(stack.ownerSql("catalog",
                "SELECT status FROM preparation_jobs WHERE term_id='" + preparation.id() + "'")));
        String catalog = stack.ownerSql("catalog", """
                SELECT to_char(pg_xact_commit_timestamp(xmin) AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                FROM preparation_jobs WHERE term_id='%s'
                """.formatted(preparation.id()));
        var catalogRequest = stack.ownerSql("catalog", """
                SELECT to_char(pg_xact_commit_timestamp(xmin) AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                FROM audit_records WHERE action='TERM_PREPARE' AND outcome='SUCCESS' AND resource_id='%s'
                """.formatted(preparation.id())).lines().toList();
        var catalogFreeze = stack.billingSql("""
                SELECT to_char(pg_xact_commit_timestamp(xmin) AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                FROM term_fee_policies WHERE status='FROZEN' AND term_id='%s'
                """.formatted(preparation.id())).lines().toList();
        var issuanceTimes = stack.billingSql("""
                SELECT to_char(pg_xact_commit_timestamp(xmin) AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                FROM invoices WHERE term_id='%s' AND status='ISSUED' ORDER BY issued_at
                """.formatted(finalization.id())).lines().toList();
        var snapshotVerified = stack.billingSql("""
                SELECT to_char(pg_xact_commit_timestamp(a.xmin) AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                FROM audit_records a JOIN billing_finalization_runs r ON a.resource_id=r.run_id
                WHERE a.action='FINALIZATION_SNAPSHOT_VERIFIED' AND a.outcome='SUCCESS'
                    AND r.loaded_registration_count=5 AND r.term_id='%s'
                """.formatted(finalization.id())).lines().toList();
        assertEquals(1, catalogRequest.size());
        assertEquals(1, catalogFreeze.size());
        assertEquals(1, snapshotVerified.size());
        assertEquals(5, issuanceTimes.size());
        var analyticsTimes = stack.ownerSql("analytics", """
                SELECT to_char(pg_xact_commit_timestamp(xmin) AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                FROM inbox_events WHERE event_id IN (%s) ORDER BY processed_at
                """.formatted(ids(billing.values().stream().map(row -> row.required("eventId").asString()).toList())))
                .lines().toList();
        var moodle = MoodleTestTarget.configured();
        String moodleContainer = moodle.network().replaceFirst("_frontend$", "") + "-web-1";
        var moodleTimes = new ArrayList<MoodleRequest>();
        String moodleLog = stack.run(List.of("docker", "logs", "--timestamps", "--since", logBoundary.toString(),
                "--until", finish.plusSeconds(10).toString(), moodleContainer));
        for (String line : moodleLog.lines().toList()) {
            var match = MOODLE_POST.matcher(line);
            if (match.find()) {
                Instant startedSecond = OffsetDateTime.parse(match.group(2), APACHE_TIME).toInstant();
                moodleTimes.add(new MoodleRequest(startedSecond.toString(), match.group(1), Integer.parseInt(match.group(3))));
            }
        }
        record("moodle-http-intervals.json", moodleTimes);
        var accountingTimes = stack.ownerSql("legacy_accounting", """
                SELECT to_char(pg_xact_commit_timestamp(xmin) AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                FROM ledger_records WHERE invoice_id IN (%s) ORDER BY accepted_at
                """.formatted(ids(invoices.stream().map(UUID::toString).toList()))).lines().toList();
        var committedTypes = new LinkedHashMap<String, List<String>>();
        committedTypes.put("catalogRequest", catalogRequest);
        committedTypes.put("catalogFeeFreeze", catalogFreeze);
        committedTypes.put("catalogWorkerCompleted", List.of(catalog));
        committedTypes.put("billingSnapshotVerified", snapshotVerified);
        committedTypes.put("billingInvoicesIssued", issuanceTimes);
        committedTypes.put("analyticsConsumeAndEvaluate", analyticsTimes);
        committedTypes.put("accountingLedger", accountingTimes);
        record("overlap-timestamps.json", committedTypes);
        var overlap = new LinkedHashMap<String, Boolean>();
        overlap.put("catalog", overlaps(start, finish, catalogRequest) || overlaps(start, finish, catalogFreeze)
                || inWindow(time(catalog), start, finish));
        overlap.put("billingFinalization", overlaps(start, finish, snapshotVerified) || overlaps(start, finish, issuanceTimes));
        overlap.put("analyticsConsumeAndEvaluate", overlaps(start, finish, analyticsTimes));
        overlap.put("accountingLedger", overlaps(start, finish, accountingTimes));
        overlap.put("moodleHttp", moodleTimes.stream().anyMatch(request -> request.definitelyOverlaps(start, finish)));
        var expectedKeys = expected.stream().map(Expected::key).collect(Collectors.toSet());
        var attempts = tasks.entrySet().stream().filter(entry -> expectedKeys.contains(entry.getKey()))
                .map(Map.Entry::getValue).filter(task -> task.hasNonNull("lastAttempt") && task.hasNonNull("completionCommit"))
                .map(task -> new IntegrationAttempt(task.required("target").asString(), task.required("taskId").asString(),
                        task.required("lastAttempt").asString(), task.required("completionCommit").asString()))
                .toList();
        record("integration-attempt-intervals.json", attempts);
        overlap.put("esbMoodle", attempts.stream().anyMatch(attempt -> attempt.overlaps("MOODLE", start, finish)));
        overlap.put("esbAccounting", attempts.stream().anyMatch(attempt -> attempt.overlaps("ACCOUNTING", start, finish)));
        for (String group : List.of("reference-create", "reference-cancel", "reference-pay",
                "web-STUDENT", "web-ACADEMIC_ADMIN", "web-FINANCE_ADMIN", "web-SYSTEM_ADMIN")) {
            overlap.put(group, requests.stream().filter(request -> request.group.equals(group)).anyMatch(request ->
                    time(request.started).isBefore(finish) && time(request.finished).isAfter(start)));
        }
        var extras = stack.ownerSql("integration", """
                SELECT aggregate_id||':'||operation FROM integration_tasks WHERE created_at>='%s'::timestamptz ORDER BY created_at
                """.formatted(logBoundary));
        record("overlap-results.json", overlap);
        assertTrue(extras.lines().allMatch(expectedKeys::contains), () -> "Unexpected in-window integration population: " + extras);
        return overlap;
    }

    private static boolean contains(JsonNode members, long id) {
        return members.valueStream().anyMatch(member -> member.asLong() == id);
    }

    private static boolean inWindow(Instant sampled, Instant start, Instant finish) {
        return !sampled.isBefore(start) && !sampled.isAfter(finish);
    }

    private static boolean overlaps(Instant start, Instant finish, List<String> times) {
        return times.stream().anyMatch(at -> inWindow(time(at), start, finish));
    }

    private static Instant time(String value) {
        return OffsetDateTime.parse(value).toInstant();
    }

    private static long percentile(List<Long> samples, int percentile) {
        return samples.get(Math.ceilDiv(samples.size() * percentile, 100) - 1);
    }

    private static String ids(List<String> ids) {
        if (ids.isEmpty()) return "NULL";
        return ids.stream().map(UUID::fromString).map(id -> "'" + id + "'").collect(Collectors.joining(","));
    }

    private static Map<String, JsonNode> rows(String jsonl, String idField) {
        var rows = new HashMap<String, JsonNode>();
        jsonl.lines().filter(line -> !line.isBlank()).map(JSON::readTree).forEach(row ->
                assertEquals(null, rows.put(row.required(idField).asString(), row), "Duplicate owner row"));
        return rows;
    }

    private String queues() throws Exception {
        return stack.command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "list_queues", "-p", "sdu", "name",
                "messages_ready", "messages_unacknowledged");
    }

    private void record(String name, Object value) throws Exception {
        JSON.writeValue(evidence.resolve(name).toFile(), value);
    }

    private record Work(String group, int ordinal, long offset, String method, String path, String token,
                        Object data, String key, UUID correlation, UUID aggregate, String webPath) {}
    private record MoodleRequest(String startedSecond, String completed, int status) {
        boolean definitelyOverlaps(Instant start, Instant end) {
            Instant completion = time(completed);
            Instant endOfStartSecond = time(startedSecond).plusSeconds(1);
            Instant latestStart = endOfStartSecond.isBefore(completion) ? endOfStartSecond : completion;
            return status >= 200 && status < 300 && !completion.isBefore(start) && !latestStart.isAfter(end);
        }
    }
    private record IntegrationAttempt(String target, String taskId, String debit, String successCommit) {
        boolean overlaps(String expectedTarget, Instant start, Instant end) {
            Instant attempt = time(debit);
            Instant completion = time(successCommit);
            return target.equals(expectedTarget) && !attempt.isAfter(completion)
                    && !attempt.isAfter(end) && !completion.isBefore(start);
        }
    }
    record Request(String group, int ordinal, String correlation, String idempotencyKey, String started, String finished,
                   long elapsedNanos, int status, String code, int webStatus, String aggregate, String payment, String error) {}
    record Expected(String group, int ordinal, String aggregate, String operation, int version, String resource,
                    String payment, String course, String correlation) {
        String key() { return aggregate + ":" + operation; }
    }
    record TaskResult(Expected expected, String status, String coreCommit, String successCommit, long elapsedNanos,
                      boolean underBudget, boolean readBackVerified) {}
    record Measurement(List<Request> registrationAttempts, long p95Nanos, long connectionRejections,
                       Map<String, Boolean> overlap, List<Integer> coreEffects, int expectedTasks, long withinBudget,
                       int referenceTasks) {}
}
