# Đặc tả S4 — Analytics và Frontend

**Baseline** · `9d3ac0e` · 2026-12-12 · Constitution 2.4.0 · T-001–T-074 PASS · S0/S1/S2/S3 Acceptance Gate GO · root 395/395, reactor 10/10 theo hồ sơ S3.

[Thiết kế, nguồn và quyết định đã duyệt](plan.md) · [Tasks và acceptance matrix](tasks.md) · [Hồ sơ S3](../../docs/runbooks/s3-acceptance.md)

## User Scenarios & Testing

| Story | Hành trình | Nghiệm thu độc lập |
|---|---|---|
| US1 · P1 | Academic Admin xem tình hình đăng ký và cảnh báo thiếu tín chỉ sau closing. | Kỳ đóng có snapshot xác minh và cohort ACTIVE đầy đủ. Sinh viên 0 hoặc 11 tín chỉ có cảnh báo với bằng chứng đúng, 12 tín chỉ không có. Student hoặc snapshot tạm vắng làm kỳ INCOMPLETE và chưa phát cảnh báo thiếu tín chỉ. |
| US2 · P1 | Finance Admin theo dõi học phí quá hạn. | Invoice ISSUED chạm hạn được cảnh báo ngay khi có sự kiện hoặc ở lượt đánh giá định kỳ. Payment giải quyết cảnh báo và giữ bằng chứng vi phạm gần nhất. VOID không tạo cảnh báo. Payment tới trước Issued vẫn cho kết quả PAID. |
| US3 · P1 | System Admin theo dõi lỗi đồng bộ hiện hành. | Lỗi được hiển thị theo trạng thái mới nhất của tài nguyên. Sau SUCCESS, sự kiện lỗi phiên bản thấp hơn giữ nguyên projection, cảnh báo và dashboard. |
| US4 · P1 | Student đăng nhập, xem hồ sơ và chọn kỳ/lớp, kiểm tra ghế, xác nhận đăng ký, xem/hủy đăng ký, xem hóa đơn và theo dõi đồng bộ. | Hoàn thành hành trình bằng tài khoản Student thật. Điều hướng và liên kết trực tiếp áp dụng đúng quyền. Quyền sở hữu được kiểm tra ở dịch vụ. Trạng thái nghiệp vụ và đồng bộ vẫn đọc được độc lập khi một lần lấy trạng thái thất bại. |
| US5 · P1 | Academic Admin quản lý kỳ, môn, lớp, xuất bản, prepare, kiểm tra readiness, mở/đóng và xem Analytics học vụ. | Tạo/sửa bằng version hiện hành, publish rồi theo dõi readiness đến khi có thể mở. Đóng theo thời gian do backend phán quyết. Từ chối sửa dữ liệu bất biến, ETag cũ và thao tác ngoài quyền. |
| US6 · P1 | Finance Admin cấu hình phí, yêu cầu finalization, theo dõi tiến độ, đọc hóa đơn, xác nhận simulated payment và xem Accounting/Analytics tài chính. | Đi từ kỳ đủ điều kiện đến ISSUED rồi PAID theo đúng hợp đồng. Một payment duy nhất khi gửi lại cùng key. Hiển thị trạng thái đồng bộ độc lập và cảnh báo hết hạn đã resolve. |
| US7 · P1 | System Admin kiểm tra task, mapping, dead messages, thực hiện replay/reconcile và xem Analytics tích hợp. | Chỉ thao tác qua hợp đồng và quyền đã duyệt. Replay đủ điều kiện có audit và không phát sinh effect nghiệp vụ thứ hai. Reconcile xác nhận đã lên lịch, sau đó đọc trạng thái đã lưu. |
| US8 · P1 | Người vận hành xác minh quyền, khả năng phục hồi và dữ liệu hiển thị. | Restart các thành phần S4 bằng volume hiện hữu, phục hồi xử lý pending, quan sát lỗi/backlog và dùng chức năng đã cho phép từ trình duyệt. Kết quả rỗng, chưa đầy đủ, cũ và lỗi có biểu hiện riêng. |

### Edge Cases

