# S2 Acceptance Gate

**S2 GO** · S2 Batch 5, T-059–T-061 PASS · 2026-12-06.

P0/P1 đang mở: 0.

Root `mvnw.cmd -B -ntp clean verify` kết thúc 14:51:54 (UTC+07:00), exit 0. Reactor 10/10, 343/343 PASS từ 77 báo cáo XML, gồm 51 unit và 292 IT. Failure, error và skip đều bằng 0. `S1GateTest`, `S2GateTest` và `require-smoke-test-results` đạt. Log, exit code và XML được lưu dưới tiền tố `logs/s2-batch-5/root-final`.

Root trước T-061 kết thúc 13:44:42 ngày 2026-12-06 (UTC+07:00), exit 0, 342/342 PASS, 0 failure/error/skip. T-044–T-060 đã hoàn tất. Ca sửa đồng bộ broker ACK đạt 1/1 trong targeted recheck và 2/2 cho toàn suite recovery trong pre-gate. Bằng chứng của từng task và lệnh chạy nằm trong [task evidence](task-evidence.md).

## Hồ sơ kiểm tra

| Hạng mục | Bằng chứng |
|---|---|
| Constitution và traceability | Hai bản Constitution trùng từng byte. `S2GateTest` đối chiếu các task T-044–T-060, hồ sơ mới nhất, báo cáo theo AT và phần bàn giao. |
| Contracts | `ContractInventoryTest`, `OpenApiContractTest`, `EventContractTest` kiểm tra OpenAPI, AsyncAPI và các event schema canonical. |
| Migration và isolation | Billing V1–V6 giữ nguyên so với `df03214`. `BillingDraftSchemaIT`, `BillingFinalizationSchemaIT`, `BillingPaymentSchemaIT` và `DatabaseIsolationIT` kiểm tra fresh/upgrade, checksum, runtime grants và kết nối chéo database bị từ chối. |
| Gateway và identity | `BillingGatewayIT`, `BillingReadIT`, `BillingOwnershipIT` và `KeycloakIT` xác minh route public, ownership, audience, role, scope và deny tuyến internal qua Gateway. |
| Audit và phục hồi | `BillingAcceptanceIT`, `BillingIssuanceIT` và `BillingPaymentIT` kiểm tra audit giao dịch và rollback. `BillingMessagingRecoveryIT` kiểm tra commit khi broker dừng, archive replay, stable event ID/body và ACK sau commit. `BillingFinalizationRecoveryIT` kiểm tra tiếp tục run sau khi đã commit một phần. |
| Quy tắc S2 | S2-B01 kiểm tra projection 24 → 30 → 24, tuổi pending và alert clear, snapshot VERIFIED và cap 24. S2-B02 kiểm tra Idempotency-Key và replay. S2-B03 phân biệt identity vắng, invoice list rỗng và lỗi dependency. |
| Hạ tầng | Windows, Java 21.0.9, Docker 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Surefire và Failsafe tạo báo cáo trong lượt root sạch, report guard yêu cầu mọi suite có test và đạt. |

## Truy vết acceptance

