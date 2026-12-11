# S3 Acceptance Gate

T-074 · Baseline 351f70a · Constitution 2.3.0 · **S3 Acceptance Gate GO** · 2026-12-12. Nghiệm thu dùng Moodle 4.5.16 và standalone Accounting simulator với PostgreSQL riêng. [Tasks và AT matrix](../../specs/002-s3-camel-esb/tasks.md) · [SDD §§31–32](../sdd/SDD-v2.0.md) · [Task evidence](task-evidence.md)

P0/P1 đang mở: 0.

Normative blockers đang mở: 0.

## Traceability

PASS ghi phạm vi đã có bằng chứng. PARTIAL ghi phần kế thừa đã xác minh và phần cần kết quả mới. PENDING cần kết quả trực tiếp của T-074. S3 gate yêu cầu báo cáo có số ca lớn hơn 0 và zero failure/error/skip trong root sạch.

| AT | Trạng thái | Báo cáo bắt buộc / sprint | Oracle và phạm vi |
|---|---|---|---|
| AT-12, AT-157 | PASS | CoreRecoveryIT, BillingMessagingRecoveryIT | Core commit khi broker dừng. Outbox giữ event và phục hồi. Readiness core vẫn hoạt động. |
| AT-13 | PASS | CoreRecoveryIT#expiredOutboxAfterRestart, BillingMessagingRecoveryIT | T-074 chạy lại Enrollment chết sau confirm trước PUBLISHED, broker giao lại cùng ID/body và Camel chỉ tạo một task. Core và Billing dùng evidence S1/S2. |
| AT-14, AT-15 | PASS | MoodleRuntimeAcceptance#realEnrollmentCreationsAndCancellationSurviveTheMoodleOutage | T-074 xác nhận create và cancel từ core qua RabbitMQ/Camel trên Moodle 4.5.16. Hai task SUCCESS sau một logical attempt mỗi task, tương ứng active enrolment và xác nhận vắng mặt. |
| AT-16, AT-83 | PASS | IntegrationInboxIT, MoodleRuntimeAcceptance#staleEventsAndCapabilityLossCannotChangeTheRealMoodleState | Cancel trước Create giữ tombstone. Cancel R1 đến sau R2 giữ enrolment thật và pair version mới. |
| AT-17, AT-114 | PASS | MoodleRuntimeAcceptance#realEnrollmentCreationsAndCancellationSurviveTheMoodleOutage, RestartPersistenceIT, CoreRecoveryIT | Moodle web thực sự dừng trong lúc register. Core giữ ACTIVE và Moodle đạt SUCCESS sau phục hồi. Ca riêng dừng ESB, core commit CANCELLED, Moodle giữ enrolment đến khi ESB chạy lại và đồng bộ UNENROL. Phần broker dùng evidence S1/S2. |
| AT-18, AT-19, AT-158 | PASS | AccountingAdapterIT#billingCommitsDuringActualOutageAndEsbPostsOnceAfterRestart, RestartPersistenceIT | T-074 xác nhận JVM SOAP dừng thật, payment/audit/outbox commit, PAID và trạng thái retry độc lập. Restart cùng DB giữ một posting với reference gốc sau redelivery. Compose đã kiểm tra sync status qua Gateway ở T-073. |
| AT-20 | PASS | MoodleAdapterIT, AccountingAdapterIT, AccountingSimulatorIT | Thiếu mapping hoặc XML sai schema tạo lỗi quan sát được, không có SUCCESS. |
| AT-21, AT-84, AT-88, AT-154 | PASS | IntegrationApiIT, IntegrationReconciliationIT | SYSTEM_ADMIN replay sau khi sửa điều kiện, đúng một retry cycle có audit. Same-key giữ response. Stale 409, historical task SUCCESS và registration view SUPERSEDED. |
| AT-22, AT-23, AT-98, AT-99, AT-101, AT-108, AT-145, AT-146, AT-147 | PASS | IntegrationApiIT, IntegrationGatewayIT, KeycloakIT, OpenApiContractTest, MoodleMappingIT | Ownership 404, role/audience/scope, payload và URL bị chặn, body limit, ETag. Hai cửa sổ D02 và nhánh invoice trước/sau ingestion. |
| AT-26, AT-85, AT-86, AT-87, AT-89, AT-90 | PASS | IntegrationWorkerIT, MoodleRuntimeAcceptance#recoversAWorkerCrashAfterMoodleAppliedTheMutation, MoodleReconciliationRuntimeAcceptance#repairsActualMoodleWhenAnOldInFlightMutationExecutesAfterTheLatestReadBack, RestartPersistenceIT | Khôi phục lease, committed debit và read-back sau crash. Chặn completion cũ, sửa drift, giới hạn sáu debit, breaker OPEN/HALF_OPEN. |
| AT-61, AT-62, AT-63 | PASS | IntegrationOutboxIT, RabbitTopologyIT | Thiếu route/binding, mandatory return ngay cả khi confirm dương, publication giữ pending. |
| AT-64 | PASS | IntegrationOutboxIT#retriesUnchangedStatusEventAfterRealBrokerConfirmTimesOut | Relay giữ confirm thật từ RabbitMQ. ESB ghi CONFIRM_TIMEOUT rồi gửi lại cùng event ID và bytes khi đường truyền bình thường. |
| AT-65, AT-76, AT-156 | PASS | CoreRecoveryIT, IntegrationMessagingRecoveryIT, RestartPersistenceIT, RabbitTopologyIT | Worker chết trong claim, broker restart giữ bytes, claim hết hạn được thu hồi và retry. |
| AT-66, AT-67 | PASS | IntegrationInboxIT#redeliversOnBothSidesOfCommitAndKeepsOneEffect | Dừng ESB trước khi commit và sau commit khi ACK chưa đến broker. Redelivery giữ đúng một inbox, task và status outbox. |
| AT-68, AT-70, AT-71, AT-72, AT-73, AT-159 | PASS | IntegrationInboxIT, IntegrationDlqIT | Atomic rollback, không ACK khi DB mất quyền kết nối, full-state stale/equal/conflict, unsupported schema và durable quarantine. |
| AT-74 | PASS | RabbitTopologyIT, IntegrationDlqIT | Quorum DLX giữ message khi đích unavailable. Camel giữ metadata DLQ và định danh gốc. |
| AT-75 | PASS | IntegrationInboxIT#concurrentConsumersSerializePairVersions | Hai Camel consumers đồng thời chờ cùng khóa resource PostgreSQL cho Cancel R1 v2 và Create R2 v3. Version lớn nhất giữ ENROLLED. |
| AT-77, AT-78, AT-79, AT-80, AT-81, AT-82, AT-134, AT-135, AT-153 | PASS | MoodleAdapterIT, MoodleMappingIT, MoodleRuntimeAcceptance | HTTP 200 exception, JSON null/read-back, invalid token, Retry-After, user/course và uniqueness. Freeze qua timeout/race, xác minh visibility thật. |
| AT-91, AT-92, AT-93, AT-94, AT-95, AT-96, AT-97, AT-151, AT-152 | PASS | SoapContractTest, AccountingSimulatorIT, AccountingAdapterIT, IntegrationReconciliationIT | WSDL/XSD, namespace, parser an toàn, immutable payment/invoice/hash/paidAt, original reference sau response loss. C01 yêu cầu identity, definitive conflict, fence và atomic incident/status. Giữ PAID và counters. |
| AT-109, AT-110 | PASS | ComposeSmokeIT, RestartPersistenceIT | Kiểm tra log với JWT và secret runtime, private ports, cùng task/mapping/ledger sau Compose restart. |
| AT-113 | PASS | MoodleRuntimeAcceptance#healthyCoreCommitsReachRealMoodleAndAccountingWithinTheS3Budget | Root ghi 20/20 task hợp lệ SUCCESS trong 775–3.242 ms từ PostgreSQL core commit đến commit SUCCESS. Mẫu gồm 5 create, 5 cancel và 10 payments, không tiêm lỗi. Moodle, ESB và Accounting outage có ba kết quả riêng. |
| AT-136, AT-137, AT-138 | PASS | MoodleReconciliationRuntimeAcceptance, IntegrationReconciliationIT | Current SUCCESS drift, exhausted mismatch và exact read-only recovery. Lưu history/counters, fence và atomic event/audit. |
| AT-148, AT-149 | PASS | CoreRecoveryIT#repairsIntegrationBindingAndReplaysTheOriginalEnrollmentArchive | Repair binding của Camel và replay original ID/body hai lần, duy nhất một effect. |
| AT-141 | DEFERRED | S4 | Analytics consumer xử lý thứ tự IntegrationStatusChanged. |
| AT-111, AT-160 | DEFERRED | S5 | Coordinated restore và replay toàn hệ thống, Accounting discrepancy sau restore. Full-system concurrent performance thuộc release gate S5. |

