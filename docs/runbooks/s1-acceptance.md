# S1 Acceptance Gate

Batch 4B · 2026-12-04 · **S1 GO** · T-043 PASS.

Root `mvnw.cmd -B -ntp clean verify` kết thúc lúc 16:31:12 UTC+07:00, exit 0. Reactor 10/10, 286/286 test PASS từ 58 báo cáo với 0 failure, error hoặc skip. `S1GateTest.requiredEvidenceAndNoSkippedTests` 1/1 và guard báo cáo đạt. Compose S1 chạy cả bốn ứng dụng core qua HTTPS Gateway. Còn 0 blocker P0/P1. [Số đo k6 cuối batch](performance-s1.md)

## Hồ sơ nghiệm thu

Đã đối chiếu 42 mục T-001–T-042 với ô hoàn tất và mục PASS mới nhất của từng task. Root riêng của T-042 đạt 284/284, 0 failure, error hoặc skip. S1 dùng baseline SDD v2.0, ADR-01–10, NV-01–24, C-01–C-15 và các quyết định bổ sung đã được duyệt. Constitution 2.1.0 trùng byte với mirror. Batch 4B áp dụng các gate theo thứ tự được duyệt. [Hồ sơ từng task](task-evidence.md) · [ADR corrections](../adr/sdd-v2.0-corrections.md) · [ADR Fast-track](../adr/adr-fast-track-development.md)

| Hạng mục | Phạm vi và bằng chứng |
|---|---|
| Kiến trúc và quyền sở hữu | ADR-01–04, ADR-10. Reactor giữ 5 domain, Camel integration và từng database/role riêng. `DatabaseIsolationIT`, `ReferenceIdempotencyIT`, `StudentMigrationIT`, `CatalogMigrationIT`, `EnrollmentMigrationIT`, `FeePolicyIT`, `KeycloakIT` đối chiếu Flyway checksum và quyền runtime. Keycloak dùng Liquibase riêng theo ADR-04. |
| Contracts và version | Sáu OpenAPI canonical, schema và ref của bốn contract S1, 12 JSON Schema đúng tên, 11 event identity và AsyncAPI mapping, SOAP WSDL/XSD qua CXF. `ContractInventoryTest`, `OpenApiContractTest`, `EventContractTest`, `SoapContractTest`, `MoodleRestContractTest`, `VersionPolicyTest` và `PlatformCompatibilityTest`. |
| Security | PKCE S256, JWT thật, 401/403/404 theo lỗi, scope/audience nội bộ, ownership, không tin header identity, body và rate limits, log redaction. `KeycloakIT`, `GatewaySecurityIT`, `GatewayIT`, `StudentApiIT`, `FeePolicyIT`, `TermOpenIT` và S1 route inventory 19/19 của T-040. |
| Hạ tầng | `FoundationSmokeIT`, `ComposeSmokeIT`, `RestartPersistenceIT`, `RabbitTopologyIT` và `CoreRecoveryIT`. Dữ liệu PostgreSQL và message RabbitMQ tồn tại qua stop/up cùng volume. Profile `s1` dùng bốn ứng dụng core riêng trên mạng nội bộ sau Flyway và seed. |
| Lifecycle, giao dịch và concurrency | ADR-05–07, NV-01–07, NV-10–15, NV-17–20 và NV-24 theo phạm vi core. `PrepareWorkerIT`, `TermOpenIT`, `EnrollmentInboxIT` và `CoreAcceptanceIT` kiểm chứng manifest, lock ordering, decision clock, close barrier, snapshot, idempotency, counters, outbox/inbox và rollback. |
| Hiệu năng | Hai workload k6 OSS thật, 50 healthy và 100 last-seat riêng biệt. Lượt root T-042 đo p95 healthy 1.527,10 ms với 50/50 HTTP 201, 0 lỗi bất ngờ. Ca 100 có một 201 và 99 `SECTION_FULL`. Báo cáo giữ các lượt không đạt và kết quả rerun. [Hiệu năng S1](performance-s1.md) |
| Các cổng sprint sau | ADR-07 phần invoice, ADR-08 remote, ADR-09 Analytics và NV-08/09/16/21–23 downstream có cổng nghiệm thu riêng. WSDL/XSD và Moodle offline thuộc S0. Moodle thực thuộc S3. |

## Traceability AT-01–160

