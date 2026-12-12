# Tasks — S4 Analytics và Frontend

**Trạng thái** · S4 Planning GO. T-075 chờ chỉ thị thực thi riêng. 15 task T-075–T-089, 7 Fast-track batch. Tất cả checkbox chưa hoàn thành. [Spec](spec.md) · [Plan và quyết định đã phê duyệt](plan.md#quyết-định-đã-phê-duyệt-và-điều-kiện-xác-minh)

## Execution và checkpoint

- Chạy tuần tự. Mỗi batch cần chỉ thị Project Owner riêng và batch trước đã fully verified. T-075 yêu cầu T-074/S3 GO, S4-D01 và chỉ thị riêng của Project Owner. Áp quyết định S4 tại từng task. Dừng tại task blocked và báo ID/nguồn/evidence.
- Mọi task áp workflow test-first, targeted, module suite và JUnit 5/Testcontainers với PostgreSQL/RabbitMQ thật. Kèm contract checks, thực tế Compose smoke, npm ci/build, Playwright và role tests khi scope yêu cầu. Full verification nếu guard không hỗ trợ targeted hợp lệ. Số test phải dương ở suite bắt buộc, zero failure/error/skip.
- Ghi evidence riêng cho từng task. Sau targeted PASS ghi `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`; chỉ dùng trạng thái này cho dependency trong cùng batch đã được chỉ thị. Tick sau root thành công và đủ AC. Root `.\mvnw.cmd -B -ntp clean verify` vào cuối mỗi batch hoặc sớm hơn khi gate yêu cầu, giữ các guard hiện hữu.
- Tại checkpoint, Codex chuẩn bị manual PowerShell dựa trên `infra/verify-s3-batch-7.ps1` và source snapshot. Project Owner chạy. Codex xác minh evidence bằng model nhẹ, Low effort, trước khi báo PASS. [Plan workflow](plan.md#fast-track-verification-và-manual-checkpoint)
- Các tên suite dưới đây là đích dự kiến, không phải evidence đã chạy. Với Playwright, dùng fixture và tài khoản đúng vai trò, trace/video có redaction, browsers pinned và report failure/skip theo gate.

## Batch 1 — Analytics DB, Inbox và projection đăng ký

Prerequisite T-074/S3 GO, S4-D01 đã duyệt. Root checkpoint phủ T-075–077.

- [x] T-075 [US8] Kích hoạt runtime Analytics dưới `services/analytics/pom.xml`, `services/analytics/src/main/resources/db/migration/` và wiring bootstrap tương ứng. Tạo cấu trúc local theo §§10.8/10.12 và S4-D01 được duyệt, seed ba rule v1. `AnalyticsSchemaIT`, `DatabaseIsolationIT`, `FoundationSmokeIT` chứng minh Flyway validate, runtime least privilege, không DDL/cross-DB, local constraints và restart schema. Xác minh runtime thực với PostgreSQL/RabbitMQ đã khóa phiên bản. FR-S4-01/09, SC-S4-04.
- [x] T-076 [US8] Tạo consumer, transactional Inbox và quarantine dưới `services/analytics/src/main/java/vn/sdu/analytics/adapters/messaging/` và `adapters/persistence/`, dùng canonical registry. `AnalyticsInboxIT` xác minh 9 bindings, manual ACK, receipt/version locking, canonical fingerprints, duplicate/conflict ở head và version đã biết cũ, durable quarantine, DB/DLQ outage và hai cửa crash. Gate dùng producer/event hợp lệ và local effect thật xuyên một transaction. Sau T-075. FR-S4-02/09, SC-S4-01.
- [x] T-077 [US1] Materialize Student, Section, Term Open/Close, Registration Create/Cancel dưới `services/analytics/src/main/java/vn/sdu/analytics/`, gồm closure evidence/wakeup cùng Inbox. `AcademicProjectionIT` kiểm immutable snapshot, Cancel trước Create, registration ID độc lập, CLOSED trước OPEN, projection khi lifecycle đến muộn và receipt/effect rollback. Assert latest head, tombstone, durable closure count/hash và không double-count. Sau T-076. FR-S4-02/03, SC-S4-01.

## Batch 2 — Snapshot, cohort và ba rule

Prerequisite Batch 1 root PASS. Root checkpoint phủ T-078–080.

- [ ] T-078 [US1] Hoàn thành durable final snapshot, cohort capture và LOW_CREDITS tại `services/analytics/src/main/java/vn/sdu/analytics/{application,domain,adapters}/`. `CohortEvaluationIT` và rule unit suite kiểm scope/real provider, invalid cursor, duplicate/conflicting rows, count/hash, empty, lỗi giữa pages, restart trước/sau VERIFIED, stale claim không thể ghi staging/cursor/VERIFIED và staging không vào thống kê đóng kỳ, concurrent capture, Student outage, time-of-capture và threshold 0/11/12. Assert cohort immutable, one alert per key, không fabricate. Tái đánh giá correction chỉ với evidence/approval hiện hành. FR-S4-03/04/07, SC-S4-02.
- [ ] T-079 [US2] Invoice/payment projection và OVERDUE_PAYMENT event + scheduler tại `services/analytics/src/main/java/vn/sdu/analytics/{application,domain,adapters}/`. `OverduePaymentIT` và unit suite kiểm ISSUED trước/tại dueAt, đến hạn không có event, PAID resolve với retained evidence, stale Issued sau PAID, VOID/DRAFT absent, concurrent scheduler và payment race, one alert/key và contract-safe VND. Sau T-078. FR-S4-02/05/07, SC-S4-01/02.
- [ ] T-080 [US3] Consume latest Integration target và INTEGRATION_FAILURE tại `services/analytics/src/main/java/vn/sdu/analytics/{application,domain,adapters}/`. `IntegrationProjectionIT` qua RabbitMQ thật kiểm statusVersion bằng aggregateVersion, different desired versions, re-enrollment cùng logical key, failure severity theo S4-D02, SUCCESS/obsolescence resolve và reopen nếu latest failure tái xuất hiện. AT-141 inject stale failure có eventId mới đi sau latest SUCCESS, assert receipt IGNORED_STALE, head/statusVersion và alert RESOLVED không đổi. Sau T-079, yêu cầu S4-D02. FR-S4-02/06/07, SC-S4-01/02.

## Batch 3 — Analytics API và vận hành

Prerequisite Batch 2 root PASS. Root checkpoint phủ T-081–082.

- [ ] T-081 [US1] Đưa Dashboard và Alerts lên public contract tại `services/analytics/src/main/java/vn/sdu/analytics/{api,security,application}/` và `apps/gateway/src/main/`. `AnalyticsApiIT` và `AnalyticsGatewayIT` kiểm Keycloak thật, 401/403, role sections/rules, filter trước count/pagination, determinism, discriminated evidence, term isolation, complete/quiet/stale/incomplete và recovery, numeric bounds theo S4-D03/04/08. AT-141 cross-check dashboard latest SUCCESS, failedTasks và alert list không regress. Yêu cầu S4-D03, S4-D04, S4-D08. FR-S4-07/08, SC-S4-01/02.
- [ ] T-082 [US8] Wire Analytics runtime và observability trong `infra/{compose,sql,keycloak,rabbitmq}/`, `services/analytics/src/main/resources/`, `tests/infrastructure/`, runbook liên quan. Kiểm actual Compose startup với Flyway + runtime credentials, private service endpoints, degradation/metrics, restart volume/pending snapshot/evaluation/inbox/alert, topology verify và controlled archive recovery với inventory/cut, chín bindings, receipt và projection reconciliation có audit, persisted sample/gaps. Hoàn thiện evidence runtime, resources và risk của S4 browser harness, kiểm exact tool/browser pin và license trước khi setup ở T-083. Sau T-081. FR-S4-01/09/10, SC-S4-02/04.

## Batch 4 — Nền web và Student journey

Prerequisite Batch 3 root PASS. Root checkpoint phủ T-083–084.

- [ ] T-083 [US8] Tạo shell, router/role guards, Keycloak code+PKCE, typed API transport, common forms, layouts, UI states và web verification harness trong `apps/web/{src,package.json,package-lock.json}`, cùng browser/S4 CI wiring cần thiết. Unit/integration tests và Playwright real login, direct-route denial, expiration/re-login/logout, headers/error mapping, A11y keyboard/focus và mobile/desktop; test CORS/ETag browser nếu triển khai khác origin. Pin toolchain theo T-082. FR-S4-08/10/15, SC-S4-03.
- [ ] T-084 [US4] Student profile, terms/sections/availability, confirm/register/cancel, My Registrations, My Invoices và sync trong `apps/web/src/`. Unit/integration và Playwright verify ownership và business errors, duplicate/key reuse, response timeout, PENDING/SUPERSEDED/NOT_APPLICABLE/UNKNOWN, 404/503 distinct, empty/loading và mobile/desktop. Availability và command response đọc từ đúng authority. Sau T-083. FR-S4-08/10/11/15, SC-S4-03.

## Batch 5 — Quản trị Academic và Finance

Prerequisite Batch 4 root PASS. Root checkpoint phủ T-085–086.

- [ ] T-085 [US5] Hoàn thành và chạy targeted trước cho Catalog `GET /api/v1/admin/courses` và Gateway route trong `services/catalog/src/main/` và `apps/gateway/src/main/` theo S4-D05. Sau đó tạo Academic term/course/section management, publish, prepare/readiness, open/close trong `apps/web/src/`. Kiểm initial/edit/discovery flow theo S4-D05, If-Match, 412/428, immutable, scheduling/readiness authority, async prepare và expired window/error state. Playwright hành trình với Catalog/Enrollment và setup fee policy qua đường canonical. FR-S4-08/10/12/15, SC-S4-03. Yêu cầu S4-D05.
- [ ] T-086 [US6] Hoàn thành và chạy targeted trước cho Catalog term options và Billing public fee-policy GET, Gateway routes và role checks ở `services/catalog/src/main/`, `services/billing/src/main/` và `apps/gateway/src/main/`. Sau đó tạo Finance fee policy, finalization/status, invoice list, simulated payment confirmation và Accounting sync trong `apps/web/src/`. Kiểm term workflow theo S4-D06, policy sau reload theo S4-D09, browser đọc strong ETag qua Gateway và phân biệt 404/503, freeze/If-Match, verified finalization, status pending/success/fail, eligibility ISSUED, key reuse khi timeout, PAID và riêng sync; dùng backend authority cho tiền và invoice data. Playwright thực thi dịch vụ và UI hiển thị đúng số VND nguyên. Sau T-085. FR-S4-08/10/13/15, SC-S4-03. Yêu cầu S4-D06, S4-D09.

## Batch 6 — System Admin và Analytics UI

Prerequisite Batch 5 root PASS. Root checkpoint phủ T-087–088.

- [ ] T-087 [US7] Hoàn thành Integration audit GET và Gateway route trong `integrations/camel-esb/src/main/` và `apps/gateway/src/main/`. Chạy targeted provider và kiểm runbook trước nghiệm thu. Tạo Integration list/detail, mappings, replay/reconcile và dead-message metadata trong `apps/web/src/`. Kiểm filters, mutable/frozen mapping, conditional edits, scope/reason, stale replay, same-key retry, 202 accepted, polling persisted status, counters, outage và quyền direct route. Audit inspection theo S4-D07 qua API/runbook. Playwright qua Gateway/Integration, đo side effect ở application boundary và fixture đã nghiệm thu. FR-S4-08/10/14/15, SC-S4-03. Yêu cầu S4-D07.
- [ ] T-088 [US1] Tạo dùng chung dashboard và alert views cho Academic/Finance/System trong `apps/web/src/`, gồm role-specific metrics, evidence và OPEN/RESOLVED filters. Playwright với dữ liệu generated từ Messaging/Analytics thật xác minh term selection, authorization, pagination, all freshness and loading/error states, snapshotComplete/asOf, numeric representation và S4 AT-141 qua API. Cần T-086 root PASS cho term options và sau T-087, yêu cầu S4-D06 và S4-D08. FR-S4-07/08/10/12/13/14, SC-S4-02/03.

## Batch 7 — S4 Acceptance Gate

Prerequisite T-075–T-088 root PASS và tất cả quyết định ảnh hưởng đã được duyệt. Root checkpoint riêng cho T-089.

- [ ] T-089 [US8] Chạy gate S4 trong `tests/infrastructure/`, suites của `services/analytics/` và `apps/web/`, publish S4 acceptance/evidence vào `docs/runbooks/`. Kiểm bốn user journeys và auth, Analytics, sync/core independence, Go/No-Go, scope S5, contracts/migrations và nonzero reports. Root clean verify cộng web build và browser suites theo checkpoint. Kết thúc khi đủ evidence mỗi AT áp dụng, zero failure/error/skip, không có P0/P1 integrity hoặc normative blocker, báo GO/NO-GO rồi dừng. FR-S4-01–15, SC-S4-01–04.

## AT traceability và acceptance oracle

AT gốc theo [SDD §31](../../docs/sdd/SDD-v2.0.md#31-acceptance-test-specification). Các assertion mở rộng ghi là **phần S4**. T-089 xác minh coverage/evidence của các dòng bắt buộc. Hồ sơ S0–S3 cung cấp verified prerequisite của producer, service core và external adapters.

| AT hoặc S4 oracle | Tasks | Điều kiện → hành động → kết quả |
|---|---|---|
| AT-24, AT-103, AT-142, AT-143 | T-078/079/081/088 | CLOSED + verified snapshot + complete cohort → evaluate 0/11/12 → LOW_CREDITS chỉ 0/11 với exact evidence. Mất Student ở lần capture → INCOMPLETE và zero fabricated evaluation. Kiểm API/dashboard sau phục hồi. Kết hợp evidence quá hạn từ AT-104. |
| AT-59 phần resolve, AT-104, AT-105, AT-106, AT-144 | T-079/081/086 | Để invoice ISSUED chạm dueAt, không gửi event → scheduler tạo đúng một alert. PAID → resolve, giữ evidence. Payment trước Issued → vẫn PAID. Scheduler song song và payment race → một row và đúng latest. VOID/DRAFT sau dueAt → không alert, dùng fixture Billing hợp lệ hoặc không có event theo SDD. |
| AT-107 | T-081/082/088 | Required snapshot hoặc cohort thiếu → INCOMPLETE. Với baseline complete, tạo broker/dependency fault hoặc backlog đã xác định → STALE. Khi phục hồi, operational check xác nhận đủ dữ liệu và → FRESH. Một quiet term có operational check tốt vẫn FRESH. Dashboard và browser cùng trạng thái, với oracle S4-D04. |
| **AT-141** | **T-080/081/088** | Cùng Integration target: FAILED statusVersion N → SUCCESS N+1 → stale failure N (event ID mới và cùng data fingerprint). Inbox ghi IGNORED_STALE, projection giữ SUCCESS/N+1, alert RESOLVED giữ evidence và resolvedAt, API/dashboard không tăng failedTasks hoặc giảm version. Ca stale chưa từng thấy đi riêng, ca fingerprint khác là quarantine. |
| AT-70/75/140/159, phần Analytics | T-076/077/079/080 | Đảo delivery, concurrent writers và known version conflict. Full-state mới thắng; Closed giữ closure; tombstone giữ CANCELLED; receipt cũ không sửa local effect. Quarantine conflicting old/equal data. |
| AT-66–68, 71–74, 76, 148–149, phần Analytics | T-076/082 | Fault trước commit → rollback và redelivery, sau commit/trước ACK → không duplicate. Original eventId conflict và malformed → durable quarantine rồi mới ACK. PG hoặc quarantine unavailable → giữ delivery, backoff. Restart giữ queue; binding repair + archive replay khôi phục projection với bytes/IDs gốc và audit. |
| AT-129–131, oracle snapshot áp dụng tương đương cho Analytics | T-078 | Wrong closure cursor/conflicting page → không xác minh hoặc evaluate. Gián đoạn giữa trang → recover cùng closure theo storage design đã duyệt. Phần Billing finalization của các AT này dùng evidence S2. |
| AT-22/23/98–101 và 145–147, hồi quy tại biên S4 | T-081/083–087 | Gọi HTTP dưới JWT thật và truy cập browser route. Wrong owner → 404, token thiếu/sai/expired hay wrong audience → 401, sai role → 403 hoặc deny nội bộ theo contract. Kiểm body client identity sai, oversized payload, stale/missing If-Match trên operation áp dụng. Tập/page totals không leak. |
| AT-109/110, phần S4, và isolation §10 | T-075/082/089 | Query cross-DB/DDL bằng runtime credential → deny. Restart Compose giữ volumes → identity/projections/inbox/alerts/công việc pending giữ và resume. Scan log/artifacts khi fault, auth và retry → không token, password, Moodle secret hoặc protected payload. |
| S4-J1 · Student | T-083/084/089 | Keycloak login → profile → term/section/availability → confirm/register → My Registrations → sync → cancel → My Invoices. Kiểm các lỗi đăng ký có trong contract và timeout recovery, giữ core/sync độc lập. Dùng oracle UI liên quan AT-01/04–09/17/29/101; không tuyên bố lại concurrency/Moodle gate. |
| S4-J2 · Academic | T-085/088/089 | Login → manage draft term/course/section → publish/prepare → readiness → open/close → academic dashboard/alerts. Command outcomes tuân AT-38/39/120–123/146/147, unauthorized sections bị loại. |
| S4-J3 · Finance | T-086/088/089 | Login → fee config → finalization/progress → invoice list → confirmed simulated payment → Accounting status → financial dashboard/alerts. Assert paid immutable khi sync FAILED/UNKNOWN, no duplicate với original key. Gắn oracle UI AT-10/11/59/133/158; Accounting external gate dùng S3. |
| S4-J4 · System | T-087/088/089 | Login → inspect task/detail/mapping → safe replay hoặc reconcile → reread persisted outcome → dead-message metadata → integration dashboard. Gắn AT-21/108/134/136–138/153/154 cho phần nhìn thấy và action đã cho phép; verify stale refusal, audit và no raw payload. |
| S4-J5 · cross-role và responsive | T-083–089 | Desktop/mobile và keyboard, role routes/deep-links, expired sessions, loading/empty/error/unavailable, evidence/alerts và freshness. Controlled fault của sync read hiển thị UNKNOWN trong khi core đã commit vẫn ACTIVE/PAID. |
| S4-D01 và S4-D02 · durable evidence và severity | T-075–080/089 | Duplicate/concurrent/conflict không đổi receipt/fingerprint gốc. Compare known stale hash trước stale classification. Snapshot worker cũ bị fence và staging không xuất hiện trong metrics. Chỉ VERIFIED sau identity/count/hash. CRITICAL đúng bốn Accounting codes; còn lại WARNING kể cả null/unmapped. |
| S4-D03, S4-D04 và S4-D08 · metrics, freshness và exact totals | T-081/082/088/089 | Kiểm OPEN heads và CLOSED verified rows; issued=ISSUED+PAID; paid chỉ PAID; overdue đúng dueAt; latest logical target. Unobserved và bootstrap thiếu evidence là INCOMPLETE. Binding/archive gap chỉ đóng qua audit. So sánh giá trị string 9382499223688525 end-to-end với fixture hai invoice cùng kỳ và zero hợp lệ. AT-24/104/105/107/140/141/142/148/149. |
| S4-D05, S4-D06, S4-D07 và S4-D09 · provider contracts | T-085–087/089 | Course từ phiên khác với version/If-Match và 412/428. Finance thấy draft, System chỉ PREPARED, multi-role union trước count. Audit correlation tìm cả bản ghi không có task và không có raw reason/metadata. Fee policy GET sau reload có browser-readable strong ETag, phân biệt 404/503, freeze không bị thay đổi. AT-23/98/99/109/133/146/147/154. |
| S5 deferred bắt buộc | Sau S4 | AT-111 và AT-160, full-system concurrent performance, full acceptance/fault injection/security/release và coordinated restore theo §32. Regression root được giữ trong S4 khi gate hiện hành yêu cầu. |

**Thứ tự batch** · 1 → 2 → 3 → 4 → 5 → 6 → 7. Những flow dùng Analytics UI chạy sau backend. Stories về quản trị chia sẻ API/auth/validation/layout đã có. Mỗi batch cho một root checkpoint theo kế hoạch, thêm lượt khi task/gate riêng đòi hỏi. T-089 xác minh và bàn giao, không mở S5.

