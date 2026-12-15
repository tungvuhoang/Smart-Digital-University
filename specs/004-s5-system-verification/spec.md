# Đặc tả S5 — System Verification & Release

**Ngày** 2026-12-15
**Baseline** `b980255`, Constitution 2.4.0, S0–S4 GO, T-001–T-089 PASS
**Ủy quyền** Project Owner đã mở S5 Planning. Mỗi batch thực thi vẫn cần chỉ thị riêng.

## User Scenarios & Testing

| Story | Người sử dụng và mục tiêu | Kiểm tra độc lập |
|---|---|---|
| US1 · P1 | Nhóm nghiệm thu cần chứng minh toàn bộ hành vi MVP và kết quả khi dependency lỗi. | Đối chiếu 160 AT với evidence, chạy regression và fault theo oracle. Đối chiếu trạng thái trước/sau, event, audit, side effect và trạng thái hiển thị theo phạm vi từng ca. |
| US2 · P1 | Người vận hành cần khôi phục một checkpoint phối hợp và chứng minh hệ thống nhất quán trước khi mở lại traffic. | Lập checkpoint, khôi phục trong môi trường cách ly, replay có kiểm soát, đối chiếu dữ liệu có thẩm quyền và đo recovery point/recovery time. Mô phỏng mất payment cục bộ trong khi Accounting đã POSTED và chứng minh incident giữ nguyên ledger. |
| US3 · P1 | Project Owner cần số liệu tải thực tế của demo khi các thành phần cùng phục vụ. | Chạy Healthy-50, Last-seat-100 và đo integration latency trên full stack với Moodle thật và Accounting simulator độc lập. Giữ request/commit boundaries và xác minh hiệu ứng nghiệp vụ sau mỗi lượt. |
| US4 · P1 | Người phụ trách vận hành và release cần triển khai lại, giới hạn quyền, diễn tập và kiểm chứng được từng quyết định bàn giao. | Bootstrap lặp với pinned artifacts, xác minh bằng credential đúng/sai, chạy các gate bắt buộc, trình diễn hành trình theo vai trò và truy vết report về evidence gốc. |

### Edge Cases

- Publisher có confirm dương trong khi một binding thiếu. Broker queue rỗng hoặc service healthy trong khi thiếu event, receipt hoặc original cohort.
- Checksum sai, restore/replay bị gián đoạn, ACK thất lạc, stale lease/claim hoặc remote response về muộn. Giữ trạng thái bền và dừng mở traffic nếu đối soát chưa đạt.
- Membership Student đổi sau lần capture đầu. Chỉ original cohort và linked effects đã kiểm chứng mới cho phép phục hồi dữ liệu học vụ của closure đó.
- Bản Billing cũ thiếu payment trong khi ledger đã POSTED. Read-back mơ hồ, thiếu field, sai identity hoặc bị từ chối cần giữ incident mở. Giữ nguyên payment identity, amount, invoice, outbox, lịch sử và ledger theo nguồn có thẩm quyền.
- Dịch vụ bên ngoài lỗi khi core đủ điều kiện commit. Lỗi local persistence hoặc audit không được trả thành công giả.

## Requirements

### Functional Requirements

| ID | Yêu cầu | Căn cứ |
|---|---|---|
| FR-S5-01 | Truy vết từng AT từ oracle SDD đến gate/evidence trước S5, phạm vi áp dụng, phần cần chạy lại, owner task và evidence cuối. Nghiệm thu toàn hệ thống yêu cầu mọi AT áp dụng có kết quả xác minh và evidence kiểm chứng được. | SDD §§31, 32, 34.3 |
| FR-S5-02 | Thực hiện mọi fault còn thiếu hoặc có phạm vi khác, bao gồm outage, restart, redelivery, timeout, ghi dở và recovery gián đoạn. Chứng minh không có partial business effect, false ACK hoặc false SUCCESS. | SDD §§19–24, 28, 29, 31 |
| FR-S5-03 | Tạo coordinated checkpoint có quiesce, inventory, checksum, recovery boundaries và audit. Khôi phục dữ liệu, identity, message và external reconciliation theo đúng owner. Đo mất dữ liệu thực tế và thời gian mở traffic an toàn. | SDD NFR-04/08, §§30.5–30.6, AT-111 |
| FR-S5-04 | Đối chiếu outbox/inbox và archive gốc theo từng owner, giữ nguyên ID, bytes, version, tombstones, ledger, original cohort và linked effects. Giữ recovery fence cho closure thiếu proof và chứng nhận freshness bằng sample sau restore. | SDD §§20.5–20.6, 25, 30.6, S4-D01/D04 |
| FR-S5-05 | Khi restore thiếu payment đã POSTED, phát hiện và ghi integrity incident bền, giữ nguyên ledger, payment identity và trạng thái chứng minh được từ từng checkpoint. Mọi khôi phục dữ liệu phải dựa trên nguồn có thẩm quyền và đúng quyền vận hành. | SDD §§9.5, 10.10, 23–24, 30.6, AT-160 |
| FR-S5-06 | Chạy ba workload đồng thời từ full-stack deployment với real Moodle và Accounting simulator độc lập. Giữ nguyên authentication/eligibility/transaction, mức contention và commit-to-SUCCESS boundaries. Báo mọi request, task thất bại và correctness oracle. | SDD NFR-01/02/03/06/09, AT-02/25/112/113 |
| FR-S5-07 | Xác minh quyền theo backend/Gateway, private interface, credential và DB isolation, redaction, replay/audit, runtime security, advisory disposition, source/JAR integrity và CI guards. | SDD §§6, 10, 23.13, 24.7, 27, 32, 34.3 |
| FR-S5-08 | Chứng minh triển khai demo có thể tái lập từ artifact được khóa, môi trường, bootstrap/seed, health và runbooks. Cung cấp demo scripts, recordings và release report. | SDD NFR-05/09, §§30, 32, 34.3–34.4 |
| FR-S5-09 | Chốt bằng evidence gốc liên kết release candidate, contract/migration validation, các NV-01–24, toàn bộ gate, integrity decisions và các giới hạn đã kiểm chứng. | Constitution VI, AGENTS.md §5, SDD §§33–34 |