AT-25/112 đo workload Enrollment healthy-50 với Moodle đang chạy. AT-113 đo workload đồng bộ của S3. Full-system concurrent performance giữ checkpoint S5. SC-S3-01–05 đạt theo các báo cáo root và phạm vi truy vết trên.

## Requirements và success criteria

| Story | Requirements | Success criteria và bằng chứng |
|---|---|---|
| US1 | FR-S3-01/02/03/08 | SC-S3-01 và SC-S3-04. AT-14–17/83/134–135/153, D02 trên kiểm thử status. |
| US2 | FR-S3-04/05/07/08/10 | SC-S3-02 và SC-S3-04. AT-18/19/91–97/151–152/158. PAID và ledger identity bất biến khi lỗi remote. |
| US3 | FR-S3-05/06/07/09 | SC-S3-03. Replay, audit, DLQ, archive, retry budget và D01/D03/C01/C02 qua IntegrationApiIT, IntegrationWorkerIT, IntegrationReconciliationIT và hai suite Moodle thật. |
| US4 | FR-S3-01/02/05/09/10 | SC-S3-03/04/05. PostgreSQL/RabbitMQ, auth, Compose, persistence/observability, degradation, AT-113 và root gate đạt. |

## Ranh giới, triển khai và vận hành

- Kiến trúc giữ năm domain service và Camel làm Integration. Student/Enrollment/Billing cung cấp ownership qua REST có service token. RabbitMQ vận chuyển enrollment lifecycle và payment. Camel ghi integration_db. Simulator sở hữu legacy_accounting_db. DatabaseIsolationIT xác minh runtime không CONNECT DB khác, không tự tạo schema/table và không có đặc quyền quản trị. IntegrationSchemaIT, AccountingSimulatorIT và KeycloakIT kiểm tra migration, runtime identity và scope. [Version matrix](version-matrix.md)
- OpenApiContractTest, EventContractTest, ContractInventoryTest, SoapContractTest và MoodleRestContractTest kiểm tra route, payload, schema, SOAP và read-back. IntegrationWorkerIT và các ca reconciliation kiểm tra khóa target trước task, lease/token/version và transition đã duyệt. IntegrationApiIT kiểm tra replay idempotency, atomic audit và D02/C02. [S3 decisions](../adr/sdd-v2.0-s3-camel-esb-decisions.md)
- T-073 xác minh Compose render và runtime, đường Moodle private, thứ tự bootstrap/health, secret injection, RabbitMQ durable volumes, log redaction, metrics inbox/outbox/queue, retry/lease/breaker, drift và latency. Snapshot ghi ESB 331,6 MiB / 896 MiB, simulator 199,3 MiB / 640 MiB, Accounting JDBC pool 4. CoreAcceptanceIT đạt healthy 50 p95 1.716,70 ms với Moodle đang chạy, last-seat 100 đúng một thành công và 99 SECTION_FULL. [T-073 evidence](task-evidence.md#t-073--s3-batch-6-pass--2026-12-11) · [Bootstrap](bootstrap.md) · [Moodle](moodle-bootstrap.md) · [Messaging recovery](core-messaging-recovery.md) · [Backup/restore](backup-restore.md)

## Kết quả manual root verification

Root kết thúc lúc 02:04:01 ngày 2026-12-12 (UTC+07:00). Checkpoint và Maven đều exit 0. Reactor 10/10 và 395/395 test đạt với 0 failure/error/skip. Đối chiếu đủ 94 XML gốc, S0/S1/S2/S3 gates và `require-smoke-test-results`. SHA-256 của 421 file khớp giữa working tree trước khi chốt hồ sơ, snapshot và hai manifest. Kiểm lại 108 class/resource của JAR ESB và 23 của JAR Accounting. Moodle verification đạt trước và sau root, hai volume được giữ nguyên. [Root log](../../logs/s3-batch-7/20261211T170513585Z-14344/root-verify.log) · [XML](../../logs/s3-batch-7/20261211T170513585Z-14344/root-verify.summary.xml) · [Manifest](../../logs/s3-batch-7/20261211T170513585Z-14344/source-manifest.csv) · [JAR](../../logs/s3-batch-7/20261211T170513585Z-14344/root-jar-integrity.log) · [Runtime](../../logs/s3-batch-7/20261211T170513585Z-14344/root-environment.log)

Healthy-50 ghi nhận 50/50 đăng ký thành công, round-trip p95 **1.710,90 ms**. Last-seat-100 ghi nhận đúng 1 thành công và 99 business rejections, round-trip p95 **1.857,75 ms**. Cả hai có 0 lỗi ngoài dự kiến và 0 PostgreSQL connection rejections. AT-113 đạt 20/20. Khi Accounting dừng, Billing vẫn PAID và ESB phục hồi SUCCESS với một ledger row. Khi Moodle dừng, core giữ ACTIVE. Khi ESB dừng, core giữ CANCELLED. Cả hai ca đều đồng bộ SUCCESS sau phục hồi. [Performance và fault evidence](../../logs/s3-batch-7/20261211T170513585Z-14344/root-performance.log)

**Handoff S4.** AT-141 thuộc Analytics S4. AT-111, AT-160 và full-system concurrent performance thuộc S5. S4 chờ chỉ thị thực thi riêng của Project Owner.

## Lệnh tái lập checkpoint

Chạy bằng PowerShell trên máy có Docker Desktop và JDK 21, với fixture Moodle đã nghiệm thu. Dùng nguyên workspace T-074 trong thời gian checkpoint chạy.

```powershell
Set-Location -LiteralPath 'D:\Project\sdu'
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\infra\verify-s3-batch-7.ps1
```

Mỗi lượt dùng một thư mục mới trong `logs/s3-batch-7/`. Checkpoint sao chép source hiện tại và dùng junction tới fixture Moodle, giữ secret tại vị trí hiện hữu. Trong snapshot, Maven Wrapper chạy `.\mvnw.cmd -B -ntp clean verify`. Checkpoint ghi evidence và xác minh Moodle hoạt động trở lại trong khối finally.

| File | Kiểm tra sau khi chạy |
|---|---|
| `checkpoint.exit.txt`, `root-verify.exit.txt`, `checkpoint-errors.log` (nếu có) | Hai exit code bằng 0. Kiểm tra lỗi checkpoint ngoài Maven nếu có. |
| `source-baseline.txt`, `source-manifest.csv`, `source-equivalence-final.csv` | HEAD, đường dẫn snapshot và SHA-256 khớp giữa từng cặp file trước và sau root. |
| `root-verify.log`, `root-verify.summary.xml`, `verify-src/**/target/*-reports/TEST-*.xml` | Reactor hoàn tất, S0/S1/S2/S3 và nonzero report guard đạt. Đối chiếu test count và zero failure/error/skip. Xem từng case bắt buộc trong matrix. |
| `root-jar-integrity.log` | Executable ESB và Accounting có Spring Boot launcher, start class đúng và SHA-256 của mỗi class/resource khớp với output build. |
| `root-performance.log`, `root-environment.log` | Đối chiếu từng latency và mẫu healthy AT-113, outcome của từng fault, healthy 50 và last-seat 100. Xác nhận Moodle web/DB hoạt động sau root và hai volume giữ nguyên. |

Quyết định GO áp dụng cho lượt root và phạm vi S3 được ghi ở trên. [Fast-track governance](../adr/adr-fast-track-development.md)
