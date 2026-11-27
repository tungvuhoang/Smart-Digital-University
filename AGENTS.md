# AGENTS.md — SDU Codex Execution Contract

Version: 2.0 | Scope: toàn bộ repository | Normative: MUST / MUST NOT

## 1. Authority and stop rules
- Đọc `docs/sdd/SDD-v2.0.md`, `.specify/memory/constitution.md`, `specs/s0-s1/spec.md`, `plan.md`, `tasks.md`, ADR và contracts liên quan trước mọi thay đổi. `specs/constitution.md` phải byte-identical với bản `.specify/memory/constitution.md`.
- SDD/constitution/contract là quy phạm; không có quyền tự giải quyết xung đột. Nếu thiếu file, chưa được duyệt một correction trong plan §1, hoặc contract/requirement bất nhất: DỪNG task bị ảnh hưởng, ghi ID, đường dẫn, điều khoản, bằng chứng và quyết định cần chủ dự án duyệt. Không sửa baseline để làm test pass.
- Không tự bổ sung API, domain event, service, rule, trạng thái hoặc dependency; không thay đổi nghiệp vụ, transaction boundary, schema hay test oracle ngoài task. Không dùng stub cho chức năng được tuyên bố hoàn tất; không TODO, fake success, nuốt exception hoặc bỏ qua failing test.

Phê duyệt C-01–C-15 và các quyết định đi kèm ngày 2026-11-26 được truy vết tại `docs/adr/sdd-v2.0-corrections.md`.

## 2. Repository and boundaries
- Đúng 5 domain services `services/student`, `services/catalog`, `services/enrollment`, `services/billing`, `services/analytics`; đúng 1 integration layer `integrations/camel-esb`. `apps/web`, `apps/gateway`, `external/legacy-accounting-soap` là supporting apps, không domain mới.
- Mỗi service sở hữu DB, migration, runtime account, transaction manager riêng. CẤM cross-DB SQL/JOIN/FK, FDW/dblink, shared persistence entity, đọc JDBC của service khác hoặc dùng postgres superuser trong app. Internal REST có service credential/audience/scope; events qua RabbitMQ. Integration/Analytics không sửa core.
- Không đưa mọi REST qua Camel. Không gọi Moodle/SOAP trong core transaction; lỗi remote/broker không rollback core đã commit. Không thêm Redis/Kafka/Kubernetes/2PC/Saga framework. Không thay Moodle thật bằng mock khi chạy AT real Moodle.

## 3. Non-negotiable correctness
- PostgreSQL READ COMMITTED + row locks. Registration lock order: idempotency claim → enrollment_terms FOR SHARE → student_term_state (INSERT ON CONFLICT DO NOTHING rồi FOR UPDATE) → seat_ledger FOR UPDATE → enrollment_pair_state FOR UPDATE → registration FOR UPDATE (nếu có). Cancel dùng cùng thứ tự, không lock registration trước. Đọc lại sau lock; không network trong write TX. Không Java synchronized/in-memory lock thay DB.
- Close giữ enrollment_terms FOR UPDATE, đợi writer kết thúc; clock_timestamp() sau đủ lock; [openAt, closeAt). Không NOW()/CURRENT_TIMESTAMP làm decision clock. Final snapshot/closureId bất biến; đóng sớm/reopen bị cấm. Published section/manifest/fee policy bất biến; READY chỉ khi đầy đủ.
- Eligibility ACTIVE snapshot, TTL 5s, timeout 2s; không suy diễn distributed commit-time guarantee. INACTIVE được cancel trước hạn. Counter và registration update cùng TX; partial unique active student-section và student-course-term; CHECK 0..capacity, 0..24. Cancellation lặp 204, không decrement lần hai; re-enroll ID mới, pairVersion tăng.
- Idempotency identity = issuer+subject+method+concrete path+key; canonical validated body hash. Kiểm tra successful retry trước Student calls; claim và response cùng TX với business effect. Concurrent claim chờ có giới hạn; mismatched hash 409, pending timeout 409, transient rollback không cache thành công. Never auto-retry ambiguous mutation with a new key.
- Outbox atomic với domain mutation; publisher claim lease/SKIP LOCKED, correlation token; only PUBLISHED after positive confirm AND no mandatory return; stable event ID/body; retry không mất event. Inbox + full-state version check + local effect + local outbox/task cùng TX, manual ACK sau commit. Stale ignore; equal version conflict / malformed quarantine; tombstones retained. No auto-ack; no blind replay; no exactly-once network claim.
- Integration desired version theo studentId:sectionId, không registrationId; external paymentId immutable. Retry worker không giữ DB transaction khi gọi network; claim fencing, read-back, bounded retry và safe replay. Invoice ISSUED/PAID bất biến; VOID terminal; payment only ISSUED; không refund.

- Idempotency lưu resource_id, canonical request_hash, original response_status/body/stable headers cùng local effect. Deferred constraint chặn commit claim thiếu resource_id hoặc response_status. Mandatory audit thành công cùng local TX với mutation. Audit insert lỗi rollback local effect. Business rejection được audit bằng TX riêng sau rollback nếu DB còn khả dụng. CorrelationId liên kết human actor ở Catalog với service/scheduler actor ở Enrollment.

