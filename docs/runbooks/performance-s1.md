# Kiểm thử hiệu năng đăng ký S1

Áp dụng SDD §§28.3, 29 và AT-02/25/112, Plan §7 và T-042.

## Kịch bản và cách đo

`CoreAcceptanceIT` chạy k6 OSS 1.8.3 trong Docker với image manifest `sha256:2cd9cd09e4119340a122aaf06f30cf3009c19db23b87954909fba0d3eda58e08`. Gateway chuyển tiếp POST `/api/v1/registrations` đến Enrollment. Luồng dùng xác thực JWT thật, Keycloak cấp service token, Student xác minh định danh và eligibility, rồi Enrollment thực thi giao dịch PostgreSQL. RabbitMQ thật chuyển các sự kiện prepare và publish. Billing chỉ cung cấp và khóa fee policy. JVM dùng các JAR đã đóng gói với `-Xmx256m` cho mỗi tiến trình fixture.

- **Healthy 50**. Năm mươi tài khoản ACTIVE đầu tiên trong manifest khi sắp theo username (`sdu-test-student` và hậu tố `-002` đến `-050`) đăng ký cùng một section mới có 100 chỗ, 3 tín chỉ. Mỗi tài khoản gửi một POST với khóa idempotency riêng. Kỳ đã mở bằng API, section, manifest và fee policy đã được xác nhận trước khi gửi tải. Kỳ có 0 đăng ký và số đếm ghế ban đầu bằng 0. Gate yêu cầu 50 phản hồi 201, 50 hiệu ứng nguyên tử, không lỗi và p95 dưới 2.000 ms.
- **Last seat 100**. Một kỳ độc lập, một section có một chỗ và 3 tín chỉ. Cả 100 tài khoản ACTIVE riêng biệt trong manifest gửi đúng một POST mỗi tài khoản. Gate yêu cầu một 201, 99 `409 SECTION_FULL` và một hiệu ứng đã commit. `EnrollmentInboxIT.RegistrationIT.lastSeat100` giữ khóa ghế trên PostgreSQL và xác nhận lệnh cạnh tranh đang chờ khóa trước khi mở barrier.

Mỗi VU đợi cùng mốc phát tải và kiểm tra thời điểm bắt đầu muộn nhất vẫn trước thời điểm hoàn tất sớm nhất. Gateway giữ giới hạn 10 lệnh đăng ký/phút theo principal. Fixture đăng nhập PKCE trước phép đo và warm-up bằng một đăng ký ở kỳ riêng. Phép đo tính toàn bộ thời gian mỗi POST từ phía k6, gồm vận chuyển, xác minh JWT, Student và PostgreSQL, đến khi nhận xong phản hồi. Cấp user token và đồng bộ downstream bất đồng bộ nằm ngoài mốc đo. Mọi phản hồi và lỗi vận chuyển của lượt đo đều đi vào các percentile. `http_req_duration` cung cấp thêm thống kê HTTP của k6.

Sau mỗi lượt, oracle đọc PostgreSQL để đối chiếu ghế, số đăng ký ACTIVE, số sinh viên có counter, 3 tín chỉ trên mỗi sinh viên thành công, pair state/version, response idempotency, outbox và success audit cùng actor/correlation. Ca tranh ghế còn đòi 99 audit nghiệp vụ mang mã `SECTION_FULL` và không có claim còn sót từ những lần bị từ chối. Các phép thử fault/rollback, credit race, idempotency và closing barrier nằm trong bộ kiểm thử S1 của Enrollment và hạ tầng.

## Môi trường đo

Windows 11 Pro, Intel Core i5-13400F (10 lõi, 16 luồng), RAM host 34.164.101.120 byte. Docker Desktop 4.100.1, Engine Linux/amd64 29.9.3, Compose 5.7.1, 16 vCPU và RAM VM 16.672.219.136 byte. Java Microsoft OpenJDK 21.0.9 và Maven Wrapper 3.9.11. PostgreSQL 16.11, RabbitMQ 4.1.4-management và Keycloak 26.7.0 dùng digest trong [image lock](../../infra/images.lock.env). Enrollment và Student dùng `DriverManagerDataSource` trực tiếp với tài khoản runtime riêng. Gateway fixture nhận HTTP từ Docker host và xác minh JWT của issuer HTTPS qua CA của fixture.

Hai lượt chẩn đoán đầu dùng `max_connections=100` và cấu hình mặc định của Testcontainers PostgreSQL 1.21.4 (`fsync=off`). Fixture nghiệm thu dành 160 kết nối cho burst 100 principal và các tác vụ nền của service, bật `fsync=on` và `synchronous_commit=on`. Oracle kiểm tra hai thiết lập persistence trong database trước khi gửi tải. Giới hạn rate, số VU, tập dữ liệu và ngưỡng p95 giữ theo tiêu chí trên.

