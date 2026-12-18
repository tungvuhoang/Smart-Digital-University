# S5 — Báo cáo nghiệm thu và release readiness

## T-101 · S5 GO · 2026-12-18

Batch D đạt nghiệm thu MVP trên lab Docker single-node, HEAD `8c85550`. Root `.\mvnw.cmd -B -ntp -Dmaven.repo.local=D:/DevTools/Maven/repository clean verify` và checkpoint exit 0. Kết quả gồm 442 JUnit, 18 Vitest và 15 Playwright, zero failure/error/skip, 585/585 path nguồn và 8/8 executable JAR khớp SHA-256. Root sinh 15 recording demo trong thư mục giới hạn quyền. Đối chiếu đủ 160/160 AT và NV-01–24. [Root XML](../../logs/s5-batch-d/20261217T192333838Z-23004/root-verify.summary.xml) · [AT](../../logs/s5-batch-d/20261217T192333838Z-23004/release-at-evidence.csv) · [NV](../../logs/s5-batch-d/20261217T192333838Z-23004/release-nv-evidence.csv) · [JAR](../../logs/s5-batch-d/20261217T192333838Z-23004/root-jar-integrity.log)

| Gate | Kết quả |
|---|---|
| Tải full-system | Healthy-50 đạt 50/50, p95 1.260,84 ms và 70/70 durable SUCCESS dưới 60 giây. Last-seat đạt đúng 1 accepted, 99 `SECTION_FULL` và 21/21 durable SUCCESS dưới 60 giây. Cả hai đạt 14/14 overlap. Outage giữ registration ACTIVE, ghi `RETRYING` với `MOODLE_TIMEOUT` rồi đạt SUCCESS và xác nhận membership. [Số đo](../../logs/s5-batch-d/20261217T192333838Z-23004/verified-per-window.json) |
| Recovery và integrity | AT-111 xác minh 56 artifact, 124 archive receipt và zero known missing effects. RPO quan sát 30,084 giây và RTO 267,167 giây. AT-160 giữ same-key response và đúng một Accounting ledger row sau coordinated set B. [Recovery và incident resolution](../../logs/s5-batch-d/20261217T192333838Z-23004/recovery-report/results.json) |
| Bảo mật, triển khai và demo | Config Compose, smoke thật, contract/migration guards và kiểm quyền đạt. Gitleaks trên source và evidence đều exit 0. Các pin và 226 advisory disposition giữ hiệu lực, npm audit production/full ghi zero finding. Không còn P0/P1 hoặc integrity incident mở trong phạm vi nghiệm thu. [Triage](s5-security-triage.md#disposition-sau-phê-duyệt-mở-rộng) · [Gitleaks source](../../logs/s5-batch-d/20261217T192333838Z-23004/gitleaks-scan-source.exit.txt) · [Gitleaks evidence](../../logs/s5-batch-d/20261217T192333838Z-23004/gitleaks-scan-input.exit.txt) |

Quyết định GO áp dụng cho nghiệm thu S5 trong phạm vi SDD §34.3–34.4. Bước phát hành thuộc quyết định riêng của Project Owner theo S5-DEC-05. [Hồ sơ T-101](task-evidence.md#t-101--pass--2026-12-18) · [Giới hạn triển khai](../sdd/SDD-v2.0.md#344-known-architectural-limitations)

## T-101 · NO-GO · 2026-12-17 · Lịch sử

Candidate dựa trên `8c85550` có 100/101 task hoàn tất. S0–S4 có quyết định GO và S5 Batch A–C có root PASS theo phạm vi từng gate. Ma trận có đủ 160/160 ID với scenario và oracle trùng SDD §31. Kiểm chứng evidence theo từng AT cho release vẫn đang mở. [Hồ sơ T-101](task-evidence.md#t-101--recovery-trên-pin-cuối-và-điều-kiện-release--2026-12-17) · [Acceptance traceability](../../specs/004-s5-system-verification/acceptance-traceability.md)

**Security disposition đã ghi cho các pin candidate.** PostgreSQL 16.16 Alpine 3.25 dùng logical restore đã kiểm. RabbitMQ 4.4.2 và Temurin 21.0.13.1+2 có OCI digest tái lập với gói Ubuntu đã vá. Keycloak 26.8.3 dùng Red Hat OpenJDK 21.0.13.1+2 và CA store đã kiểm. Scan 215 tọa độ Java đóng gói và 88 APK trong Moodle PHP/Apache ghi zero finding. Triage giữ nguyên kết quả scan và dẫn căn cứ xử lý theo từng package. [Triage](s5-security-triage.md#disposition-sau-phê-duyệt-mở-rộng) · [Điều kiện Batch D](../../specs/004-s5-system-verification/tasks.md#batch-d--s5-acceptance-và-release-gate-t-101)

**AT-111/160 targeted PASS trên snapshot trước thay pin Ubuntu.** Recovery lượt `pinned-recovery-20261217T115007198Z` đạt 39 unit và 1 IT, exit 0. Lượt chạy xác minh 56 artifact, 125 archive receipts, zero known missing effects, RPO 37,513 giây và RTO 290,719 giây. Coordinated set B khôi phục cùng payment ID, same-key response và đúng một Accounting ledger row. Lượt lỗi HTTP 504 được giữ riêng trong evidence. Hồi quy recovery trên digest RabbitMQ và Temurin mới đang thực hiện. [Oracle recovery](../../logs/s5-batch-d/pinned-recovery-20261217T115007198Z/recovery-oracles.json) · [Lượt lỗi](task-evidence.md#t-101--batch-d-tiếp-tục-kiểm-chứng--2026-12-17)

DB/broker trên pin 3.25 đạt 39 unit và 13 IT. Moodle giữ 5/5 REST functions sau restart. Compose config core và Moodle đều đạt trên pin đã đồng bộ. Batch D còn có evidence Foundation/Gateway, Compose smoke theo phạm vi snapshot trước, Gitleaks lịch sử, build web và 18/18 Vitest. Root Batch D, load nghiệm thu và Playwright trên candidate cuối còn pending. [Bằng chứng Batch D](task-evidence.md#t-101--recovery-trên-pin-cuối-và-điều-kiện-release--2026-12-17)

### Release readiness checklist

- [x] S0–S4 GO, Batch A–C PASS và T-001–T-100 đã tick. Root Batch A/B/C lần lượt ghi 440/441/442 JUnit đạt, zero failure/error/skip. [Hồ sơ prerequisite](task-evidence.md#t-101--blocked--2026-12-17)
- [x] Đối chiếu 160 ID, scenario và oracle với SDD §31. [Ma trận](../../specs/004-s5-system-verification/acceptance-traceability.md)
- [x] Hoàn thành disposition bảo mật cho các pin đang kiểm chứng. [Ma trận theo finding](../../logs/s5-batch-d/security-expanded/advisory-disposition.csv)
- [x] Root `clean verify` riêng Batch D, guard regression/contracts/migrations, hạ tầng thật, Compose, frontend build/Vitest/Playwright, Gitleaks và source/JAR integrity.
- [x] Chốt 160/160 AT và NV-01–24 bằng case gốc trên candidate, gồm tải full-system, messaging, Moodle/Accounting, AT-111/160, replay và đối soát. Kiểm tra incident và P0/P1 trong phạm vi nghiệm thu.
- [x] Xác nhận evidence triển khai và demo theo candidate cuối, chốt T-101 và quyết định nghiệm thu.

### Kết quả đã đối chiếu từ Batch C

| Phạm vi | Kết quả lịch sử đã đối chiếu |
|---|---|
| Regression và frontend | Root exit 0, 442/442 JUnit từ 120 XML, 18/18 Vitest và 15/15 Playwright. Đối chiếu 8/8 JAR bằng SHA-256; bốn chênh lệch với snapshot trong 574 path nguồn đều thuộc hồ sơ đóng Batch C. [Root](../../logs/s5-batch-c/20261217T044341431Z-14428/root-verify.summary.xml) · [JAR](../../logs/s5-batch-c/20261217T044341431Z-14428/root-jar-integrity.log) |
| Full-system, messaging và remotes | Healthy-50 đạt 50/50, p95 950,31 ms và 70/70 durable SUCCESS dưới 60 giây. Last-seat đúng 1 accepted và 99 `SECTION_FULL`, 21/21 durable SUCCESS dưới 60 giây. Overlap 14/14 mỗi cửa sổ với Moodle thật và Accounting SOAP simulator độc lập. [Kết quả theo cửa sổ](../../logs/s5-batch-c/20261217T044341431Z-14428/verified-per-window.json) |
| Backup, restore, replay và reconciliation | AT-111 ghi 56 artifact, 125 archive receipts, zero known missing effects, RPO quan sát 31,620 giây và RTO 271,598 giây. AT-160 phục hồi coordinated set B, kiểm response same-key và một ledger row. [Oracle recovery](../../logs/s5-batch-c/20261217T044341431Z-14428/recovery-report/results.json) |
| Security | npm audit production/full ghi zero finding sau bản vá Vitest; SHA-256 lockfile khớp. Gitleaks Batch C có evidence đạt; disposition Java và image còn mở. [Lock và audit](../../logs/s5-batch-c/t098-dec03-20261217T041223097Z/lock-audit-scope.json) · [Hồ sơ T-098](task-evidence.md#t-098--security-và-runtime-pin-remediation) |
| Deployment và demo | T-099 có bootstrap lặp và restart persistence; T-100 có 12 browser recordings cho bốn vai trò và Analytics. [Bootstrap](bootstrap.md#s5-isolated-deployment) · [Recordings manifest](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/recordings-manifest.json) |

Môi trường đã đo là Docker lab single-node với dữ liệu tổng hợp, PostgreSQL 16.16, RabbitMQ 4.4.2/Ra 3.2.0, Keycloak 26.8.3 và Moodle 4.5.17. MVP dùng eligibility snapshot, đồng bộ eventual và chuyển giao at-least-once. Recovery phụ thuộc coordinated set đã kiểm chứng và có thể cần can thiệp sau khi hết retry. RPO/RTO là số đo của diễn tập; giới hạn triển khai và remotes theo SDD §34.4. [Giới hạn kiến trúc](../sdd/SDD-v2.0.md#344-known-architectural-limitations) · [Runbook recovery](backup-restore.md)

## S5 Batch C demo

**Batch C PASS · 2026-12-17**. Root Maven exit 0, 442 JUnit, 18 Vitest và 15 Playwright, zero failure/error/skip. Kiểm tra SHA-256 574 source paths và 8 JAR. [Root XML](../../logs/s5-batch-c/20261217T044341431Z-14428/root-verify.summary.xml) · [Gate summary](../../logs/s5-batch-c/20261217T044341431Z-14428/batch-c-gates.json).

Use the isolated synthetic lab from [S5 deployment](bootstrap.md#s5-isolated-deployment). The candidate uses PostgreSQL 16.16, RabbitMQ 4.4.2-management with Ra 3.2.0, Keycloak 26.8.3 and Moodle 4.5.17. The Accounting simulator is a separate SOAP service with its own ledger. The demo covers the single-node MVP. The browser journeys each start from a dedicated seed and can be replayed independently.

| Phase | Steps and expected result | Verification |
| --- | --- | --- |
| Student | Sign in with code + PKCE. Read your profile and sections. Register with an available seat, confirm the same-key result, and cancel. Open the invoice list and observe the core and sync statuses. Confirm Moodle enrolment or absence with the authorized witness. | `WebStudentBrowserIT`, `FullSystemPerformanceIT`, `MoodleRuntimeAcceptance` |
| Academic Admin | Create and update a course, create a section, publish, prepare the term and wait for READY. Open registration. At or after the scheduled deadline, close the term or observe the scheduler close it. Confirm the VERIFIED immutable snapshot before passing the term to Finance. | `WebAcademicBrowserIT` covers publish/prepare/open. Closure and verified snapshot are shown by the full-system and Finance fixtures. |
| Finance Admin | Read the fee-policy ETag, finalize after closure, verify invoice lines and record a simulated payment. Reuse the original idempotency key. Show PAID and verify the immutable payment ID and reference through Accounting SOAP read-back. | `WebFinanceBrowserIT`, `FullSystemPerformanceIT`, `RestartPersistenceIT` |
| System Admin | Open Integration tasks, inspect task detail and audit, schedule authorized reconciliation, and verify the audit reason. Check that remote degradation is reported separately from core readiness. Show Finance access denial for the System route. | `WebSystemBrowserIT`, `GatewaySecurityIT`, `ComposeSmokeIT` |
| Analytics | Compare FRESH, STALE and INCOMPLETE using their own fixtures. Show INCOMPLETE for missing required inputs and verify current freshness after reconciliation. Compare exact billed/paid amounts and the resolved integration failure alert. | `WebAnalyticsBrowserIT`, `AnalyticsOperationsIT`, `AnalyticsQuorumObserverIT` |
| Fault and recovery | Pause Moodle in the dedicated demo lab, show the registration remains ACTIVE and ESB reports RETRYING. Resume Moodle and show SUCCESS and membership. For coordinated restore, inspect the original-event receipt, authenticated Analytics certification and the single Accounting ledger row. | [Fault evidence](../../logs/s5-batch-c/t097-patched-full-20261216T103803576Z/fault-window-summary.json) · [AT-111/160 evidence](../../logs/s5-batch-c/t098-recovery-nocopy-20261216T113934848Z/recovery-report/results.json) |

### Reproduce the browser scenes

From the pinned candidate and isolated Moodle fixture, set `SDU_TEST_MOODLE_PROJECT` and `SDU_TEST_MOODLE_PORT`. Install the pinned web dependencies with `npm ci` and the corresponding Playwright Chromium. Set `SDU_BATCH_C_RECORD_DEMO=true` and `SDU_BATCH_C_EVIDENCE` to an existing operator-only directory. Run the Java infrastructure browser suites with the prepared executable JARs. The suites launch Web/Gateway, provision synthetic data and route requests through the real services. The media files contain browser viewport footage from the synthetic lab. Keep credentials, browser network traces, backup archives and raw evidence restricted.

```powershell
.\mvnw.cmd -B -ntp -pl tests/infrastructure "-Dit.test=WebStudentBrowserIT,WebAcademicBrowserIT,WebFinanceBrowserIT,WebSystemBrowserIT,WebAnalyticsBrowserIT,FoundationSmokeIT" integration-test failsafe:verify@infrastructure-integration-tests
```

### Recordings and test receipts

T-100 recorded 12 synthetic Playwright cases across the four roles and Analytics. The WebM manifest lists paths, SHA-256, dimensions and playback duration. The clips are short automation recordings. The final-frame contact sheet was checked for readability and visible credentials or personal data. The fault and coordinated restore scenes use the measured evidence linked above. Browser reports passed 12/12, JUnit passed 7/7 integration tests and 39/39 unit tests, and Gitleaks passed on the media metadata and XML. [Recording manifest](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/recordings-manifest.json) · [Browser report](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/media-and-browser.summary.txt) · [Contact sheet](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/artifacts/recordings/review-contact-sheet.png) · [JUnit summary](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/summary.txt).
