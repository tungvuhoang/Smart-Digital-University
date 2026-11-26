# Bằng chứng thực thi S0/S1

## T-002 — PASS · 2026-11-26

SDD, hồ sơ ADR, constitution và bản mirror, data dictionary, spec, plan, tasks, OpenAPI Catalog/Enrollment, AsyncAPI và hai schema Enrollment đã đồng bộ các quyết định C-01–C-15 và C1/C2/C3/A1/E1. DDL Catalog/Enrollment và bản sao trong plan có `resource_id` cùng deferred check cho claim. Enrollment reference DDL áp giới hạn phí đã duyệt. `tests/infrastructure/pom.xml` cấu hình vị trí tài liệu cho `ConstitutionMirrorTest` và `ReferenceIdempotencyIT`. `AGENTS.md` và `VALIDATION.md` ghi nhận quy phạm và trạng thái kiểm chứng mới.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp clean verify` | 0 | Surefire 1/1, Failsafe 4/4, tổng 5 pass, 0 fail, 0 error, 0 skip. Root reactor và gate số lượng test đạt. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure verify` | 0 | 5 pass, 0 fail, 0 error, 0 skip. |
| `fc.exe /b .specify\memory\constitution.md specs\constitution.md` | 0 | Hai bản giống từng byte. |
| `python -` với trình kiểm tra contract T-002 tại repo root | 0 | Đúng bộ 12 filename và 11 event identity/payload refs, 19 fixtures hợp lệ, 103 ca bị từ chối, 6 canonical hashes, 29 operation REST tham chiếu hợp lệ. Bốn đoạn SQL trong plan khớp file tham chiếu. |
| `check-prerequisites.ps1 -Json -RequireSpec -RequireTasks -IncludeTasks` và đối chiếu tĩnh | 0 | Đúng feature. 14/14 FR có task, 43 task theo thứ tự, 10 ADR, 24 NV và 15 correction được truy vết. |

Môi trường giữ nguyên từ lần T-001 pass. Failsafe chạy PostgreSQL 16.11 và RabbitMQ 4.1.4-management trên Docker Desktop. Hai ca DDL kiểm tra trực tiếp commit thiếu status, commit thiếu resource ID và claim hoàn chỉnh trên PostgreSQL thật, cho Catalog và Enrollment. Surefire kiểm tra byte equality. Báo cáo Maven nằm trong `tests/infrastructure/target/`.

Kiểm tra contract ban đầu phát hiện schema Create/Cancel còn chấp nhận aggregate version chung. Đã ràng buộc về 1/2 theo C-15, sau đó chạy lại kiểm tra schema và root verify. Các gate runtime liên quan audit, replay/idempotency endpoint, metrics và AT nghiệp vụ vẫn thuộc task đã chỉ định. AT-110 đầy đủ, AT-08 phần Billing và AT remote giữ trạng thái chờ theo sprint.

Phân tích lại C1/C2/C3/A1/E1 cho thấy các quyết định đã có nguồn và tiêu chí kiểm chứng, với E1 đầy đủ theo danh sách đã phê duyệt. Còn một điểm theo dõi cho S1: SDD §28.3 cũng yêu cầu các chỉ số registration accepted/rejected, consumer processing failure, queue depth và expired lease; chưa có test đo riêng cho các chỉ số này trong tasks. Không có blocker đối với gate T-002 hoặc việc bắt đầu T-003 khi được chỉ định. `AGENTS.md` và `.specify/` hiện thuộc quy tắc ignore có sẵn, nên các bản cập nhật ở hai đường dẫn đó cần được lưu ý khi đưa tài liệu vào Git.

## T-001 — PASS · 2026-11-26

Docker Desktop 4.100.1, Engine 29.9.3 (Linux amd64, context desktop-linux), Compose v5.7.1, WSL package 3.0.1.0 với kernel WSL 2 6.18.40.1-1. Maven Wrapper và JDK 21 dùng lại từ lần bootstrap trước.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `docker version` trong sandbox | 1 | CLI có sẵn nhưng sandbox bị từ chối truy cập Docker API. |
| `docker version`, `docker compose version`, `wsl --version` với quyền được cấp | 0 | Xác nhận Docker Linux engine, Compose và WSL. |
| `.\mvnw.cmd -B -ntp clean verify` với Docker | 1 | 2 chạy, 1 pass (RabbitMQ), 1 lỗi môi trường (PostgreSQL từ chối `Asia/Saigon`), 0 skip. |
| `.\mvnw.cmd -B -ntp clean verify` sau sửa timezone | 0 | 2 chạy, 2 pass, 0 fail, 0 error, 0 skip. Java 21, Failsafe verify và kiểm tra số lượng test đều đạt. |