## 4. Stack and coding conventions
- Java 21, Maven Wrapper, Spring Boot, Spring Cloud Gateway, Spring AMQP, PostgreSQL, Flyway, JPA (explicit SQL/JDBC cho lock), RabbitMQ durable quorum queues, Keycloak OAuth2/OIDC, Camel Spring Boot/CXF, React TypeScript Vite.
- S0 khóa exact version/digest + compatibility matrix; không `latest`, version ranges hoặc unpinned dependency. `hibernate.ddl-auto=validate`; Flyway migration immutable sau khi applied; sửa bằng migration mới. Không auto-create production schema.
- Flyway bắt buộc cho các DB ứng dụng SDU. Riêng `keycloak_db` dùng Liquibase tích hợp trong bản Keycloak đã khóa phiên bản, chạy khởi tạo/migration riêng bằng `keycloak_migration`. Runtime dùng strategy `validate` và `keycloak_runtime` chỉ có CONNECT, USAGE và DML cần thiết, không có ownership, DDL hoặc truy cập chéo DB. Quyết định tại `docs/adr/adr-04-keycloak-schema-migration.md`.
- DB snake_case; JSON camelCase; UUID, UTC TIMESTAMPTZ, VND BIGINT; checked arithmetic, timezone Asia/Ho_Chi_Minh cho weekly slots. Parameterized SQL, DTO riêng, validate unknown fields, error envelope thống nhất, no secrets/PII in logs.
- Tách API/application/domain/adapters/security; không shared JPA entity. Shared contract-generated DTO được phép. Test fixtures không bypass business constraints. Gateway không tự retry mutations; services tự verify JWT, ownership, scope.

## 5. Sequential execution protocol
1. Chỉ chạy S0 trước S1. Trong `specs/s0-s1/tasks.md`, chọn đúng task chưa hoàn thành đầu tiên có dependencies đã verified; không parallelize, không tự nhảy task. Nếu task tiếp theo bị blocked, dừng, không làm task sau để lách gate.
2. Trước edit: `git status --short`, đọc task, contract, invariant, test IDs; lập danh sách file dự định sửa. Không reset/stash/xóa thay đổi của người dùng. Không dùng destructive commands (`docker compose down -v`, `git reset --hard`, force push, drop database) nếu không có phê duyệt riêng.
3. Viết test oracle trước implementation; chạy red khi applicable, implement nhỏ nhất, chạy green. Với mỗi task chạy JUnit 5 + Testcontainers trên PostgreSQL/RabbitMQ thật (kể cả task docs/config: chạy smoke test suite đã bootstrap). T-001 là ngoại lệ bootstrap vật lý: tạo harness và chạy nó ngay trong T-001 trước khi tick; nếu Docker không chạy, T-001 BLOCKED. Không thay Testcontainers bằng H2/mock.
4. Windows PowerShell: từ root ` .\mvnw.cmd -B -ntp clean verify ` (bỏ khoảng trắng ngoài command). Maven Surefire chạy `*Test`, Failsafe chạy `*IT` ở integration-test/verify; fail nếu zero tests trong harness hoặc test bị skip. Chạy cả module suite liên quan và root verification; `npm ci`, `npm run build` cho thay đổi web. `docker compose -f infra/compose/compose.yaml config --quiet` cho thay đổi Compose; chạy actual smoke khi task yêu cầu. Không tick khi command fail/timeout/skip hoặc dependency chưa ready.
5. Ghi `docs/runbooks/task-evidence.md`: task ID, git diff summary, test commands, exit codes, counts, AT IDs, môi trường, lỗi còn lại. Không dựng số liệu. Chỉ đánh dấu `[x]` khi mọi AC và checks pass. Không commit/push nếu user chưa yêu cầu. Không tuyên bố S1 pass AT-08 billing assertion (S2) hoặc AT remote (S3).
6. Sau mỗi task trả báo cáo: task, changed files, commands, results, invariants verified, next task hoặc blocker. Không tự chạy sprint tiếp theo nếu chưa có gate và chỉ thị thực thi. Không sửa acceptance expected result để che lỗi.

## 6. Security and verification
- S0 xác minh chính xác 12 tên JSON Schema theo SDD §32, event identity, AsyncAPI references và semantics. S1 ghi evidence audit/metrics theo T-016–T-043 từ hành vi ứng dụng thực tế.
- OAuth2 code+PKCE, issuer/signature/exp/nbf/audience, service credentials scope; user token không được vào internal API. Ownership 404, wrong role 403, invalid token 401. Không tin client studentId/identity headers.
- Rabbit topology managed centrally; durable quorum + at-least-once DLX + reject-publish + explicit delivery-limit=20. Broker confirms không chứng minh fanout đầy đủ; archive và reconciliation bắt buộc. DB unavailable không ACK, backoff.
- Mọi new migration/contract phải validate; no production claims. S0/S1 gate phải xanh; các AT phần S2–S5 chưa thực thi ghi rõ deferred theo SDD, không mark pass.