| AT | Trạng thái | Bằng chứng và phạm vi |
|---|---|---|
| AT-01–07, AT-09 | PASS | T-031–035, T-042. `RegistrationIT`, `IdempotencyIT`, `StudentClientIT`, `RegistrationEndpointIT` và `TermCloseIT`. |
| AT-08 | PARTIAL | PASS hủy trong Enrollment, giảm seat/credit đúng một lần, tombstone và sự kiện Cancel. Draft invoice reconciliation **DEFERRED TO S2**. |
| AT-10–11 | DEFERRED TO S2 | Finalization, issuance và payment. |
| AT-12 | PASS | T-026, T-041. Core commit khi broker dừng, outbox giữ được và publish lại cùng sự kiện. |
| AT-13 | PARTIAL | PASS core publisher crash, redelivery ổn định ID/payload, core local effect bất biến. Billing consumer **DEFERRED TO S2** và Camel consumer **DEFERRED TO S3**. |
| AT-14–21, AT-26 | DEFERRED TO S3 | Moodle, SOAP, desired state/tombstone, replay và phục hồi Camel. |
| AT-22–23 | PASS | T-017, T-034, T-036, T-040. Kiểm tra ownership, role và token ở endpoint S1. Các endpoint downstream chạy lại ở sprint sở hữu. |
| AT-24 | DEFERRED TO S4 | Analytics alerts. |
| AT-25, AT-112 | PASS | T-042. Cùng một workload 50 healthy theo SDD §29 với JWT, eligibility và ghi bền. Tải hệ thống đầy đủ chạy ở S5. |
| AT-27–47 | PASS | T-021, T-029–035, T-038, T-042. Race, retry, cửa sổ, barrier, schedule, stale eligibility và fault/rollback. |
| AT-48–55, AT-57–60 | DEFERRED TO S2 | Invoice, finalization, VOID và payment. Alert liên quan AT-59 thuộc S4. |
| AT-56 | PASS | T-022, `FeePolicyIT`. |
| AT-61–68, AT-70–76 | PASS | T-005, T-026–029, T-041. `OutboxIT`, `InboxIT`, `EnrollmentInboxIT`, `RabbitTopologyIT` và `CoreRecoveryIT`. |
| AT-69 | DEFERRED TO S2 | Billing cancellation tombstone. |
| AT-77–97, AT-101, AT-108 | DEFERRED TO S3 | Remote adapters, task reconciliation, bảo vệ mapping và ownership của integration. |
| AT-98–100, AT-102, AT-109–110 | PASS | T-004–008, T-017, T-040–041. JWT, input, DB isolation, redaction và persistence của Compose foundation. |
| AT-103–107 | DEFERRED TO S4 | Analytics cohort, alerts, ordering và freshness. |
| AT-111 | DEFERRED TO S5 | Coordinated backup/restore và replay toàn hệ thống. |
| AT-113 | DEFERRED TO S3/S5 | Hiệu năng đồng bộ bất đồng bộ thật, lặp lại ở cổng toàn hệ thống. |
| AT-114 | PARTIAL | PASS core commit khi RabbitMQ dừng ở T-041. Moodle outage **DEFERRED TO S3**. |
| AT-115–126, AT-129, AT-132–133 | PASS | T-022–024, T-027–029, T-033–036, T-038, T-042. Commit fault, prepare/recovery, close, eligibility snapshot, cancellation và final cursor. |
| AT-127–128, AT-130–131, AT-139, AT-155 | DEFERRED TO S2 | Billing projection và finalization. |
| AT-134–138, AT-151–154, AT-158 | DEFERRED TO S3 | Remote read-back, fencing, SOAP status/idempotency, replay và Accounting outage, với payment từ S2. |
| AT-140, AT-145–150, AT-156–157, AT-159 | PASS | T-019, T-026–030, T-037, T-040–041. Ordering, request guards, archive replay, integrity block, lease và readiness degradation. |
| AT-141–144 | DEFERRED TO S4 | Analytics ordering, incomplete, credit threshold và overdue alert. VOID của AT-144 thuộc S2. |
| AT-160 | DEFERRED TO S5 | Recovery đối chiếu ledger đã post, với adapter từ S3. |

## Audit và operational metrics

| Nguồn | Kết quả đã quan sát trong hồ sơ và suite |
|---|---|
| T-016 | Tạo/đổi trạng thái Student với trusted seed actor. History, outbox và audit cùng commit. Lỗi audit rollback local effect. |
| T-019–024 | Term/course/section create/patch, publish, finance PUT/freeze, prepare và worker outcome. Xác minh human/service/scheduler actor, correlation, resource, timestamp, reason, rejection sau rollback và rollback trên audit fault. Finance và Catalog có ca DB unavailable trả 503, log redacted. |
| T-030, T-033–035, T-037, T-040, T-042 | Open/close với human và service actor có cùng correlation, create/cancel/re-enroll, integrity block và fee-policy qua Gateway. Assert mutation, audit và outbox nguyên tử, reject audit đúng lý do, replay giữ một mutation audit, scheduler dùng trusted identity. |
| T-026 | `OutboxIT` quan sát pending ≥1, oldest age >0, confirm failure +1, mandatory return +1, expired lease 0 → 1 sau reclaim. |
| T-027 | `InboxIT` thấy duplicate +1, quarantine +2 và processing failure +1 trên delivery thực. PostgreSQL xác nhận rollback và RabbitMQ xác nhận redelivery/ACK. |
| T-033, T-037, T-038 | Registration accepted +1 trên commit, giữ nguyên qua replay, reject +1 theo lỗi. Integrity discrepancy +1 khi tạo block và 0 nếu audit rollback. Deadlock +1 và lock timeout +2 trong ca retry bị chặn bằng khóa thật. |
| T-041 | `CoreRecoveryIT` trong root T-042 ghi một event chưa publish có tuổi 60,147 giây, `ALERT`, depth `0 → 1 → 0` và messaging `DEGRADED` đồng thời core readiness `UP`. |
| T-042 | Enrollment và k6 ghi 50 request/0 lỗi HTTP ở ca healthy, 100 request/99 lỗi HTTP nghiệp vụ ở ca tranh ghế. Root T-042 đo tổng thời gian xử lý server 54,302578 và 144,787616 giây. PostgreSQL xác minh hiệu ứng đúng theo số 201. |

## Điều kiện bàn giao S2

S2 kế thừa frozen fee policy, sự kiện Enrollment, immutable closureId và API final snapshot có hash/count/cursor. Phạm vi S2 gồm Billing inbox/projection, cancellation tombstones, draft reconciliation, final snapshot loader, durable finalization, VOID, ISSUED, simulated payment và Billing outbox. Bổ sung toàn bộ các assertion Billing của AT-08 và AT-10–13. Sau quyết định GO phải có chỉ thị riêng của Project Owner để mở S2.