- Trùng event ID cùng payload, ID xung đột, version cũ có hoặc chưa có fingerprint, cùng version xung đột, Cancel đến trước Create, Closed đến trước Opened và Payment đến trước Issued. Lỗi hoặc restart trong xử lý không làm mất delivery hay nhân đôi effect.
- Snapshot rỗng hợp lệ, trang sai closure/hash/count hoặc mục trùng, cohort rỗng hợp lệ hoặc không lấy được, hai worker cùng đánh giá, Student đổi trạng thái sau khi cohort đã chốt.
- Vừa đến `dueAt`, đồng thời payment và scheduler, trạng thái lỗi bị supersede, read-back phục hồi, sự kiện mới đến sau lỗi cũ. Một cảnh báo theo business key, kể cả khi mở lại.
- Token thiếu/hết hạn/sai audience, truy cập sai vai trò, tài nguyên Student khác, dữ liệu biểu mẫu sai theo contract, conflict nghiệp vụ, request quá lớn, version cũ và timeout với outcome chưa biết.
- Catalog có thể hiển thị lifecycle đã xác nhận nhưng chậm. Seat availability là dữ liệu quan sát. Xác nhận/làm mới từ dịch vụ có thẩm quyền khi thao tác hoặc theo dõi công việc bất đồng bộ.

## Requirements

### Functional Requirements

| ID | Yêu cầu | Nguồn |
|---|---|---|
| FR-S4-01 | Analytics sở hữu kho dữ liệu, migration và runtime account biệt lập, đọc dữ liệu nguồn qua event và API nội bộ đã khai báo. Core tiếp tục ra quyết định bằng dữ liệu có thẩm quyền của mình. | SDD §§4, 6.4, 10.3, 10.8, FR-ANA-08 |
| FR-S4-02 | Tiêu thụ đủ chín event Analytics đã đăng ký. Xác minh schema, identity và semantics. Inbox, cập nhật full-state và effect cục bộ atomic, ACK sau commit. Duy trì tombstone, khử trùng, từ chối version xung đột và giữ nguyên head khi stale. | SDD §§18–20, FR-ANA-01, NV-11/19/20, C-15 |
| FR-S4-03 | Sau CLOSED, xác minh toàn bộ final snapshot theo closure/count/hash, rồi lưu cohort ACTIVE đầy đủ ở lần capture thành công đầu tiên. Đánh giá cả thành viên không có đăng ký. Thiếu nguồn thì chờ retry và biểu thị thiếu dữ liệu. | SDD §§11.5, 17.3, 17.7, 25.2, FR-ANA-02/03, NV-24 |
| FR-S4-04 | LOW_CREDITS v1, WARNING, cho cohort có dưới 12 tín chỉ từ snapshot VERIFIED. Bằng chứng gồm credits, threshold, closure và thời điểm cohort. Chỉ giải quyết sau tái đánh giá có audit với correction đã duyệt. | SDD §§25.3, 25.6, ADR-02 supplement |
| FR-S4-05 | OVERDUE_PAYMENT v1, WARNING, với ISSUED tại hoặc sau `dueAt` UTC. Đánh giá khi nhận event và mỗi 60 giây. PAID resolve, DRAFT/VOID không phát cảnh báo. | SDD §§8.2, 25.4, FR-ANA-04/05 |
| FR-S4-06 | INTEGRATION_FAILURE v1 phản ánh FAILED/FAILED_NONRETRYABLE của latest target. WARNING khi hết retry lỗi transient, CRITICAL khi integrity conflict. Resolve khi latest SUCCESS được xác minh hoặc lỗi đã obsolete và không còn lỗi mới nhất. | SDD §§18.14, 25.5, FR-ANA-06, AT-141 |
| FR-S4-07 | Một alert theo `ruleCode, resourceKey`; giữ bằng chứng vi phạm gần nhất khi resolve, ghi `resolvedAt` và cho phép mở lại cùng business key. Dashboard có `asOf`, `snapshotComplete` và FRESH/STALE/INCOMPLETE. Dữ liệu thiếu hoặc cũ phải hiển thị trung thực. | SDD §§16.14, 25.6–25.7, FR-ANA-07, ADR-02 supplement |
| FR-S4-08 | Dashboard/alerts qua Gateway, kiểm tra quyền tại Analytics, trả đúng dashboard section và rule tương ứng từng role. Bộ lọc và totals chỉ tính trong tập được phép, pagination ổn định. Các luồng Student lấy tài nguyên theo owner do backend xác định. | SDD §§6, 16.5, 16.14, 27 và canonical OpenAPI |
| FR-S4-09 | Giữ dữ liệu, baseline và trạng thái xử lý qua restart. Có evidence quarantine bảo mật, retry/backoff, quy trình replay archive theo thẩm quyền, health và số đo từ hành vi thực tế. | SDD §§19–20, 27–30, NFR-04/05/08 |
| FR-S4-10 | Dùng Keycloak Authorization Code + PKCE S256, token trong bộ nhớ, điều hướng và routes theo role. Dùng chung xử lý hợp đồng, form, loading/empty/error/unavailable, focus và keyboard. Kiểm tra desktop và mobile cho các hành trình bắt buộc. | SDD §§6.3, 26–27, §32 và chỉ thị S4 |
| FR-S4-11 | Student có profile, kỳ, lớp, ghế, xác nhận đăng ký, hủy, My Registrations, My Invoices và Moodle sync theo ownership; Accounting status của invoice cá nhân theo hợp đồng đã phê duyệt. | SDD §§16.6–16.9, 16.12, 26.2 |
| FR-S4-12 | Academic Admin quản lý kỳ/môn/lớp, publish, prepare, readiness, open/close, dashboard học vụ và LOW_CREDITS. | SDD §§6.1, 16.10, 26.3, C-09 |
| FR-S4-13 | Finance Admin làm việc với fee policy, finalization và tiến độ, danh sách invoice, xác nhận simulated payment, Accounting status, dashboard và OVERDUE_PAYMENT. | SDD §§6.1, 16.9–16.12, 26.4 |
| FR-S4-14 | System Admin đọc danh sách/chi tiết integration task, quản lý mapping, xem metadata dead messages, replay/reconcile theo quyền và xem dashboard/cảnh báo tích hợp. Đường đọc Integration audit theo S4-D07 dùng API và runbook. | SDD §§6.1, 16.13, 24, 26.5 |
| FR-S4-15 | UI biểu diễn core và sync độc lập. Hiển thị PENDING, SUPERSEDED, NOT_APPLICABLE và UNKNOWN đúng nguồn; chỉ xác nhận commit khi có kết quả có thẩm quyền. Với mutation không rõ kết quả, giữ original key khi operation có key hoặc đọc trạng thái/trình bày không xác định theo contract. | SDD §§14, 16.12, 26.6, NV-12/17/22/23 |

