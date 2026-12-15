# S5 Consistency Analysis — Planning Gate

**Ngày** 2026-12-15 · **Baseline** `b980255` · **Kết luận** S5 Planning GO

Phân tích đối chiếu [spec](spec.md), [plan](plan.md), [tasks](tasks.md), [ma trận AT](acceptance-traceability.md) và [checklist](checklists/requirements.md) với [Constitution 2.4.0](../../.specify/memory/constitution.md), [SDD](../../docs/sdd/SDD-v2.0.md), các ADR/corrections đã duyệt và canonical contracts. Quyết định GO áp dụng cho hồ sơ planning. Implementation và release còn các gate bên dưới.

## Findings

| ID | Mức | Vị trí | Kết quả và cách xử lý |
|---|---|---|---|
| S5-A01 | Evidence gap | AT-02/25/112/113, plan §2, T-097 | S4 có core registration benchmarks và mẫu integration 20 task riêng. Full-system workload giữ hai lượt contention, actual background overlap và đo từ commit đến SUCCESS với real Moodle và independent SOAP. 4 AT cần evidence tải mới. |
| S5-A02 | Evidence gap | AT-111/160, plan §§3–4, T-093–096 | S4 chứng minh archive/cohort logic thành phần, S3 chứng minh SOAP read-back. Hai AT tiếp tục Deferred. Checkpoint manifest, cut/accounting, interruption và original cohort recovery có oracle riêng. AT-160 giữ ledger và audit gốc trong fixture A/B. |
| S5-A03 | Decision | SDD NFR-08, §§30.5–30.6, kế hoạch §6 | Không có RPO/RTO số trong SDD. Đo thời gian và phạm vi dữ liệu khôi phục thực tế, giữ nguyên integrity gate. Mọi numeric target bổ sung cần S5-DEC-02. Ranh giới thời gian AT-113 ghi cả mốc SDD và điều kiện dưới 60 giây của Constitution, có thể đáp ứng đồng thời. |
| S5-A04 | Decision | T-098, T-101, S5-DEC-03 | S4 audit production bằng zero và audit toàn lockfile ghi hai mục moderate dev-only. Cấu hình hiện tại dùng batch and no standalone mocker plugin. T-098 chốt exposure trên candidate và ghi risk disposition. Release cần Owner quyết định nếu advisory còn mở. [GHSA-82fw-gwwq-j7x9](https://github.com/advisories/GHSA-82fw-gwwq-j7x9) · [GHSA-qxg6-89mg-rqv8](https://github.com/advisories/GHSA-qxg6-89mg-rqv8) |
| S5-A05 | Authorization | AGENTS.md §§1, 5, Fast-track ADR, plan §6, tasks | Bốn batch đang chờ chỉ thị riêng. T-101 yêu cầu mọi predecessor verified, quyết định advisory/remediation áp dụng đã ghi và release approval riêng. Chủ dự án không cần chạy root thủ công. |

## Coverage summary

| Requirement | Tasks liên kết | Oracle hoặc bằng chứng phải có khi thực thi |
|---|---|---|
| FR-S5-01, SC-S5-01 | T-090–092, T-094, T-101 | 160 oracle SDD, regression và fault proof theo case. |
| FR-S5-02 | T-092, T-094, T-096, T-101 | Dependency loss, crash/redelivery, interrupted recovery, no partial effect. |
| FR-S5-03, SC-S5-03 | T-090, T-093–095, T-099, T-101 | Quiesced checkpoint, restore/replay/remote read-back, recovery point và time. |
| FR-S5-04 | T-092–095, T-101 | Outbox/inbox và archive coverage, original cohort, fingerprints, baseline freshness. |
| FR-S5-05, SC-S5-04 | T-096, T-101 | Missing payment audit, immutable local evidence, one original ledger effect. |
| FR-S5-06, SC-S5-02 | T-090, T-097, T-101 | Full concurrent stack và exact workload/thresholds/correctness oracles. |
| FR-S5-07, SC-S5-05 | T-091, T-096, T-098–101 | IAM/data isolation, audit, secret scan, dependency review, integrity và release gates. |
| FR-S5-08 | T-099–101 | Repeatable bootstrap, health, operator procedures, demo scripts và recordings. |
| FR-S5-09 | T-090–091, T-095, T-097–098, T-100–101 | Contract/migration, requirements, raw evidence, checkpoints và release report. |

## Constitution và dependency alignment

- **Normative conflicts** · 0 trường hợp phát hiện trong phạm vi planning. Thiết kế tận dụng owner stores và approved operations, bảo vệ transaction boundaries, append-only audit, replay và immutable IDs. Không đề xuất data-model hoặc canonical contract mới. Các approval cần chờ có owner, điều kiện và điểm dừng tại plan §6.
- **Dependency graph** · S4 GO → A/T-090–092 → B/T-093–096 → C/T-097–100 → D/T-101. Verified root gate ở mỗi biên batch, targeted progress theo đúng Fast-track trong cùng batch. T-101 có root sạch của release. 12/12 task có prerequisite, fixture, mandatory checks và failure handling. Zero task mất mapping. Không có đường vòng hay task song song.
- **Evidence readiness** · 154 AT cần regression, 4 AT cần kết quả full-system workload, 2 AT deferred do thiếu direct recovery evidence. 0 AT ngoài MVP. Các mục ngoài MVP ở SDD §§1.5 và 34.4 được ghi riêng.

## Planning verification

| Check | Kết quả |
|---|---|
| Baseline | HEAD `b980255`, tracked tree và index sạch trước planning. Các Markdown S5 đang ở working tree. T-001–089 đều tick, có S0–S4 GO. Evidence T-089 xác nhận JUnit 435/435, Vitest 18/18, Playwright 15/15, reactor 10/10, source 551/551 và executable JAR 8/8. Số này thuộc checkpoint S4 đã nghiệm thu. |
| Spec Kit | Template resolution, setup-plan, setup-tasks và `check-prerequisites.ps1 -Json -RequireSpec -RequireTasks -IncludeTasks` đều xác định đúng feature S5. Local feature pointer cập nhật sang thư mục 004. |
| AT và requirement consistency | 160/160 ID duy nhất, scenario/oracle trùng từng ô với SDD §31. 9/9 FR và 5/5 SC đều có task thực thi trước release và đều thuộc T-101. Kiểm relative links/heading anchors đạt. |
| Constitution | So sánh byte PASS. SHA-256 `a1f62e34983769043a190cd127a8ffe77606ed2a5b85bd3e0334ccc1246f0752`. |
| Diff | `git diff --check` đạt. Kiểm whitespace bằng Git với từng Markdown mới cũng không có diagnostic. Các file tracked và index giữ nguyên. |
| Runtime và scope | Không chạy full root hoặc implementation. Không thay production code, canonical contracts, dependency pins, Constitution hoặc sprint evidence đã nghiệm thu. |

**S5 Planning GO.** Hồ sơ đủ để Project Owner xem xét chỉ thị Batch A. Mọi runtime gate và release decision vẫn chờ thực thi. Dừng ở planning gate.