Chỉ thay đổi `tests/infrastructure/pom.xml` để chạy JVM Failsafe với UTC, rồi cập nhật ô T-001 và bằng chứng. Hai test xác minh truy vấn PostgreSQL và publish-confirm/read/manual ACK RabbitMQ trên container thật. AT-110 đầy đủ vẫn thuộc các task kiểm tra khởi động và restart sau.

## T-001 — Lần chạy trước khi có Docker · 2026-11-26

Môi trường chạy: Windows 11 amd64, Microsoft OpenJDK 21.0.9+10-LTS dạng ZIP đã kiểm SHA-256, Apache Maven 3.9.11 qua Maven Wrapper 3.3.4. JDK và Maven cache dùng thư mục tạm của phiên.

Thay đổi trong workspace:

- `pom.xml` và `tests/infrastructure/pom.xml` tạo reactor bootstrap, kiểm tra Java 21 và cấu hình Surefire/Failsafe. Failsafe yêu cầu có test. Gate sau Failsafe yêu cầu ít nhất hai kết quả và không có test bị skip.
- `mvnw`, `mvnw.cmd` và `.mvn/wrapper/maven-wrapper.properties` cung cấp Wrapper chính thức, URL phiên bản Maven cố định và SHA-256 của bản phân phối.
- `tests/infrastructure/src/test/java/vn/sdu/infrastructure/FoundationSmokeIT.java` có hai test JUnit 5. `postgresAcceptsQuery` chạy JDBC `SELECT 42` trên `postgres:16.11`. `rabbitmqRoundTrip` kiểm tra publish confirm, body và manual ACK qua durable quorum queue trên `rabbitmq:4.1.4-management`. Đây là các image ứng viên của bootstrap.
- `.gitignore` loại tệp build khỏi Git. `.gitattributes` quy định LF cho `mvnw` và CRLF cho `mvnw.cmd`.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `check-prerequisites.ps1 -Json -RequireTasks -IncludeTasks` | 0 | Xác định `specs/s0-s1` bằng biến môi trường của phiên. |
| `java.exe -version` | 0 | Microsoft OpenJDK 21.0.9+10-LTS. |
| `.\mvnw.cmd -v` | 0 | Maven 3.9.11 chạy bằng JDK 21. |
| `docker version` | 1 | Windows không tìm thấy Docker CLI. Không ghi nhận được phiên bản Docker. |
| `wsl --list --verbose` | 1 | Trả về hướng dẫn sử dụng. Không xác nhận được WSL2. |
| `wsl --status` | 50 | Không xác nhận được WSL2. |
| `.\mvnw.cmd -B -ntp clean verify` trong sandbox | 1 | Wrapper không kết nối được Maven Central. Không có test chạy ở lần này. |
| `.\mvnw.cmd -B -ntp clean verify` với quyền mạng được cấp | 1 | Kiểm tra Java 21 đạt. Mã test biên dịch thành công và Failsafe chạy hai test. Cả hai lỗi khi khởi tạo Docker. |
| `fc.exe /b .specify\memory\constitution.md specs\constitution.md` | 0 | Hai bản constitution giống từng byte tại thời điểm kiểm tra. |

Failsafe ghi nhận **2 test chạy, 0 pass, 0 assertion failure, 2 error, 0 skipped**. PostgreSQL báo `Could not find a valid Docker environment`. RabbitMQ báo lần dò Docker trước đó đã thất bại. Không có container nào khởi động. Báo cáo gốc nằm ở `tests/infrastructure/target/failsafe-reports/`. Maven dừng tại `failsafe:verify` trước khi tới gate đếm kết quả.

AT-110 thuộc phạm vi S0 về tái lập môi trường. Lần chạy T-001 chưa chứng minh bootstrap container hay persistence và chưa xác nhận AT-110. T-001 giữ ô chưa hoàn thành. Điều kiện mở khóa là Docker Desktop với WSL2 hoạt động và cả hai smoke test qua root `clean verify`. T-002 và các task sau đang chờ điều kiện này. Các quyết định của chủ dự án được phê duyệt và sẽ được đồng bộ trong T-002 sau khi T-001 đạt.
