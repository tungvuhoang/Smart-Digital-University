# S5 Acceptance Traceability — AT-01–AT-160

**T-101 · S5 GO · 2026-12-18.** Root Batch D xác minh đủ 160/160 AT theo raw case và NV-01–24. Các dòng bên dưới giữ truy vết về gate gốc. [160 AT trên candidate](../../logs/s5-batch-d/20261217T192333838Z-23004/release-at-evidence.csv) · [24 NV](../../logs/s5-batch-d/20261217T192333838Z-23004/release-nv-evidence.csv) · [Báo cáo S5](../../docs/runbooks/s5-acceptance.md#t-101--s5-go--2026-12-18)

**T-101 · BLOCKED · 2026-12-17.** Đối chiếu tĩnh xác nhận đủ 160/160 ID duy nhất, từng bộ ID/scenario/oracle và thứ tự khớp SDD §31. Các trạng thái theo từng dòng tiếp tục phản ánh phạm vi evidence đã nghiệm thu ở gate gốc. Kiểm chứng raw case theo từng AT và release disposition trên `8c85550` còn mở. Batch C có 442/442 JUnit từ 120 XML và 8/8 executable JAR khớp SHA-256; điều kiện vào Batch D còn thiếu disposition cho các advisory áp dụng. [Hồ sơ T-101](../../docs/runbooks/task-evidence.md#t-101--blocked--2026-12-17) · [Release readiness](../../docs/runbooks/s5-acceptance.md#release-readiness-checklist)

Lượt remediation trên baseline này đạt 23/23 IT cho ba pin Java và 1/1 full-system Compose smoke trên Temurin mới. Project Owner đã duyệt PostgreSQL Alpine và RabbitMQ Ubuntu vá glibc. Diễn tập logical restore Debian → Alpine đạt trên 8 DB SDU và DB Moodle; DB isolation, broker topology và Analytics quorum observer đạt trong 13/13 IT. Các dòng AT vẫn cần chốt evidence release sau khi xử lý finding còn mở và chạy root riêng Batch D. [Hồ sơ PostgreSQL và RabbitMQ](../../docs/runbooks/task-evidence.md#t-101--postgresql-alpine-và-rabbitmq-ubuntu-vá-glibc--2026-12-17) · [Triage](../../docs/runbooks/s5-security-triage.md)

Batch D bổ sung evidence targeted PASS cho AT-111 và AT-160 trên snapshot pin PostgreSQL Alpine 3.25, RabbitMQ vá glibc, Java/Ryuk mới và Moodle thật. `RecoveryCheckpointIT` đạt 1 IT cùng 39 unit, exit 0 và zero failure/error/skip. AT-111 có 56 artifact, 125 archive receipts, cohort hash khớp và zero known missing effects. AT-160 xác minh incident cùng resolution, same-key response và một ledger row sau restore set B. Full root release và tổng hợp toàn bộ 160 AT vẫn pending. [Batch D](../../docs/runbooks/task-evidence.md#t-101--recovery-trên-pin-cuối-và-điều-kiện-release--2026-12-17) · [Oracle recovery](../../logs/s5-batch-d/pinned-recovery-20261217T115007198Z/recovery-oracles.json)

**Batch C root · FAIL · 2026-12-17.** Lượt root tái xác nhận 50/50 accepted, p95 916,85 ms và đúng Last-seat 1/99. AT-113 Healthy còn 57/70 dưới 60 giây và Last-seat không đạt overlap ESB–Moodle của AT-112. AT-111/160 có recovery XML đạt trong cùng lượt. Gate tổng thể còn mở. [Root XML](../../logs/s5-batch-c/20261216T161338537Z-10624/root-verify.summary.xml) · [Performance RCA](../../logs/s5-batch-c/20261216T161338537Z-10624/t097-root-failure.md).

**Batch C PASS · 2026-12-17**. Root Maven exit 0, 442 JUnit, 18 Vitest và 15 Playwright, zero failure/error/skip. Kiểm tra SHA-256 574 source paths và 8 JAR. [Root XML](../../logs/s5-batch-c/20261217T044341431Z-14428/root-verify.summary.xml) · [Gate summary](../../logs/s5-batch-c/20261217T044341431Z-14428/batch-c-gates.json).

Ma trận giữ nguyên scenario/oracle của [SDD §31](../../docs/sdd/SDD-v2.0.md#31-acceptance-test-specification). Cột evidence trước S5 dẫn đến gate đã nghiệm thu theo phạm vi tương ứng. Trạng thái S5 là disposition để thực thi. Mọi dòng đều qua tổng hợp release tại T-101.

| Ký hiệu | Trạng thái | Số AT |
|---|---|---:|
| R | Đã nghiệm thu theo scope prior gate, cần regression ở S5. | 154 |
| P | Đã nghiệm thu core-only hoặc asynchronous workload riêng. Chưa đủ evidence tải full-system, giữ regression và chạy full-system workload tại S5. | 4 |
| V | Đã qua direct acceptance và root gate của S5 Batch B. | 2 |
| Ngoài MVP | Không có AT mang ID thuộc loại này trong §31. Phạm vi ngoài MVP ghi riêng dưới ma trận. | 0 |

Baseline có 158 AT với evidence nghiệm thu cho phạm vi tương ứng ở S0–S4, trong đó 4 có khoảng trống full-system. AT-111 và AT-160 có direct acceptance evidence trong Batch B. Ký hiệu R và P giữ phạm vi nghiệm thu và regression theo từng dòng. Trước khi đánh dấu full acceptance, điền exact raw report locator, case/oracle, run/commit/fixture, expected/actual, exit count và disposition cho từng dòng. Thiếu raw proof, source equivalence hoặc áp dụng khác scope thì chạy trực tiếp và giữ chặn khi chưa đạt. Các sub-oracle nhiều sprint phải có đủ phần, nhất là AT-08, AT-13, AT-59, AT-114, AT-129–131, AT-144 và các consumer khác nhau của AT-148/149.

AT-02/25/112/113 đạt hai lượt targeted liên tiếp sau S5-DEC-02 trên PostgreSQL 16.16, RabbitMQ 4.4.2/Ra 3.2.0, Keycloak 26.8.3 và Moodle 4.5.17. Mỗi lượt có Healthy-50 accepted 50/50, 70/70 durable SUCCESS dưới 60 giây, Last-seat đúng 1/99, 21/21 dưới 60 giây, core effects đúng và 14/14 overlap cho mỗi cửa sổ. Healthy p95 lần lượt 1.052,15 và 1.303,40 ms. Core regression giữ theo scope đã kiểm. [Lượt 1](../../logs/s5-batch-c/t097-dec02-candidate-20261217T035324052Z-1-20261217T035324303Z/verified-per-window.json) · [Lượt 2](../../logs/s5-batch-c/t097-dec02-candidate-20261217T035324052Z-2-20261217T040238921Z/verified-per-window.json) · [Core regression](../../logs/s5-batch-c/t097-patched-regression-20261216T104613912Z/summary.txt).

Candidate T-098 kiểm lại AT-111/160 sau amendment RabbitMQ với volume restore mới cùng phiên bản, giữ guard volume rỗng. `RecoveryCheckpointIT` exit 0. AT-111 xác minh khôi phục và replay với 125 receipts, zero known missing effects, Analytics FRESH. AT-160 khớp coordinated set B, same-key response và một ledger row. Security regression gồm Gateway, DB/broker isolation, XXE, replay/audit và browser foundation. S5-DEC-03 vá hai advisory Moderate bằng Vitest và `@vitest/mocker` 4.1.12. Production/full audit zero findings, Vitest 18/18, Playwright 15/15 và build exit 0. [Recovery XML](../../logs/s5-batch-c/t098-recovery-nocopy-20261216T113934848Z/TEST-vn.sdu.infrastructure.RecoveryCheckpointIT.xml) · [Recovery oracle](../../logs/s5-batch-c/t098-recovery-nocopy-20261216T113934848Z/recovery-report/results.json) · [Security composite](../../logs/s5-batch-c/t098-security-composite.json) · [Audit sau khi vá](../../logs/s5-batch-c/t098-dec03-20261217T041223097Z/lock-audit-scope.json).

T-099 xác minh pinned bootstrap, Compose health, restart persistence và Analytics operation với 10 IT. T-100 xác minh bốn vai trò, Analytics và các liên kết proof ESB/recovery với 7 IT, 12 Playwright và 12 recordings. FR-S5-08/09 giữ scoped demo evidence và chờ root Batch C. [Bootstrap](../../docs/runbooks/bootstrap.md#s5-isolated-deployment) · [Demo](../../docs/runbooks/s5-acceptance.md) · [T-099 XML summary](../../logs/s5-batch-c/t099-deployment-20261216T152918532Z/summary.txt) · [T-100 browser summary](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/media-and-browser.summary.txt).

**Chỉ mục evidence** · [S0 T-014](../../docs/runbooks/task-evidence.md#t-014--pass--2026-11-27) · [S1](../../docs/runbooks/s1-acceptance.md#traceability-at-01160) · [S2](../../docs/runbooks/s2-acceptance.md#truy-vết-acceptance) · [S3](../../docs/runbooks/s3-acceptance.md#traceability) · [S4 và handover](../../docs/runbooks/s4-acceptance.md) · [Hồ sơ từng task](../../docs/runbooks/task-evidence.md)

## SDD §31.2 · Original acceptance

| AT | Scenario SDD | Oracle SDD | Evidence trước S5 | Trạng thái S5 và task |
|---|---|---|---|---|
| AT-01 | ACTIVE student registers an available section | 201; one ACTIVE registration; correct counters; one outbox event | S1 T-031–035/042 · RegistrationIT, IdempotencyIT, StudentClientIT, TermCloseIT | R · T-091 |
| AT-02 | 100 eligible concurrent requests compete for one seat | Exactly one succeeds; capacity invariant holds | S1 T-042 và S4 T-089 · CoreAcceptanceIT#lastSeat100RequestsExactlyOneCommit | P · T-097 |
| AT-03 | Two concurrent registrations would exceed 24 credits | No committed total above 24 | S1 T-031–035/042 · RegistrationIT, IdempotencyIT, StudentClientIT, TermCloseIT | R · T-091 |
| AT-04 | Duplicate section, duplicate course or overlapping schedule | Correct 409 error; no additional business effect | S1 T-031–035/042 · RegistrationIT, IdempotencyIT, StudentClientIT, TermCloseIT | R · T-091 |
| AT-05 | Retry successful registration with same key and body | Original response; no duplicate registration | S1 T-031–035/042 · RegistrationIT, IdempotencyIT, StudentClientIT, TermCloseIT | R · T-091 |
| AT-06 | Reuse successful key with different body | 409 IDEMPOTENCY_KEY_REUSED | S1 T-031–035/042 · RegistrationIT, IdempotencyIT, StudentClientIT, TermCloseIT | R · T-091 |
| AT-07 | Student eligibility timeout | 503; registration and counters unchanged | S1 T-031–035/042 · RegistrationIT, IdempotencyIT, StudentClientIT, TermCloseIT | R · T-092 |
| AT-08 | Cancel ACTIVE registration before close | 204; seats and credits decrease once; Cancel event; draft reconciles | S1 cancel/counters + S2 BillingCancellationIT, BillingAcceptanceIT · draft reconciliation | R · T-091 |
| AT-09 | Cancel ACTIVE registration after close | 409 REGISTRATION_CLOSED | S1 T-031–035/042 · RegistrationIT, IdempotencyIT, StudentClientIT, TermCloseIT | R · T-091 |
| AT-10 | Finalize invoices after closing | Verified snapshot; correct lines and totals; ISSUED | S2 · BillingAcceptanceIT, BillingSnapshotIT, BillingIssuanceIT, BillingPaymentIT | R · T-091 |
| AT-11 | Pay DRAFT or repeat payment using another key | Reject invalid state; no duplicate payment | S2 · BillingAcceptanceIT, BillingSnapshotIT, BillingIssuanceIT, BillingPaymentIT | R · T-091 |
| AT-12 | Stop RabbitMQ before outbox publication | Core commits; event retained; publication resumes after recovery | S1 CoreRecoveryIT + S2 BillingMessagingRecoveryIT; S3/S4 regression | R · T-092 |
| AT-13 | Crash after publish before marking PUBLISHED | Duplicate delivery allowed; Billing and Integration effects remain idempotent | S1 core publisher + S2 BillingMessagingRecoveryIT + S3 CoreRecoveryIT#expiredOutboxAfterRestart và Camel dedup | R · T-092 |
| AT-14 | Register and synchronize with real Moodle | Moodle shows correct active enrolment | S3 · MoodleRuntimeAcceptance#realEnrollmentCreationsAndCancellationSurviveTheMoodleOutage | R · T-091 |
| AT-15 | Cancel after successful Moodle enrolment | Moodle converges to unenrolled | S3 · MoodleRuntimeAcceptance#realEnrollmentCreationsAndCancellationSurviveTheMoodleOutage | R · T-091 |
| AT-16 | Deliver Cancel version 2 before Create version 1 | No stale reenrollment; cancellation tombstone retained | S3 · IntegrationInboxIT và MoodleRuntimeAcceptance#staleEventsAndCapabilityLossCannotChangeTheRealMoodleState | R · T-092 |
| AT-17 | Moodle unavailable then recovers during retry cycle | Registration remains committed; integration becomes SUCCESS | S1 CoreRecoveryIT (broker) + S3 MoodleRuntimeAcceptance, RestartPersistenceIT; S4 T-089 fault evidence | R · T-092 |
| AT-18 | Simulated payment synchronized to SOAP simulator | Exactly one ledger record; valid SOAP acceptance | S3 · AccountingAdapterIT#billingCommitsDuringActualOutageAndEsbPostsOnceAfterRestart, RestartPersistenceIT; S4 fault regression | R · T-091 |
| AT-19 | Duplicate PaymentRecorded event | Exactly one external ledger record | S3 · AccountingAdapterIT#billingCommitsDuringActualOutageAndEsbPostsOnceAfterRestart, RestartPersistenceIT; S4 fault regression | R · T-092 |
| AT-20 | Invalid XSD or missing Moodle mapping | Observable permanent failure; no false SUCCESS | S3 · MoodleAdapterIT, AccountingAdapterIT, AccountingSimulatorIT | R · T-092 |
| AT-21 | SYSTEM_ADMIN replays corrected eligible task | Audit recorded; stable business identity; no duplicate payment | S3 · IntegrationApiIT, IntegrationReconciliationIT; S4 System regression | R · T-098 |
| AT-22 | Student attempts to access another student's resource | 404; no PII leakage | S0 IAM foundation, S1 core, S2 BillingGatewayIT, S3 IntegrationGatewayIT, S4 AnalyticsGatewayIT và role browser suites | R · T-098 |
| AT-23 | Expired token or incorrect role | Correct 401/403; no unauthorized effect | S0 IAM foundation, S1 core, S2 BillingGatewayIT, S3 IntegrationGatewayIT, S4 AnalyticsGatewayIT và role browser suites | R · T-098 |
| AT-24 | Evaluate low credits and overdue tuition | Correct rule evidence and freshness information | S4 · AcademicRuleTest, CohortEvaluationIT, OverduePaymentIT, DashboardFreshnessTest và AnalyticsGatewayIT | R · T-091 |
| AT-25 | Healthy 50-concurrent registration workload | p95 below two seconds; invariants hold | S1 T-042 và S4 T-089 · CoreAcceptanceIT#healthy50ConcurrentRegistrations | P · T-097 |
| AT-26 | Stop and restart Camel during pending work | Tasks retained; recovery resumes | S3 · RestartPersistenceIT, IntegrationWorkerIT và MoodleRuntimeAcceptance#recoversAWorkerCrashAfterMoodleAppliedTheMutation | R · T-092 |

## SDD §31.3 · Enrollment và concurrency

| AT | Scenario SDD | Oracle SDD | Evidence trước S5 | Trạng thái S5 và task |
|---|---|---|---|---|
| AT-27 | Two first registrations for same student and term | One student_term_state row; no lost credit update | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-28 | Concurrent requests with same idempotency key | One registration and one event | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-29 | Commit succeeds but HTTP response is lost | Retry returns stored response | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-30 | Retry successful registration while Student Service is down | Stored response returned without new eligibility decision | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-31 | Two DELETE requests target same registration | Counter decrement occurs once | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-32 | Create and Cancel compete for same student/section | Valid final state; no negative counters | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-33 | Registration decision exactly at openAt with OPEN state | Registration permitted | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-34 | Registration decision exactly at closeAt | 409 REGISTRATION_CLOSED | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-35 | Request starts before deadline but waits for lock until after deadline | Rejected; no mutation | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-092 |
| AT-36 | Accepted registration commits after closeAt | Closing waits and final snapshot includes it | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-092 |
| AT-37 | Cancellation holds shared term lock while closing starts | Final snapshot reflects cancellation outcome | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-092 |
| AT-38 | Open with missing expected section snapshot | 409 TERM_NOT_READY | S1 · TermOpenIT, CatalogAdminIT, EnrollmentInboxIT; S4 Academic regression | R · T-091 |
| AT-39 | Modify capacity after section publication | 409 IMMUTABLE_RESOURCE | S1 · TermOpenIT, CatalogAdminIT, EnrollmentInboxIT; S4 Academic regression | R · T-091 |
| AT-40 | Concurrent repeated open or close commands | One lifecycle transition and one corresponding event | S1 · TermOpenIT, CatalogAdminIT, EnrollmentInboxIT; S4 Academic regression | R · T-091 |
| AT-41 | Adjacent schedule slots | No schedule conflict | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-42 | Schedule overlap by one minute | 409 SCHEDULE_CONFLICT | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-43 | One of several weekly slots overlaps | 409 SCHEDULE_CONFLICT | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-44 | Re-register after cancellation | New registrationId; pairVersion increases | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-091 |
| AT-45 | Eligibility expires while waiting for lock | No registration; 503 ELIGIBILITY_EXPIRED | S1 T-029–035/038/042 · RegistrationIT, IdempotencyIT, EnrollmentInboxIT, TermOpenIT, CoreAcceptanceIT theo oracle | R · T-092 |
| AT-46 | Inject deadlock or lock timeout | Transaction rollback; bounded retry | S1 T-038/042 · EnrollmentInboxIT và fault/rollback trace | R · T-092 |
| AT-47 | Outbox insertion fails after counter update | Complete rollback | S1 T-038/042 · EnrollmentInboxIT và fault/rollback trace | R · T-092 |

## SDD §31.4 · Billing và Payment

| AT | Scenario SDD | Oracle SDD | Evidence trước S5 | Trạng thái S5 và task |
|---|---|---|---|---|
| AT-48 | Finalization requested before term CLOSED | 409 TERM_NOT_CLOSED | S2 · BillingAcceptanceIT, BillingFinalizationRequestIT | R · T-091 |
| AT-49 | Create event arrives after invoice ISSUED | Invoice remains unchanged | S2 · BillingIssuanceIT, BillingAcceptanceIT | R · T-092 |
| AT-50 | Cancel event arrives after invoice PAID | Invoice and payment remain unchanged | S2 · BillingPaymentIT | R · T-092 |
| AT-51 | Draft and authoritative snapshot have equal totals but different registration IDs | Exact mismatch detected; authoritative lines used | S2 · BillingIssuanceIT, BillingAcceptanceIT | R · T-091 |
| AT-52 | Finalization crashes after processing part of student set | Resume unfinished students; no duplicated issuance | S2 · BillingFinalizationRecoveryIT | R · T-092 |
| AT-53 | Two admins request finalization concurrently | One run per closureId | S2 · BillingFinalizationRequestIT | R · T-091 |
| AT-54 | Two finance admins pay same invoice with distinct keys | One payment; one PaymentRecorded event | S2 · BillingPaymentIT | R · T-091 |
| AT-55 | Payment commits but response is lost | Same-key retry returns original paymentId | S2 · BillingPaymentIT | R · T-092 |
| AT-56 | Change frozen fee policy | 409 IMMUTABLE_RESOURCE | S1/S2 · FeePolicyIT; S4 Finance read regression | R · T-091 |
| AT-57 | Student cancels all courses | Existing empty DRAFT becomes VOID; no payable invoice | S2 · BillingIssuanceIT, BillingAcceptanceIT | R · T-091 |
| AT-58 | Client submits payment amount | 400 INVALID_REQUEST | S2 · BillingPaymentIT | R · T-091 |
| AT-59 | Pay overdue ISSUED invoice | Payment succeeds; overdue alert resolves | S2 BillingAcceptanceIT, BillingPaymentIT + S4 OverduePaymentIT, WebFinanceBrowserIT | R · T-091 |
| AT-60 | Enrollment event processing races with invoice finalization | Issued invoice matches authoritative snapshot | S2 · BillingInputFreezeIT, BillingIssuanceIT | R · T-092 |

## SDD §31.5 · Messaging

| AT | Scenario SDD | Oracle SDD | Evidence trước S5 | Trạng thái S5 và task |
|---|---|---|---|---|
| AT-61 | Publish with no matching queue | Outbox not PUBLISHED | S1 OutboxIT/RabbitTopologyIT + S2 BillingOutboxIT + S3 IntegrationOutboxIT | R · T-092 |
| AT-62 | Remove one required consumer binding | Topology validation detects failure and blocks affected publication | S1 OutboxIT/RabbitTopologyIT + S2 BillingOutboxIT + S3 IntegrationOutboxIT | R · T-092 |
| AT-63 | Unroutable publish receives positive confirm and mandatory return | Delivery not marked PUBLISHED | S1 OutboxIT/RabbitTopologyIT + S2 BillingOutboxIT + S3 IntegrationOutboxIT | R · T-092 |
| AT-64 | Publisher confirm timeout | Retry same eventId | S1/S2 outbox regression + S3 IntegrationOutboxIT#retriesUnchangedStatusEventAfterRealBrokerConfirmTimesOut | R · T-092 |
| AT-65 | Publisher crashes after claiming outbox rows | Lease expiry permits recovery | S0 RabbitTopologyIT + S1 CoreRecoveryIT + S2 BillingMessagingRecoveryIT + S3 IntegrationMessagingRecoveryIT; S4 Analytics persistence regression | R · T-092 |
| AT-66 | Consumer crashes before DB commit | Redelivery; no lost effect | S1/S2 inbox/recovery suites + S3 IntegrationInboxIT#redeliversOnBothSidesOfCommitAndKeepsOneEffect + S4 AnalyticsInboxIT | R · T-092 |
| AT-67 | Consumer crashes after commit before ACK | No duplicate local effect | S1/S2 inbox/recovery suites + S3 IntegrationInboxIT#redeliversOnBothSidesOfCommitAndKeepsOneEffect + S4 AnalyticsInboxIT | R · T-092 |
| AT-68 | Inbox insert succeeds but projection operation fails | Both roll back | S1 InboxIT, S2 BillingInboxIT, S3 IntegrationInboxIT/IntegrationDlqIT, S4 AnalyticsInboxIT/IntegrationProjectionIT | R · T-092 |
| AT-69 | Billing receives Cancel before Create | CANCELLED tombstone blocks stale Create | S2 · BillingDraftIT, BillingInboxIT | R · T-092 |
| AT-70 | Newer full-state event arrives before older event | Latest state preserved | S1/S2 inbox, S3 IntegrationInboxIT, S4 AnalyticsInboxIT/AcademicProjectionIT/IntegrationProjectionIT | R · T-092 |
| AT-71 | Duplicate eventId carries different payload | Quarantine; original state preserved | S1 InboxIT, S2 BillingInboxIT, S3 IntegrationInboxIT/IntegrationDlqIT, S4 AnalyticsInboxIT/IntegrationProjectionIT | R · T-092 |
| AT-72 | Unsupported schema or event version | Durable quarantine; no domain mutation | S1 InboxIT, S2 BillingInboxIT, S3 IntegrationInboxIT/IntegrationDlqIT, S4 AnalyticsInboxIT/IntegrationProjectionIT | R · T-092 |
| AT-73 | Consumer database unavailable | No premature ACK; bounded backoff | S1 InboxIT, S2 BillingInboxIT, S3 IntegrationInboxIT/IntegrationDlqIT, S4 AnalyticsInboxIT/IntegrationProjectionIT | R · T-092 |
| AT-74 | Dead-letter destination temporarily unavailable | Safe configured dead-letter processing retains recoverable message | S0/S3 RabbitTopologyIT/IntegrationDlqIT + S4 AnalyticsOperationsIT | R · T-092 |
| AT-75 | Concurrent processing for same aggregate | Atomic version check prevents regression | S1/S2 inbox, S3 IntegrationInboxIT, S4 AnalyticsInboxIT/AcademicProjectionIT/IntegrationProjectionIT | R · T-092 |
| AT-76 | RabbitMQ restarts using durable volumes | Pending persistent messages recover | S0 RabbitTopologyIT + S1 CoreRecoveryIT + S2 BillingMessagingRecoveryIT + S3 IntegrationMessagingRecoveryIT; S4 Analytics persistence regression | R · T-092 |

## SDD §31.6 · Integration

| AT | Scenario SDD | Oracle SDD | Evidence trước S5 | Trạng thái S5 và task |
|---|---|---|---|---|
| AT-77 | Moodle returns HTTP 200 with exception body | Task does not become SUCCESS | S3 · MoodleAdapterIT, MoodleMappingIT, MoodleRuntimeAcceptance; S4 System/API regression cho mapping | R · T-092 |
| AT-78 | Moodle returns valid JSON null | Mutation accepted; read-back determines success | S3 · MoodleAdapterIT, MoodleMappingIT, MoodleRuntimeAcceptance; S4 System/API regression cho mapping | R · T-092 |
| AT-79 | Moodle token invalid or expired | FAILED_NONRETRYABLE | S3 · MoodleAdapterIT, MoodleMappingIT, MoodleRuntimeAcceptance; S4 System/API regression cho mapping | R · T-092 |
| AT-80 | Moodle returns HTTP 429 | Retry policy honors valid Retry-After | S3 · MoodleAdapterIT, MoodleMappingIT, MoodleRuntimeAcceptance; S4 System/API regression cho mapping | R · T-092 |
| AT-81 | Moodle user or course missing | Mapping invalid; no false success | S3 · MoodleAdapterIT, MoodleMappingIT, MoodleRuntimeAcceptance; S4 System/API regression cho mapping | R · T-092 |
| AT-82 | Two internal entities map to same external identity | Unique constraint rejects conflict | S3 · MoodleAdapterIT, MoodleMappingIT, MoodleRuntimeAcceptance; S4 System/API regression cho mapping | R · T-091 |
| AT-83 | Cancel R1 arrives after re-enrollment R2 | Latest Moodle desired state remains ENROLLED | S3 · IntegrationInboxIT và MoodleRuntimeAcceptance#staleEventsAndCapabilityLossCannotChangeTheRealMoodleState | R · T-092 |
| AT-84 | Replay obsolete ENROL task including after historical SUCCESS | 409 STALE_INTEGRATION_TASK and no remote mutation. Task list retains historical SUCCESS, historical registration sync-status is SUPERSEDED, and obsolescence alone causes no target status update or event | S3 · IntegrationApiIT, IntegrationReconciliationIT; S4 System regression | R · T-092 |
| AT-85 | Camel crashes after successful remote mutation | Read-back recovery avoids incorrect duplicate effect | S3 · RestartPersistenceIT, IntegrationWorkerIT và MoodleRuntimeAcceptance#recoversAWorkerCrashAfterMoodleAppliedTheMutation | R · T-092 |
| AT-86 | Old worker responds after lease loss | Cannot overwrite latest local state | S3 · IntegrationWorkerIT, MoodleRuntimeAcceptance, MoodleReconciliationRuntimeAcceptance | R · T-092 |
| AT-87 | Old remote request executes after newer request | Reconciliation restores latest desired state after remote requests settle | S3 · IntegrationWorkerIT, MoodleRuntimeAcceptance, MoodleReconciliationRuntimeAcceptance | R · T-092 |
| AT-88 | Concurrent replay of same task | One active retry cycle; audit retained | S3 · IntegrationApiIT, IntegrationReconciliationIT; S4 System regression | R · T-092 |
| AT-89 | All six logical attempts in one cycle fail or the last committed debit is recovered after a crash | FAILED when read-back cannot verify success; exactly six durable debits, no seventh automatic mutation; component requests are counted once per logical execution | S3 · IntegrationWorkerIT, MoodleRuntimeAcceptance, MoodleReconciliationRuntimeAcceptance | R · T-092 |
| AT-90 | Circuit breaker rejects before execution or admits a HALF_OPEN task probe | OPEN rejection debits zero; admitted execution with available budget debits once before its first request, including at HALF_OPEN; no extra debit for component requests | S3 · IntegrationWorkerIT, MoodleRuntimeAcceptance, MoodleReconciliationRuntimeAcceptance | R · T-092 |
| AT-91 | SOAP request missing paidAt | Schema validation failure | S3 · SoapContractTest, AccountingSimulatorIT, AccountingAdapterIT; S4 root regression | R · T-091 |
| AT-92 | SOAP request uses incorrect namespace | Rejected | S3 · SoapContractTest, AccountingSimulatorIT, AccountingAdapterIT; S4 root regression | R · T-091 |
| AT-93 | Same paymentId with changed amount, including definitive Accounting read-back of a conflict after exhaustion | Simulator rejects inconsistent SubmitPayment with IDEMPOTENCY_CONFLICT. An authoritative, identity-verified read-back may move current FAILED to FAILED_NONRETRYABLE with fenced atomic status and incident audit. Preserve history, counters, ledger and PAID invoice. An incomplete or unavailable response cannot establish this transition. No new mutation or cycle. Replay requires verified correction and full authorization, idempotency and audit | S3 · AccountingSimulatorIT, AccountingAdapterIT, IntegrationReconciliationIT (C01) | R · T-092 |
| AT-94 | Same invoiceId with different paymentId | INVOICE_ALREADY_POSTED | S3 · SoapContractTest, AccountingSimulatorIT, AccountingAdapterIT; S4 root regression | R · T-092 |
| AT-95 | Legacy commits ledger then response is lost | Retry returns original acceptance reference | S3 · SoapContractTest, AccountingSimulatorIT, AccountingAdapterIT; S4 root regression | R · T-092 |
| AT-96 | SOAP response contains wrong paymentId | Not SUCCESS; integrity incident | S3 · SoapContractTest, AccountingSimulatorIT, AccountingAdapterIT; S4 root regression | R · T-092 |
| AT-97 | SOAP XML contains external entity | Rejected without external entity resolution | S3 · SoapContractTest, AccountingSimulatorIT, AccountingAdapterIT; S4 root regression | R · T-098 |

## SDD §31.7 · Security, Analytics và Operations

| AT | Scenario SDD | Oracle SDD | Evidence trước S5 | Trạng thái S5 và task |
|---|---|---|---|---|
| AT-98 | Valid JWT signature but incorrect audience | 401 | S0 KeycloakIT + S1 GatewaySecurityIT + S2 BillingOwnershipIT + S3 IntegrationGatewayIT + S4 AnalyticsGatewayIT | R · T-098 |
| AT-99 | Student token accesses internal API | Denied; 403 for valid authenticated token lacking internal authorization | S0 KeycloakIT + S1 GatewaySecurityIT + S2 BillingOwnershipIT + S3 IntegrationGatewayIT + S4 AnalyticsGatewayIT | R · T-098 |
| AT-100 | Registration body contains another student's studentId | 400 INVALID_REQUEST | S1 · RegistrationEndpointIT, GatewayIT; S4 WebStudentBrowserIT | R · T-098 |
| AT-101 | Student queries another student's integration status | 404 and no status disclosure, including before Integration ingests the corresponding event | S3 · IntegrationApiIT/IntegrationGatewayIT, gồm trước/sau ingestion theo D02; S4 Student regression | R · T-098 |
| AT-102 | Billing runtime DB user connects to Enrollment DB | Database access denied | S0/S1/S2/S3/S4 · DatabaseIsolationIT | R · T-098 |
| AT-103 | ACTIVE cohort student has zero registrations | LOW_CREDITS with activeCredits zero | S4 · CohortEvaluationIT, AcademicRuleTest, SnapshotProgressIT | R · T-091 |
| AT-104 | Invoice reaches dueAt without a new domain event | Scheduler creates overdue alert | S4 · OverduePaymentRuleTest, OverduePaymentIT, AnalyticsGatewayIT | R · T-091 |
| AT-105 | PaymentRecorded arrives before InvoiceIssued | Analytics remains PAID after stale issuance event | S4 · OverduePaymentRuleTest, OverduePaymentIT, AnalyticsGatewayIT | R · T-091 |
| AT-106 | Concurrent analytics scheduler evaluation | No duplicate alert | S4 · OverduePaymentRuleTest, OverduePaymentIT, AnalyticsGatewayIT | R · T-091 |
| AT-107 | Analytics required snapshot is incomplete or processing delayed | INCOMPLETE or STALE displayed | S4 · DashboardFreshnessTest, AnalyticsOperationsIT, AnalyticsQuorumObserverIT, AnalyticsGatewayIT và browser | R · T-092 |
| AT-108 | Mapping request contains arbitrary external URL | Rejected | S3 · IntegrationApiIT, OpenApiContractTest, MoodleMappingIT; S4 System regression | R · T-098 |
| AT-109 | Inspect application logs | No access tokens, passwords or Moodle tokens | S0/S1 GatewaySecurityIT + S3/S4 ComposeSmokeIT/RestartPersistenceIT và T-089 Gitleaks | R · T-098 |
| AT-110 | Restart Compose without deleting volumes | Persistent state retained | S0–S4 · FoundationSmokeIT, ComposeSmokeIT, RestartPersistenceIT, AnalyticsOperationsIT | R · T-092 |
| AT-111 | Restore coordinated backup and replay archived events | Reconciliation succeeds without duplicate ledger | Deferred ở S0 T-014, S1/S3 và S4 handover. S4 AnalyticsArchiveRecoveryIT chứng minh phần Analytics | V · T-093–095. [Batch D targeted PASS](../../logs/s5-batch-d/pinned-recovery-20261217T115007198Z/recovery-oracles.json) |
| AT-112 | Healthy workload with 50 concurrent registrations | p95 below two seconds | S1 T-042 và S4 T-089 · CoreAcceptanceIT#healthy50ConcurrentRegistrations | P · T-097 |
| AT-113 | Healthy asynchronous integration workload | At least 95 percent complete within 60 seconds | S3/S4 · MoodleRuntimeAcceptance#healthyCoreCommitsReachRealMoodleAndAccountingWithinTheS3Budget, 20/20 | P · T-097 |
| AT-114 | RabbitMQ or Moodle unavailable during valid registration | Core registration commits when required core dependencies remain healthy | S1 CoreRecoveryIT (broker) + S3 MoodleRuntimeAcceptance, RestartPersistenceIT; S4 T-089 fault evidence | R · T-092 |
| AT-115 | Enrollment database cannot commit | Error response; no false success | S1 · EnrollmentInboxIT, CoreAcceptanceIT và T-038/042 commit/retry evidence | R · T-092 |

## SDD §31.8 · Additional baseline consistency

| AT | Scenario SDD | Oracle SDD | Evidence trước S5 | Trạng thái S5 và task |
|---|---|---|---|---|
| AT-116 | Catalog crashes after Billing freezes policy | Preparation resumes using same frozen policy | S1 · PrepareWorkerIT, EnrollmentInboxIT theo preparation/recovery evidence | R · T-092 |
| AT-117 | Prepared manifest arrives before section snapshots | PREPARING until all expected snapshots exist | S1 · PrepareWorkerIT, EnrollmentInboxIT theo preparation/recovery evidence | R · T-092 |
| AT-118 | Section snapshots arrive before manifest | Stored safely; READY only after manifest verification | S1 · PrepareWorkerIT, EnrollmentInboxIT theo preparation/recovery evidence | R · T-092 |
| AT-119 | Same immutable section version arrives with different hash | Quarantine and block readiness | S1 · PrepareWorkerIT, EnrollmentInboxIT theo preparation/recovery evidence | R · T-092 |
| AT-120 | Admin attempts to add section after manifest lock | 409 IMMUTABLE_RESOURCE | S1 · CatalogAdminIT, TermOpenIT, EnrollmentInboxIT; S4 Academic regression | R · T-091 |
| AT-121 | Admin attempts early closing | 409 CLOSING_NOT_ALLOWED_YET | S1 · CatalogAdminIT, TermOpenIT, EnrollmentInboxIT; S4 Academic regression | R · T-091 |
| AT-122 | Term reaches closeAt without ever opening | CLOSED with empty final snapshot | S1 · CatalogAdminIT, TermOpenIT, EnrollmentInboxIT; S4 Academic regression | R · T-091 |
| AT-123 | Preparation completes after registration deadline | Term cannot OPEN; eligible for immediate close | S1 · CatalogAdminIT, TermOpenIT, EnrollmentInboxIT; S4 Academic regression | R · T-091 |
| AT-124 | Student becomes INACTIVE after valid eligibility decision | Accepted operation follows documented snapshot semantics | S1 · RegistrationIT, TermCloseIT, EnrollmentInboxIT theo eligibility/cancel evidence | R · T-092 |
| AT-125 | INACTIVE student cancels own ACTIVE registration before close | Cancellation succeeds | S1 · RegistrationIT, TermCloseIT, EnrollmentInboxIT theo eligibility/cancel evidence | R · T-091 |
| AT-126 | Already CANCELLED registration retried after closing | 204; no counter or event duplication | S1 · RegistrationIT, TermCloseIT, EnrollmentInboxIT theo eligibility/cancel evidence | R · T-092 |
| AT-127 | Finalize term with no registrations and no drafts | SUCCESS; no invoices | S2 · BillingFinalizationRecoveryIT | R · T-091 |
| AT-128 | Cancel-before-Create arrives after finalization of empty term | No new payable DRAFT or issued invoice | S2 · BillingFinalizationRecoveryIT | R · T-091 |
| AT-129 | Final snapshot cursor belongs to another closure | Rejected | Enrollment closure/cursor trong S1; S2 BillingSnapshotIT; S4 SnapshotProgressIT/CohortEvaluationIT | R · T-091 |
| AT-130 | Snapshot page contains duplicate registrationId with conflicting row | Finalization blocked | Enrollment closure/cursor trong S1; S2 BillingSnapshotIT; S4 SnapshotProgressIT/CohortEvaluationIT | R · T-092 |
| AT-131 | Snapshot download interrupted halfway | Resume from persisted cursor; no issuance before verification | Enrollment closure/cursor trong S1; S2 BillingSnapshotIT; S4 SnapshotProgressIT/CohortEvaluationIT | R · T-092 |
| AT-132 | Frozen fee policy absent during readiness evaluation | READY forbidden | S1 · PrepareWorkerIT, EnrollmentInboxIT theo readiness evidence | R · T-091 |
| AT-133 | Finance Admin and freeze operation race | One final frozen policy; no post-freeze modification | S1/S2 · FeePolicyIT; S4 Finance read regression | R · T-091 |
| AT-134 | Moodle mapping is edited after an ambiguous remote timeout | Modification rejected | S3 · MoodleAdapterIT, MoodleMappingIT, MoodleRuntimeAcceptance; S4 System/API regression cho mapping | R · T-092 |
| AT-135 | Moodle read-back lacks permission to see a target course | No false UNENROLLED confirmation | S3 · MoodleAdapterIT, MoodleMappingIT, MoodleRuntimeAcceptance; S4 System/API regression cho mapping | R · T-092 |
| AT-136 | Moodle drifts after SUCCESS | Verified drift on the latest version permits audited SUCCESS → PENDING and one new corrective cycle with prior attempts retained in history. Historical SUCCESS remains unchanged and cannot trigger a corrective cycle | S3 · MoodleReconciliationRuntimeAcceptance, IntegrationReconciliationIT (D01/C01/C02); S4 System/API regression | R · T-092 |
| AT-137 | Exhausted FAILED task still differs remotely | Read-only reconciliation preserves FAILED and counters; another mutation cycle requires authorized replay | S3 · MoodleReconciliationRuntimeAcceptance, IntegrationReconciliationIT (D01/C01/C02); S4 System/API regression | R · T-092 |
| AT-138 | Moodle or Accounting already matches the current FAILED task | Authoritative exact read-back permits fenced FAILED → SUCCESS, with atomic task, target status/version, status event and audit; no remote mutation, counter reset or retry cycle; reject stale claims and unverified results | S3 · MoodleReconciliationRuntimeAcceptance, IntegrationReconciliationIT (D01/C01/C02); S4 System/API regression | R · T-092 |
| AT-139 | Billing receives registration event before term-opened event | Durable processing recovers without losing registration projection | S2 · BillingInboxIT | R · T-092 |
| AT-140 | Term-closed event arrives before term-opened event | Lifecycle remains CLOSED | S1 EnrollmentInboxIT + S2 BillingInboxIT + S4 AcademicProjectionIT | R · T-092 |
| AT-141 | Older Integration status event arrives after latest SUCCESS | Analytics does not regress to old failure | S4 · IntegrationProjectionIT, AnalyticsGatewayIT, WebAnalyticsBrowserIT và analytics-fresh.spec.ts | R · T-092 |
| AT-142 | Alert evaluation occurs while cohort unavailable | INCOMPLETE; no fabricated cohort | S4 · CohortEvaluationIT, AcademicRuleTest, SnapshotProgressIT | R · T-092 |
| AT-143 | Student has exactly 12 credits | No LOW_CREDITS alert | S4 · CohortEvaluationIT, AcademicRuleTest, SnapshotProgressIT | R · T-091 |
| AT-144 | VOID invoice passes dueAt | No OVERDUE_PAYMENT alert | S2 BillingAcceptanceIT (VOID payable) + S4 OverduePaymentIT (alert) | R · T-091 |
| AT-145 | Oversized JSON command | HTTP 413; no mutation | S0/S1 GatewaySecurityIT + S2 BillingGatewayIT + S3/S4 Gateway/API regression | R · T-098 |
| AT-146 | Optimistic admin update uses stale ETag | HTTP 412 | S1 CatalogAdminIT/fee policy + S3 IntegrationGatewayIT/MoodleMappingIT + S4 role/browser regression | R · T-098 |
| AT-147 | Required If-Match missing | HTTP 428 | S1 CatalogAdminIT/fee policy + S3 IntegrationGatewayIT/MoodleMappingIT + S4 role/browser regression | R · T-098 |
| AT-148 | Queue binding removed after successful validation | Archive recovery restores missing consumer data | S1 CoreRecoveryIT + S2 BillingMessagingRecoveryIT + S3 CoreRecoveryIT#repairsIntegrationBindingAndReplaysTheOriginalEnrollmentArchive + S4 AnalyticsArchiveRecoveryIT | R · T-092 |
| AT-149 | Archived event is replayed with original eventId | No duplicate business effect | S1 CoreRecoveryIT + S2 BillingMessagingRecoveryIT + S3 CoreRecoveryIT#repairsIntegrationBindingAndReplaysTheOriginalEnrollmentArchive + S4 AnalyticsArchiveRecoveryIT | R · T-092 |
| AT-150 | Counter reconciliation detects discrepancy | Affected resource blocked; audit evidence retained | S1 T-037/042 · counter block, scheduler audit và rollback | R · T-092 |
| AT-151 | Legacy status response has POSTED but omits required ledger fields | Response rejected | S3 · SoapContractTest, AccountingSimulatorIT, AccountingAdapterIT; S4 root regression | R · T-092 |
| AT-152 | Existing legacy payment has same ID but different paidAt | IDEMPOTENCY_CONFLICT | S3 · SoapContractTest, AccountingSimulatorIT, AccountingAdapterIT; S4 root regression | R · T-092 |
| AT-153 | Mapping update races with first remote mutation | Mapping freeze prevents changed target identity | S3 · MoodleAdapterIT, MoodleMappingIT, MoodleRuntimeAcceptance; S4 System/API regression cho mapping | R · T-092 |
| AT-154 | Replay response is lost after commit | Same-key retry returns existing replay result | S3 · IntegrationApiIT, IntegrationReconciliationIT; S4 System regression | R · T-098 |
| AT-155 | Finalization resumes after previously issued invoice is already PAID | Invoice not modified or reissued | S2 · BillingPaymentIT, BillingFinalizationRecoveryIT | R · T-092 |
| AT-156 | One or more outbox claims remain expired after service restart | Rows reclaimed safely | S0 RabbitTopologyIT + S1 CoreRecoveryIT + S2 BillingMessagingRecoveryIT + S3 IntegrationMessagingRecoveryIT; S4 Analytics persistence regression | R · T-092 |
| AT-157 | Broker unavailable during core readiness check | Core APIs remain available when core dependencies are healthy | S1 CoreRecoveryIT + S2 BillingMessagingRecoveryIT; S3/S4 core availability regression | R · T-092 |
| AT-158 | Accounting unavailable while payment is recorded | Invoice remains PAID; sync status independent | S3 · AccountingAdapterIT#billingCommitsDuringActualOutageAndEsbPostsOnceAfterRestart, RestartPersistenceIT; S4 fault regression | R · T-092 |
| AT-159 | Invalid aggregate equal-version content | Quarantine; no projection overwrite | S1 InboxIT, S2 BillingInboxIT, S3 IntegrationInboxIT/IntegrationDlqIT, S4 AnalyticsInboxIT/IntegrationProjectionIT | R · T-092 |
| AT-160 | Restored database lacks a payment already posted remotely | Integrity incident; remote ledger not automatically deleted | Deferred ở S1, S3 và S4 handover. S3 đã xác minh SOAP read-back/idempotency khi local payment còn tồn tại | V · T-096. [Batch D targeted PASS](../../logs/s5-batch-d/pinned-recovery-20261217T115007198Z/recovery-oracles.json) |
## Phạm vi chưa đủ evidence và ngoài MVP

- S5 cần evidence trực tiếp cho full-system workload của AT-02/25/112/113. Batch B đã xác minh coordinated restore/replay/RPO/RTO của AT-111 và missing payment reconciliation của AT-160. Security review, integrity, reproducibility, fault coverage, demo và release gates là yêu cầu bổ sung của SDD §§27–34, được giao T-090–101.
- Các mục ngoài MVP theo SDD §§1.5, 34.4 gồm production HA/multi-node failover, multi-region/multi-tenant, bảo đảm zero data loss dưới permanent storage loss, real banking/payment/refund, automatic Moodle provisioning, AI/ML, quản trị điểm và tối ưu lịch. Giữ các negative assertions thực sự có trong §31, ví dụ immutable/no reopen, forbidden mapping changes và duplicate payment prevention.


## S5 Batch A verification

Batch A verified T-090–T-092. Inventory kiểm 160/160 oracle SDD. Hồi quy T-091 truy vết 55 AT và T-092 truy vết 84 AT. Kết quả gồm oracle, exact case, pha evidence và raw XML, với actual Moodle trên fixture S5 và Accounting simulator độc lập. [Inventory](../../logs/s5-batch-a/t090-at-inventory.csv) · [Functional và contract](../../logs/s5-batch-a/t091-oracle-results.csv) · [Fault và recovery](../../logs/s5-batch-a/t092-oracle-results.csv) · [Root XML](../../logs/s5-batch-a/20261215T085100666Z-15700/root-verify.summary.xml).

AT-111 và AT-160 giữ disposition Batch B. AT-02/25/112/113 giữ full-system workload ở T-097. Các AT giao T-098 và tổng hợp release T-101 giữ scope theo ma trận.

## S5 Batch B verification

AT-111 và AT-160 đạt Batch B trên baseline `82e5dbe`. Cùng kiểm tra trực tiếp trong `RecoveryCheckpointIT#capturesAnOwnerVerifiedCheckpointWithDurableAndPendingEvents`. Root exit 0 và không có failure/error/skip. [Raw JUnit](../../logs/s5-batch-b/20261216T021132746Z-16420/verify-src/tests/infrastructure/target/failsafe-reports/TEST-vn.sdu.infrastructure.RecoveryCheckpointIT.xml) · [Gate summary](../../logs/s5-batch-b/20261216T021132746Z-16420/final-gates.json).

- AT-111 khôi phục tám DB, broker và original events, đối chiếu năm archives, chín bindings và 124 receipts cùng fingerprints/heads. Analytics gốc 100 thành viên và dashboard FRESH. RPO 33,988 giây, RTO 281,011 giây, zero effect đã commit được biết bị thiếu. [Manifest](../../logs/s5-batch-b/20261216T021132746Z-16420/recovery-report/checkpoint-manifest.json) · [Số đo và đối chiếu](../../logs/s5-batch-b/20261216T021132746Z-16420/recovery-report/results.json).
- AT-160 phát hiện Billing A thiếu payment đã POSTED, lưu incident bền và khôi phục approved set B. Đúng một payment event và một Accounting ledger row với cùng payment ID và acceptance reference. [Incident](../../logs/s5-batch-b/20261216T021132746Z-16420/recovery-report/incident.json) · [Resolution](../../logs/s5-batch-b/20261216T021132746Z-16420/recovery-report/resolution.json).
