# Tasks — S5 System Verification & Release

T-090–T-092 đã qua Batch A acceptance gate. T-093–T-096 đã qua Batch B acceptance gate. Batch C–D chờ chỉ thị thực thi riêng. Tham chiếu [spec](spec.md), [plan](plan.md), [AT matrix](acceptance-traceability.md) và [Fast-track ADR](../../docs/adr/adr-fast-track-development.md).

## Completion gate chung

- Bắt đầu batch bằng `git status --short` và đối chiếu phạm vi, task, approvals, contract, oracle, invariants và file dự định sửa. Chạy test-first (red khi applicable), targeted green, module suite và JUnit 5/Testcontainers với PostgreSQL/RabbitMQ thật cho từng task, kể cả docs/config. Dùng actual Keycloak, Moodle, simulator và Compose theo từng gate. Với web chạy `npm ci` và `npm run build`. Giữ Vitest/Playwright, Compose config `docker compose -f infra/compose/compose.yaml config --quiet` với env/profiles đã pin và actual smoke khi task yêu cầu. Không skip, không zero tests. Dùng full verify nếu không thể chứng minh targeted hợp lệ.
- Từng task ghi diff, lệnh/exit code, test count, raw reports, expected/actual oracle, AT/NV, env/seed, evidence locations, faults và phần còn mở tại `docs/runbooks/task-evidence.md`. Targeted pass khi chưa có root ghi `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Task kế tiếp chỉ nhận trạng thái này trong cùng batch khi không có explicit verified prerequisite.
- Codex chạy `.\mvnw.cmd -B -ntp clean verify` từ root cuối mỗi batch. Root chỉ được dùng chung khi bao phủ thay đổi và gate cần thiết. Verified checkpoint sớm khi task-specific/prerequisite/sprint gate yêu cầu, hoặc guard targeted không hỗ trợ. Tick từng task sau đủ AC, gate riêng và root. Dừng tại task khi fail/timeout/skip hoặc conflict, ghi blocker và chỉ chạy tiếp sau khi xử lý và kiểm lại. Kết batch báo kết quả và dừng chờ chỉ thị riêng.
- Phạm vi file bên dưới là điểm vào xác minh và đầu ra dự kiến cho implementation, đặt ngoài production code mặc định. Gap production hoặc normative conflict áp dụng stop rule của AGENTS.md §1. Các task S5 không nới oracle, không thay contracts/dependencies và không thêm state/API.

## Batch A — Verification foundation, acceptance và fault (T-090–T-092)

Điều kiện vào là T-089 verified, S0–S4 GO, S5-DEC-01 được đáp ứng và có chỉ thị Batch A. Gate cuối batch bao phủ T-090–092.

- [x] T-090 Chuẩn hóa fixture và evidence inventory trong `tests/infrastructure/`, `infra/` và `docs/runbooks/task-evidence.md` cho full stack S5. FR-S5-01/03/06/09, SC-S5-01/02/03.
  - **Prerequisite/fixture** · Dựa trên baseline S4 đã phê duyệt, chốt environment manifest, quyền backup/replay, đủ disk/CPU/RAM, pins, isolated volumes, TLS, Keycloak test principals, Moodle course/user/witness và simulator probe. Chốt run ID, synthetic seeds, workload mix và evidence namespace.
  - **AC và bắt buộc** · Link mỗi AT tới report/selector hoặc ghi evidence gap. Đối chiếu SHA/runtime version, render Compose config, chạy actual smoke/test harness thật và xác minh restricted network, fixture persistence/visibility và isolation. Xuất inventory, commands/exit, report IDs, host/config, input/output references và khoảng khác baseline.
  - **Khi lỗi** · Chặn regression nếu prerequisite/fixture không tương đương hoặc thiếu quyền/môi trường. Giữ thông tin chẩn đoán đã redact.
- [x] T-091 [US1] Thực thi functional và contract regression theo AT matrix bằng `tests/infrastructure/`, suites của services, `contracts/` và evidence runbook. FR-S5-01/07/09, SC-S5-01/05.
  - **Prerequisite/fixture** · T-090. Dùng fixtures immutable term/closure, same-key retries, ACTIVE/CANCELLED histories, concurrency barriers, Billing/Analytics rules và ownership.
  - **AC và bắt buộc** · Mỗi AT thuộc task có test selector, kiểm DB/event/audit khi applicable và raw output. Verify NV-01–24 trong phạm vi suite, hợp đồng OpenAPI/async schema/WSDL/XSD và migration validate. Chạy exact race/counter/credit/clock, Billing snapshots/lines, alerts/freshness và Moodle/SOAP workflows theo matrix. Bổ sung verification test theo SDD nếu evidence/oracle còn thiếu. Giữ 12 schema, 11 event identities và correct refs. Ghi bảng oracle/expected/actual.
  - **Khi lỗi** · Ghi case ID, raw mismatch, scope không đạt và cause. Dừng nếu đòi correction ở baseline, contracts hoặc production ngoài task.
- [x] T-092 [US1] Thực thi fault/restart/redelivery suite theo [plan §1](plan.md#1-acceptance-và-fault-strategy), dùng `tests/infrastructure/` và `docs/runbooks/core-messaging-recovery.md`. FR-S5-01/02/04, SC-S5-01.
  - **Prerequisite/fixture** · T-091. Dùng barrier, real dependency process/volume, commit controls và pre/post-owned snapshots. Có evidence handoff cho fault riêng ở T-094–096.
  - **AC và bắt buộc** · Đối chiếu mọi branch đã liệt kê với accepted results và trực tiếp diễn tập thiếu proof hoặc khác scope, gồm dependency outages, confirm/claim/ACK ordering, recovery sau restart, DLX outage, read-back/retry/fence và core independence. Thu raw outcomes, before/after effects, publisher/inbox/dedup, audit, metrics và no partial mutation, kể cả mandatory failure oracle.
  - **Khi lỗi** · Khôi phục availability của lab, giữ failed evidence và chặn tiến độ đến khi kiểm lại đạt. Root cuối Batch A.

## Batch B — Recovery và payment incident (T-093–T-096)

Điều kiện vào là Batch A verified, chỉ thị Batch B, quyền dùng isolated recovery target và evidence store. Gate cuối batch bao phủ T-093–096.

- [x] T-093 [US2] Tạo coordinated checkpoint fixture và artifacts theo [plan §3](plan.md#3-at-111--coordinated-backup-restore-and-replay) trong `tests/infrastructure/` và `docs/runbooks/backup-restore.md`. FR-S5-03/04, SC-S5-03.
  - **Prerequisite/fixture** · Batch A verified. Legitimate core state, confirmed/backlogged messaging, verified external identities, PAID/POSTED, Analytics cohort có LOW_CREDITS, và checkpoint trước/sau payment cho T-096. Quiesce có xác nhận theo owner.
  - **AC và bắt buộc** · Backup DBs/Keycloak/broker, preserve archive and remote evidence, checksum validate từng artifact, có version/roles/topology/issuer/mapping, a durable message control, original cohort independent digest và UTC checkpoint cuts. Assert mutation blocked, in-flight accounted và backup có thể đọc bằng tools của bản đã pin. Audit cut và owner references.
  - **Khi lỗi** · Không công nhận checkpoint nếu transaction hay external outcome còn mơ hồ, thiếu checksum, quiesce proof hoặc scope. Bảo toàn lượt fault và lập lại checkpoint hợp lệ.
- [x] T-094 [US2] Khôi phục isolated checkpoint, replay original events khi thiếu delivery và diễn tập interruption trong `tests/infrastructure/` và `docs/runbooks/core-messaging-recovery.md`. FR-S5-02/03/04, SC-S5-01/03.
  - **Prerequisite/fixture** · T-093. Dùng checked manifest, owner credentials, DB/broker restore targets, Analytics fence script, planned missing binding/receipt và original-cohort-loss controls. Đo clock từ fault trước restore.
  - **AC và bắt buộc** · Kiểm schema/grants, real Keycloak subject mapping, broker volume durability và topology rebuild với archive, original ID/bytes/receipt/ACK, pending outbox reclaim, tombstones và no duplicate effect. Diễn tập manifest checksum sai, missing binding dù health UP, mất cohort proof và restart giữa restore/replay trước certify để chứng minh blocked, safe resume từ checkpoint và retained audit evidence.
  - **Khi lỗi** · Đóng mutation traffic, giữ Analytics fence/gap, phân loại và lưu recovery stage cuối đã xác minh, chỉ replay events được phép. Không tiếp tục trên checkpoint chưa kiểm được.
- [x] T-095 [US2] Chốt AT-111 reconciliation và recovery timing tại `tests/infrastructure/` và `docs/runbooks/backup-restore.md`. FR-S5-03/04/09, SC-S5-03.
  - **Prerequisite/fixture** · T-094. Dùng manifest độc lập và một Analytics capture cũ trong khi Student membership đã đổi. Có read-back thật Moodle/Accounting và hồ sơ Billing closure.
  - **AC và bắt buộc** · Verify Enrollment counters, exact closing snapshot, frozen fee/immutable invoice/payment, outstanding outbox/inbox, duplicate same-key effects, Moodle latest desired pair version, Accounting one ledger/ref, Analytics 5 archives/9 bindings/receipt/fingerprint/head/original cohort/LOW_CREDITS và fresh post-restore observation. Giữ failed proof case INCOMPLETE. Ghi expected/actual per owner, open/resume audit và observed RPO/RTO với boundaries, gap inventory và phase durations.
  - **Khi lỗi** · Không open traffic/certify nếu có gap, không đủ measurement hoặc evidence so lệch. Ghi incident và phân quyền owner xử lý.
- [x] T-096 [US2] Chạy AT-160 từ Billing checkpoint trước payment và simulator ledger đã POSTED trong `tests/infrastructure/` và `docs/runbooks/backup-restore.md`. FR-S5-02/05/07, SC-S5-04.
  - **Prerequisite/fixture** · T-095. Dùng A trước payment, bundle B có committed invoice PAID, original payment/audit/idempotency/event và SOAP status, simulator độc lập giữ B. Isolate affected mutation path.
  - **AC và bắt buộc** · Verify thiếu local payment tại A, remote POSTED có exact paymentId/invoiceId/amountVnd/paidAt/reference, durable immutable incident trail. So before/after ledger, không gọi submit/làm thay đổi invoice thủ công, không có duplicate payment/outbox/ledger. Nếu verified coordinated set B đủ proof, restore và verify PAID cùng stable original response/ID/ref. Link resolution giữ incident gốc. Incomplete read-back/audit không bền giữ chặn.
  - **Khi lỗi** · Ghi và giữ incident/fence. S5-DEC-04 nếu cần remediation scope khác. Unresolved integrity chặn release. Root cuối Batch B.

## Batch C — Performance, security và demo readiness (T-097–T-100)

Điều kiện vào là Batch B verified và chỉ thị Batch C. Gate cuối batch bao phủ T-097–100.

- [x] T-097 [US3] Chạy full-system benchmarks theo [plan §2](plan.md#2-full-system-concurrent-performance) bằng `tests/infrastructure/` hoặc workload mới trong `tests/performance/`. Lưu performance report ở `docs/runbooks/task-evidence.md`. FR-S5-06/09, SC-S5-02.
  - **Prerequisite/fixture** · Batch B verified, đủ pin/resources và fresh isolated dataset, warm-up riêng, all services cùng chạy và backgrounds có actual overlap, real Moodle/independent SOAP. Healthy, last-seat và fault windows riêng.
  - **AC và bắt buộc** · AT-25/112 p95 < 2.000 ms với 50 registration request, AT-02 1/99 và đúng DB/event effects, AT-113 >=95% durable SUCCESS dưới 60 giây từ core commit. Công bố mẫu reference 5/5/10 và toàn valid expected population, ledger/Moodle state checks. Giữ core regression, capture raw percentiles, request/task outcomes và logs môi trường, oracle và time-overlap.
  - **Khi lỗi** · Giữ raw failure, nguyên nhân và config. Phục hồi đúng fixture, sửa failure trong scope và kiểm lại. Không giảm concurrency, thay boundary hoặc đổi threshold.
- [x] T-098 [US4] Kiểm security, dependency và artifact integrity trong `tests/infrastructure/`, `apps/web/`, `infra/`, `.github/workflows/verify.yml` và evidence runbook. FR-S5-07/09, SC-S5-05.
  - **Prerequisite/fixture** · T-097. Dùng real Keycloak identities/lỗi auth, DB và broker roles thực, controlled audit/replay, release artifact/source inventory.
  - **AC và bắt buộc** · Negative/positive IAM, internal routes và network, DB cross-connect/DDL denial, logs/secret policy, archive/replay auth/audit và runtime exposure. Chứng minh HTTPS/CORS/SSRF/XXE đúng contract. Gitleaks pin, npm audit prod và full, inventories Java/image advisories, lockfile/config review, source/JAR hash/launcher/class equality, actual Compose smoke, npm ci/build/Vitest/Playwright và report guards. Ghi package/advisory severity, exposure, raw exit code, S5-DEC-03 nếu finding còn.
  - **Khi lỗi** · Dừng khi mandatory gate fail. Giữ nguyên lockfile và chờ phê duyệt nếu remediation đổi dependency/contract. Chuyển unresolved risk evidence để Owner quyết định trước T-101.
- [x] T-099 [US4] Reproduce deployment/bootstrap/seed và hoàn thiện operational procedures ở `infra/compose/compose.yaml`, `infra/moodle/` và `docs/runbooks/`. FR-S5-03/07/08, SC-S5-05.
  - **Prerequisite/fixture** · T-098 targeted scope đạt. Dùng candidate pin, project mới, môi trường/tài khoản demo và manifests đã kiểm. Advisory disposition là điều kiện trước release, mọi security gate fail vẫn chặn batch.
  - **AC và bắt buộc** · Deploy lại bằng documented sequence, migrations/realm/init/seed trong đúng roles, pinned versions, Compose config và real smoke UTC, bootstrap lặp idempotent, restart giữ volumes, health/degraded checks và operator troubleshooting cho DB/broker/Moodle/SOAP/Analytics. Cập nhật runbooks theo evidence AT-111/160 và permissions, ghi actual receipts và resource settings.
  - **Khi lỗi** · Dừng chứng nhận reproducibility nếu cần vọc state thủ công, thiếu seed hoặc config drift. Re-run từ fixture sạch được cấp quyền.
- [x] T-100 [US4] Hoàn thiện demo scripts và recordings và liên kết vào `docs/runbooks/s5-acceptance.md`. FR-S5-08/09, SC-S5-05.
  - **Prerequisite/fixture** · T-099. Dùng isolated demo, synthetic users bốn roles, browser suites, provenance của candidate và protected evidence storage.
  - **AC và bắt buộc** · Chạy Student registration/cancel/invoice + real sync, Academic publish/prepare/close, Finance finalization/payment + SOAP ledger, System health/audit/reconcile. Chụp evidence và recordings đã redact theo SDD §32, label phase/versions/known limitations, verify tính tái lập/khả năng đọc và nonzero browser/smoke reports.
  - **Khi lỗi** · Không phát hành artifacts lộ secret/PII hoặc ẩn failed step. Tạo lại evidence từ fixture đúng và giữ issue log. Root cuối Batch C.

## Batch D — S5 acceptance và release gate (T-101)

Điều kiện vào là T-090–100 full PASS, Batch C verified, chỉ thị Batch D và các quyết định release áp dụng đã có hồ sơ.

- [x] T-101 [US4] Chốt S5 full-system acceptance và release report tại `docs/runbooks/s5-acceptance.md`, `docs/runbooks/task-evidence.md` và suites gate trong `tests/infrastructure/`. FR-S5-01–09, SC-S5-01–05.
  - **Prerequisite/fixture** · Toàn bộ predecessors verified, recovery/AT-160 incident đã xử lý, applicable advisory disposition, cùng release candidate và candidate evidence manifest.
  - **AC và bắt buộc** · Chạy root clean verify riêng của release, mọi regression guard và applicable AT trên candidate, mandatory real infrastructure/Compose/frontend/Gitleaks/integrity. Aggregate bằng chứng trực tiếp tải full-system và restore. Chỉ tham chiếu run S5 trước nếu source/config/fixture phù hợp và gate cho phép. Verify AT 160/160 mapped, NV-01–24, mandatory requirements, contract/migration, security, performance, recovery, reproducible deployment, demo scripts/recordings. Kiểm tra đã đóng mọi P0/P1 và integrity incidents, ghi deviations, limitations và release decision. Ghi commands, exit, counts và raw artifact refs.
  - **Khi lỗi** · S5 acceptance/release NO-GO nếu gate, evidence hoặc quyền còn thiếu. Chỉ tick khi gate thực sự đạt. STOP sau báo cáo, release/publish theo ủy quyền riêng.

## Dependencies & Execution Order

| Batch | Dependency chain | Điểm dừng |
|---|---|---|
| A | S4 GO + chỉ thị A → T-090 → T-091 → T-092 | Root A và verified T-090–092. |
| B | A verified + chỉ thị B → T-093 → T-094 → T-095 → T-096 | Root B và verified T-093–096. |
| C | B verified + chỉ thị C → T-097 → T-098 → T-099 → T-100 | Root C và verified T-097–100. |
| D | C verified + chỉ thị D + applicable dispositions → T-101 | Root và release gate. STOP. |

Mũi tên trong cùng batch cho phép targeted PASS đúng quy định. Mọi dependency ngoài batch yêu cầu verified completion. T-101 còn cần đủ tất cả predecessor PASS. Không chạy task song song theo AGENTS.md §5.

## Implementation Strategy

Tích lũy evidence theo từng scope từ functional/fault đến restore, tải, security/demo và gate. Full verification theo batch giữ chi phí thấp trong các task cho phép targeted. S5 chỉ đạt kết quả release khi đủ cả bốn batch và toàn bộ MVP scope.