### Key Entities

Student, term lifecycle, published section, registration và cancellation tombstone, issued/paid invoice, latest Integration target state, receipt/fingerprint, final snapshot theo closure, cohort bất biến theo kỳ, rule version và alert theo business key. Browser sử dụng DTO của các API dành cho người dùng.

## Success Criteria

- **SC-S4-01** · Chín event có oracle cho trạng thái hợp lệ, thứ tự, duplicate và rollback/ACK khi thích hợp. AT-141 giữ nguyên version SUCCESS, không mở lại lỗi và không tăng số thất bại.
- **SC-S4-02** · Snapshot/cohort và cả ba rule qua ca biên và cạnh tranh. Alert API trả bằng chứng đúng schema và quyền. Dashboard biểu diễn tình trạng khi thiếu, chậm và phục hồi.
- **SC-S4-03** · Playwright chạy hành trình cho cả bốn vai trò qua Gateway và Keycloak thật. Kiểm tra quyền, thao tác chính và hiển thị ở desktop/mobile, gồm lỗi sync và mutation outcome unknown.
- **SC-S4-04** · S4 Acceptance Gate xác minh runtime, migration, tests, traceability, checkpoints và evidence theo `tasks.md`. Zero failure/error/skip, báo cáo không rỗng, hoàn thành toàn bộ gate áp dụng.

## Clarifications

### Session 2026-12-12

- S4-D01 và S4-D02 giữ canonical fingerprints, snapshot fencing, cohort capture và Integration head/evidence bền vững. Phân loại CRITICAL bằng bốn mã Accounting đã duyệt, còn lại WARNING.
- S4-D03, S4-D04 và S4-D08 định nghĩa dashboard dùng một local read snapshot và asOf, freshness theo evidence có thể đối soát, và tổng VND dạng decimal string. Kỳ chưa quan sát trả INCOMPLETE, các section chưa có đủ căn cứ được lược bỏ.
- S4-D05, S4-D06 và S4-D09 bổ sung Academic course list, Finance/System term options và Finance read fee policy với strong ETag. Giữ quyền và hành vi S0–S3.
- S4-D07 cung cấp read-only Integration audit API và runbook cho SYSTEM_ADMIN.

[ADR S4-D01–D09](../../docs/adr/sdd-v2.0-s4-analytics-frontend-decisions.md)

## Assumptions

S0–S3 là prerequisite đã nghiệm thu theo report. AT-141 và các phần Analytics chuyển giao AT-59/144 thuộc S4. AT-111, AT-160, full-system concurrent performance và release verification thuộc S5. S4-D01–D09 đã được duyệt và đồng bộ nguồn. Bootstrap evidence phải được chứng minh trong gate S4-D04. Approval planning giữ nguyên yêu cầu chỉ thị thực thi riêng trước T-075.