| AT | Phạm vi xác minh ở S2 | Báo cáo | Phần bàn giao |
|---|---|---|---|
| AT-08 | Toàn luồng cancel 204, seat và credit giảm một lần, một Cancel và DRAFT cập nhật đúng | BillingCancellationIT, BillingAcceptanceIT | — |
| AT-10 | Closure thật, snapshot count/hash/rows, ISSUED đúng dòng và tiền | BillingAcceptanceIT, BillingSnapshotIT, BillingIssuanceIT | — |
| AT-11 | DRAFT/VOID bị từ chối, PAID từ chối key khác, một payment | BillingAcceptanceIT, BillingPaymentIT | — |
| AT-12 | Billing commit khi RabbitMQ dừng và phát lại cùng event sau phục hồi | BillingMessagingRecoveryIT, BillingPaymentIT | — |
| AT-13 | Billing publisher gửi lại cùng event và Billing consumer deduplicate sau commit | BillingMessagingRecoveryIT | S3 Camel |
| AT-22 | Invoice list chỉ trả dữ liệu của Student đã xác minh, kể cả khi gửi header danh tính của Student khác | BillingGatewayIT, BillingReadIT | — |
| AT-23 | Token hết hạn hoặc role sai nhận 401/403 | GatewayIT, BillingGatewayIT | — |
| AT-48 | Từ chối finalize khi chưa CLOSED | BillingAcceptanceIT, BillingFinalizationRequestIT | — |
| AT-49 | Late Create giữ nguyên invoice ISSUED | BillingIssuanceIT | — |
| AT-50 | Late Cancel giữ nguyên invoice PAID và payment | BillingPaymentIT | — |
| AT-51 | Tổng bằng nhau, thay thế theo đúng registration ID từ snapshot | BillingIssuanceIT | — |
| AT-52 | Resume phần chưa xử lý sau crash | BillingFinalizationRecoveryIT | — |
| AT-53 | Concurrent request chỉ tạo một run | BillingFinalizationRequestIT | — |
| AT-54 | Concurrent payment với key khác chỉ tạo một payment và event | BillingPaymentIT | — |
| AT-55 | Replay sau mất response trả kết quả gốc | BillingPaymentIT | — |
| AT-56 | Từ chối đổi phí đã FROZEN | FeePolicyIT | — |
| AT-57 | Last cancel chuyển DRAFT rỗng thành VOID | BillingAcceptanceIT, BillingIssuanceIT | — |
| AT-58 | Từ chối amount do client gửi | BillingPaymentIT | — |
| AT-59 | Thanh toán invoice ISSUED quá hạn | BillingAcceptanceIT, BillingPaymentIT | S4 Analytics |
| AT-60 | Tranh chấp inbox/finalization vẫn dùng snapshot có thẩm quyền | BillingInputFreezeIT, BillingIssuanceIT | — |
| AT-61 | Publish không có route giữ outbox ở trạng thái chưa publish | BillingOutboxIT | — |
| AT-62 | Thiếu binding bắt buộc làm publisher chặn route bị ảnh hưởng | BillingOutboxIT, RabbitTopologyIT | — |
| AT-63 | Mandatory return ngăn đánh dấu PUBLISHED dù confirm dương | BillingOutboxIT | — |
| AT-64 | Confirm timeout giữ nguyên event ID khi retry | BillingOutboxIT | — |
| AT-65 | Hết lease cho phép worker khác phục hồi | BillingOutboxIT, BillingMessagingRecoveryIT | — |
| AT-66 | Trước commit, rollback giữ delivery có thể phục hồi | BillingInboxIT, BillingDraftIT | — |
| AT-67 | Sau commit trước ACK, redelivery giữ nguyên local effect | BillingMessagingRecoveryIT | — |
| AT-68 | Lỗi ghi projection/DRAFT rollback inbox cùng local effect | BillingInboxIT, BillingDraftIT | — |
| AT-69 | Cancel đến trước Create giữ tombstone | BillingDraftIT, BillingInboxIT | — |
| AT-70 | Full-state cũ không ghi đè phiên bản mới | BillingInboxIT, BillingDraftIT | — |
| AT-71 | Event ID trùng nhưng payload khác được quarantine | BillingInboxIT | — |
| AT-72 | Schema/version không hợp lệ được quarantine bền vững | BillingInboxIT | — |
| AT-73 | DB consumer không khả dụng, delivery chờ phục hồi | BillingInboxIT | — |
| AT-74 | DLQ mất route tạm thời vẫn giữ message | RabbitTopologyIT | — |
| AT-75 | Cập nhật cùng aggregate giữ version đúng dưới lock | BillingInboxIT | — |
| AT-76 | Khởi động broker với volume cũ giữ sự kiện | BillingMessagingRecoveryIT, RabbitTopologyIT | — |
| AT-98 | Token có chữ ký hợp lệ nhưng sai audience nhận 401 | BillingOwnershipIT, GatewayIT | — |
| AT-99 | Student token bị từ chối khi gọi internal Billing API | BillingOwnershipIT, BillingGatewayIT | — |
| AT-102 | Billing runtime không kết nối được Enrollment DB | DatabaseIsolationIT | — |
| AT-109 | Log không chứa token, mật khẩu hoặc Moodle token | GatewayIT, BillingReadIT | — |
| AT-110 | Compose restart giữ PostgreSQL và RabbitMQ state | RestartPersistenceIT | — |
| AT-127 | Empty closure SUCCESS và không tạo invoice | BillingFinalizationRecoveryIT | — |
| AT-128 | Late Cancel rồi Create không tạo invoice phải trả | BillingFinalizationRecoveryIT | — |
| AT-129 | Cursor sai closure bị từ chối | BillingSnapshotIT | — |
| AT-130 | Row trùng nhưng nội dung xung đột chặn finalization | BillingSnapshotIT | — |
| AT-131 | Resume snapshot theo cursor lưu bền vững | BillingSnapshotIT | — |
| AT-133 | Race giữa update phí và freeze giữ một policy FROZEN | FeePolicyIT | — |
| AT-139 | Registration đến trước OPEN được phục hồi | BillingInboxIT | — |
| AT-140 | Late OPEN không đổi CLOSED | BillingInboxIT | — |
| AT-144 | VOID giữ số tiền bằng 0 và không thanh toán được sau dueAt | BillingAcceptanceIT | S4 Analytics |
| AT-145 | JSON vượt giới hạn bị từ chối 413 | BillingGatewayIT, GatewayIT | — |
| AT-148 | Archive replay phục hồi event sau khoảng trống binding | BillingMessagingRecoveryIT | — |
| AT-149 | Replay giữ event ID và không lặp hiệu ứng | BillingMessagingRecoveryIT | — |
| AT-155 | Invoice đã PAID giữ nguyên khi resume finalization | BillingPaymentIT | — |
| AT-156 | Worker restart thu hồi claim hết hạn | BillingMessagingRecoveryIT | — |
| AT-157 | Core Billing vẫn khả dụng khi broker dừng | BillingMessagingRecoveryIT | — |
| AT-158 | DEFERRED | — | S3 Accounting thật |
| AT-159 | Nội dung equal-version xung đột bị quarantine | BillingInboxIT | — |

## Bàn giao S3

S3 sở hữu Camel ingress và durable tasks, thao tác từ xa qua Moodle và SOAP Accounting, retry/lease/read-back, replay và reconciliation. Dùng Billing InvoiceOwnership nội bộ có scope `billing.ownership.read`, coi `paymentId` là khóa Accounting bất biến và đối chiếu event `PaymentRecorded.v1` từ Billing outbox. S3 hoàn tất AT-13 phần Camel, AT-158 với Accounting outage thật, cùng AT-14–21 và các AT remote áp dụng. Xác minh chức năng, quyền token và read-back trên Moodle thật trước khi triển khai adapter Moodle. Analytics của AT-59 và AT-144 thuộc S4. SDD mô tả điều kiện cho các sprint kế tiếp. [SDD §32](../sdd/SDD-v2.0.md#32-implementation-roadmap)