### Key Entities

Acceptance case và execution evidence, checkpoint và recovery manifest, event/receipt và canonical hash, immutable closure và initial cohort, payment và ledger acceptance reference, integration task và commit timestamps, recovery incident/audit và release candidate.

## Success Criteria

### Measurable Outcomes

| ID | Kết quả |
|---|---|
| SC-S5-01 | 160/160 AT có đúng một dòng truy vết. 100% AT áp dụng có evidence PASS đúng oracle và phạm vi tại release. Các lỗi bắt buộc có bằng chứng phát hiện, giữ integrity và phục hồi hoặc tiếp tục bị chặn đúng oracle. |
| SC-S5-02 | Healthy-50 đạt p95 < 2.000 ms cho 50 registration đồng thời có đầy đủ core checks. Last-seat-100 cho đúng 1 accepted, 99 `SECTION_FULL`, thêm đúng một ACTIVE và tăng ghế đúng một lần. Ít nhất 95% task tích hợp hợp lệ đạt SUCCESS trong 60 giây từ core commit theo SDD và ngưỡng dưới 60 giây theo Constitution VI. Mọi kết quả có raw samples, percentile và correctness checks. |
| SC-S5-03 | AT-111 khôi phục checkpoint có thể kiểm chứng, reconcile và replay với hiệu ứng duy nhất. Có RPO/RTO quan sát được, không thiếu hiệu ứng đã commit trong tập phải phục hồi và không nhân đôi ledger. Phần thiếu original cohort luôn bị fence và báo INCOMPLETE. |
| SC-S5-04 | AT-160 ghi incident có durable audit, bằng chứng read-back và nguồn khôi phục. Ledger giữ đúng một dòng với acceptance reference gốc. Không sinh payment ID, payment event hoặc ledger effect thứ hai. |
| SC-S5-05 | Contract và migration guards, security, source/JAR integrity, Compose smoke, frontend và required reports đều đạt. Release candidate đã triển khai lại được, có bốn hành trình theo vai trò, materials demo và release report. Không còn P0/P1 hoặc integrity incident chưa xử lý tại release. |

## Assumptions

- Môi trường S5 là demo MVP có kiểm soát, gồm real PostgreSQL/RabbitMQ/Keycloak, Moodle thật và simulator SOAP độc lập. Release report giới hạn claims theo SDD §§1.5, 34.4, ở mức single-node demo. Production HA, multi-node failover và đảm bảo zero data loss khi mất vĩnh viễn storage thuộc ngoài phạm vi.
- SDD yêu cầu recovery được chứng minh và không chốt RPO/RTO số học. S5 ghi số đo quan sát và kiểm integrity. Mục tiêu định lượng nếu được yêu cầu phải có quyết định Project Owner.
- Baseline S4 gồm JUnit 435/435, Vitest 18/18, Playwright 15/15, reactor 10/10, source 551/551, executable JAR 8/8. Healthy-50 p95 1.799,70 ms, last-seat 1/99, AT-113 20/20 trong 60 giây. Đây là evidence của S4 và phạm vi kế thừa. [S4 acceptance và handover](../../docs/runbooks/s4-acceptance.md)
- [Kế hoạch](plan.md) quy định môi trường, phép đo và gate. [Ma trận AT](acceptance-traceability.md) là chỉ mục tới oracle chuẩn và evidence. [Tasks](tasks.md) nêu thứ tự và điều kiện thực thi.