## Kết quả lần đo đầu tiên

| Kịch bản | Request | HTTP 201 | `SECTION_FULL` | Lỗi bất ngờ | Lỗi HTTP | Request/s k6 | p50 / p95 / p99 toàn hành trình (ms) | k6 exit |
|---|---:|---:|---:|---:|---:|---:|---|---:|
| Healthy 50 | 50 | 50 | 0 | 0 | 0% | 20,13 | 1.516 / 1.946,80 / 1.975,14 | 0 |
| Last seat 100 | 100 | 1 | 94 | 5 | 99% | 35,72 | 1.895 / 2.257,55 / 2.289,05 | 99 |
| Chẩn đoán Last seat 100 | 100 | 1 | 98 | 1 | 99% | 29,29 | 2.546,5 / 2.874,40 / 2.902,07 | 99 |

Ca tranh ghế có 5 phản hồi `503 DEPENDENCY_UNAVAILABLE`, tương đương 5% lỗi bất ngờ. `http.server.requests` của Enrollment đo lần lượt 50 và 100 request, tổng thời gian xử lý cộng dồn 72,746067 giây và 171,675551 giây. k6 đếm cả 409 và 503 vào tỷ lệ lỗi HTTP. Rate của k6 tính cả thời gian VU đợi mốc phát tải. Cả hai ca đều đạt số request đồng thời yêu cầu theo giao điểm timestamp của các request. T-042 còn mở sau lần đo này.

Lượt chẩn đoán riêng ghi một `503 STUDENT_SERVICE_UNAVAILABLE`. PostgreSQL giữ một đăng ký đã commit, một ghế đã dùng, một counter có 3 tín chỉ và các hiệu ứng đi kèm. Enrollment ghi 100 HTTP request, 99 lỗi HTTP và 234,513939 giây xử lý cộng dồn. Lượt này ghi 0 lỗi persistence có SQLSTATE tại Enrollment.

## Lượt targeted với PostgreSQL ghi bền

| Kịch bản | Request | HTTP 201 | `SECTION_FULL` | Lỗi bất ngờ | Lỗi HTTP | Request/s k6 | p50 / p95 / p99 toàn hành trình (ms) | k6 exit |
|---|---:|---:|---:|---:|---:|---:|---|---:|
| Healthy 50 | 50 | 50 | 0 | 0 | 0% | 19,66 | 1.592 / 1.992,65 / 2.033,65 | 0 |
| Last seat 100 | 100 | 1 | 99 | 0 | 99% | 34,89 | 1.970 / 2.324,45 / 2.360,04 | 0 |

Theo cửa sổ từ request đầu tiên đến phản hồi cuối cùng, throughput là 24,49 và 42,27 request/s. Toàn bộ 50 request của ca healthy cùng đang chờ phản hồi trong 1.005 ms. Ca tranh chỗ có cửa sổ đồng thời 1.225 ms. Enrollment đo 50 request, 0 lỗi HTTP và 74,166435 giây xử lý cộng dồn ở ca healthy. Ca tranh chỗ ghi 100 request, 99 lỗi HTTP và 184,591600 giây xử lý cộng dồn. Hai ca ghi 0 lỗi cấp kết nối PostgreSQL. PostgreSQL đối chiếu đủ 50 và một hiệu ứng commit tương ứng, gồm ghế, tín chỉ, registration, pair state, idempotency, outbox và audit.

## Lượt root đầu tiên

| Kịch bản | Request | HTTP 201 | `SECTION_FULL` | Lỗi bất ngờ | Lỗi HTTP | Request/s k6 | p50 / p95 / p99 toàn hành trình (ms) | k6 exit |
|---|---:|---:|---:|---:|---:|---:|---|---:|
| Healthy 50 | 50 | 50 | 0 | 0 | 0% | 18,99 | 1.705,50 / 2.093,25 / 2.124,65 | 99 |
| Last seat 100 | 100 | 1 | 99 | 0 | 99% | 33,85 | 2.073,50 / 2.412,50 / 2.445,08 | 0 |

Ca healthy vượt ngưỡng p95. `http_req_waiting` p95 đạt 2.075,24 ms. Enrollment đo 50 request, 0 lỗi HTTP và 80,373373 giây xử lý cộng dồn. Ca tranh chỗ đo 100 request với 99 lỗi HTTP nghiệp vụ và 193,445149 giây xử lý cộng dồn. Hai ca ghi 0 lỗi cấp kết nối PostgreSQL.

Enrollment có thể dùng lại service credential còn hạn cho cặp scope đăng ký trong tối đa 30 giây. Khoảng dùng lại chừa 7 giây theo `expires_in` do IAM trả về. Những lần refresh đồng thời dùng chung một lần xin token có giới hạn 2 giây. Mỗi lệnh giữ ngân sách riêng 5 giây và xác minh JWT, định danh, eligibility trước khi mở giao dịch ghi. Student kiểm tra scope, audience và hạn của token trên mỗi request nội bộ. Thời lượng dành cho response token lỗi, rỗng hoặc không có lifetime hợp lệ bằng 0.

## Targeted sau tối ưu preflight

| Kịch bản | Request | HTTP 201 | `SECTION_FULL` | Lỗi bất ngờ | Lỗi HTTP | Request/s k6 | p50 / p95 / p99 toàn hành trình (ms) | k6 exit |
|---|---:|---:|---:|---:|---:|---:|---|---:|
| Healthy 50 | 50 | 50 | 0 | 0 | 0% | 24,15 | 1.196 / 1.533,25 / 1.561,14 | 0 |
| Last seat 100 | 100 | 1 | 99 | 0 | 99% | 40,70 | 1.489,50 / 1.902,60 / 1.944,09 | 0 |

Throughput theo cửa sổ từ request đầu tiên đến phản hồi cuối cùng là 31,87 và 51,12 request/s. Cửa sổ đồng thời tương ứng là 773 ms và 1.054 ms. Enrollment ghi 50 request, 0 lỗi HTTP và 56,018881 giây xử lý cộng dồn ở ca healthy, 100 request, 99 lỗi HTTP và 137,382432 giây ở ca tranh chỗ. Các oracle PostgreSQL và HTTP server metrics đạt. Hai ca ghi 0 lỗi cấp kết nối PostgreSQL.

## Workload trong lượt root T-042 sau tối ưu

| Kịch bản | Request | HTTP 201 | `SECTION_FULL` | Lỗi bất ngờ | Lỗi HTTP | Request/s k6 | p50 / p95 / p99 toàn hành trình (ms) | k6 exit |
|---|---:|---:|---:|---:|---:|---:|---|---:|
| Healthy 50 | 50 | 50 | 0 | 0 | 0% | 24,07 | 1.162 / 1.527,10 / 1.564,22 | 0 |
| Last seat 100 | 100 | 1 | 99 | 0 | 99% | 39,35 | 1.572,50 / 2.002,40 / 2.031,08 | 0 |

Throughput theo cửa sổ request là 31,73 và 49,02 request/s. Hai ca có cửa sổ đồng thời 652 ms và 1.036 ms. `http_req_duration` p95 là 1.473,89 ms và 1.907,93 ms. CoreAcceptanceIT đạt 2/2 qua đối chiếu HTTP metrics và trạng thái PostgreSQL.

## Lượt root T-043

| Kịch bản | Request | HTTP 201 | `SECTION_FULL` | Lỗi bất ngờ | Lỗi HTTP | Request/s k6 | p50 / p95 / p99 toàn hành trình (ms) |
|---|---:|---:|---:|---:|---:|---:|---|
| Healthy 50 | 50 | 50 | 0 | 0 | 0% | 24,20 | 1.182 / 1.521,90 / 1.557,16 |
| Last seat 100 | 100 | 1 | 99 | 0 | 99% | 42,69 | 1.420,50 / 1.797,85 / 1.832,10 |

CoreAcceptanceIT 2/2. Enrollment ghi lần lượt 54,006871 và 134,843569 giây xử lý cộng dồn cùng 0 lỗi cấp kết nối PostgreSQL. Oracle xác nhận các hiệu ứng PostgreSQL khớp số 201. CoreRecoveryIT quan sát cảnh báo outbox ở 60,037 giây.

## Chạy lại

Chạy `./mvnw -B -ntp clean verify` từ root trên Linux, hoặc `.\mvnw.cmd -B -ntp clean verify` trên Windows, với Docker Linux containers. Khi các JAR dịch vụ đã được build, có thể chạy đích hạ tầng bằng `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=CoreAcceptanceIT integration-test failsafe:verify`. Root gate xác minh đầy đủ báo cáo bắt buộc. Kết quả máy đọc được ở `tests/infrastructure/target/performance/{healthy,last-seat}.json`. Hai file `.log` cùng thư mục ghi exit diagnostics đã giới hạn nội dung. Dữ liệu xác thực tạm chỉ được chuyển qua stdin của k6.
