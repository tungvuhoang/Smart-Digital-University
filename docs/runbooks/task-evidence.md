# Bằng chứng thực thi SDU

**Batch C root · FAIL · 2026-12-17.** Maven, checkpoint và launcher đều exit 1. XML tổng hợp ghi 440 tests, một failure, một error dẫn xuất từ guard S1 và zero skip. `FullSystemPerformanceIT` Healthy-50 đạt 50/50 accepted, p95 916,85 ms và overlap 14/14, nhưng chỉ 57/70 task dưới 60 giây. Bảy Moodle ENROL còn PENDING với zero attempt ở cuối quan sát. Last-seat đúng 1/99 và 21/21 task dưới 60 giây, nhưng debit Moodle đầu tiên ở 1.707,92 ms, ngoài cửa sổ đăng ký 1.202,81 ms. Root đối chiếu 574 source paths và 8 JAR với 532 class/resource khớp. Project Owner đã duyệt amendment S5-DEC-02 cho lượt xác minh tiếp theo. [Root XML](../../logs/s5-batch-c/20261216T161338537Z-10624/root-verify.summary.xml) · [RCA](../../logs/s5-batch-c/20261216T161338537Z-10624/t097-root-failure.md) · [JAR](../../logs/s5-batch-c/20261216T161338537Z-10624/root-jar-integrity.log).

**Batch C PASS · 2026-12-17**. Root Maven exit 0, 442 JUnit, 18 Vitest và 15 Playwright, zero failure/error/skip. Kiểm tra SHA-256 574 source paths và 8 JAR. [Root XML](../../logs/s5-batch-c/20261217T044341431Z-14428/root-verify.summary.xml) · [Gate summary](../../logs/s5-batch-c/20261217T044341431Z-14428/batch-c-gates.json).

Root Healthy-50 đạt 50/50, p95 950,31 ms và 70/70 durable SUCCESS dưới 60 giây. Last-seat đạt 1/99 và 21/21 dưới 60 giây. Hai cửa sổ đạt overlap 14/14, gồm AT-02/25/112/113. AT-111/160 ghi 125 archive receipts, zero known missing effects và same-key response. Job lấy mẫu lease bổ sung bị lỗi phân giải đường dẫn PowerShell trong checkpoint PASS. RCA giữ mẫu lease từ lượt chẩn đoán trên cùng runtime và đối chiếu audit, queue snapshots cùng Moodle access log của full root. Đường dẫn sampler được truyền tuyệt đối cho lần sử dụng sau. [Performance](../../logs/s5-batch-c/20261217T044341431Z-14428/verified-per-window.json) · [Recovery](../../logs/s5-batch-c/20261217T044341431Z-14428/recovery-report/results.json) · [RCA](../../logs/s5-batch-c/t097-dec02-dispatch-rca.md) · [Observer log](../../logs/s5-batch-c/batch-c-root-reverify-20261217T044341028Z.observer.log).

**Batch C root recheck · FAIL · 2026-12-17.** Maven và checkpoint exit 1 sau 144 JUnit, một failure và zero skip trong các suite đã chạy. `EnrollmentInboxIT$RegistrationIT.lastSeat100` trả một 201, 98 `SECTION_FULL` và một `DEPENDENCY_UNAVAILABLE`. Log của request lỗi ghi `BindException`, `sqlState=null`, trong đường mở kết nối PostgreSQL của fixture `DriverManagerDataSource`. Enrollment khớp SHA-256 55/55 file với lượt root trước, nơi suite này đạt. Các module sau Enrollment chưa chạy nên guard JAR không có đủ tám artifact. Root frontend install/build và Vitest 18/18 đã đạt. Giữ kết quả lỗi, xác minh lại toàn module trên snapshot cùng nguồn trước lượt root mới. [Root XML](../../logs/s5-batch-c/20261217T043655691Z-4476/root-verify.summary.xml) · [Last-seat XML](../../logs/s5-batch-c/20261217T043655691Z-4476/verify-src/services/enrollment/target/failsafe-reports/TEST-vn.sdu.enrollment.adapters.messaging.EnrollmentInboxIT$RegistrationIT.xml) · [Root log](../../logs/s5-batch-c/20261217T043655691Z-4476/root-verify.log).

**Enrollment recheck · PASS.** Snapshot đối chiếu SHA-256 với lượt root lỗi chạy `mvnw.cmd -B -ntp -o -Dmaven.repo.local=D:/DevTools/Maven/repository -pl services/enrollment -am clean verify`. Exit 0, 86 IT + 17 unit, zero failure/error/skip và test Last-seat đúng 1/99. Lỗi bind socket chưa tái hiện trên cùng mã với PostgreSQL và RabbitMQ thật. Kiểm tra Windows sau lỗi ghi 2.551 socket `TIME_WAIT` trên dải 16.384 cổng TCP động, chưa xác nhận cạn cổng toàn host tại thời điểm lỗi. Chạy root clean verify lại từ đầu. [Lệnh](../../logs/s5-batch-c/enrollment-bind-recheck-20261217T044120072Z/command.txt) · [JUnit summary](../../logs/s5-batch-c/enrollment-bind-recheck-20261217T044120072Z/summary.json) · [Last-seat XML](../../logs/s5-batch-c/enrollment-bind-recheck-20261217T044120072Z/verify-src/services/enrollment/target/failsafe-reports/TEST-vn.sdu.enrollment.adapters.messaging.EnrollmentInboxIT$RegistrationIT.xml).

## T-097 — Xác minh amendment S5-DEC-02 · 2026-12-17

**IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING.** `S5PerformanceWindow.java` dùng debit audit đã commit của reference Moodle ENROL để nhả barrier Last-seat. `tests/performance/s5-workload.md` và S5 plan ghi lịch đã duyệt. Healthy-50 giữ lịch và workload cũ. Hai lượt chạy tuần tự `verify-amended-performance.ps1`, mỗi lượt gọi Maven Wrapper `-pl tests/infrastructure -Dit.test=FullSystemPerformanceIT integration-test failsafe:verify@infrastructure-integration-tests` với pin candidate và real Compose/Keycloak, PostgreSQL, RabbitMQ, Moodle `-03` cùng Accounting simulator. Exit 0 ở cả hai lượt, mỗi lượt 1 IT + 39 unit, zero failure/error/skip, SHA-256 574/574 source paths. JAR chạy targeted khớp 532/532 class/resource so với root trước, giữ executable artifacts đã kiểm và tái sử dụng 5 IT + 39 unit core regression theo source scope. [Cấu hình và SHA-256 trước chạy](../../logs/s5-batch-c/t097-dec02-verification-20261217T035324052Z/t097-dec02-amended-workload.sha256.csv) · [Core regression](../../logs/s5-batch-c/t097-patched-regression-20261216T104613912Z/summary.txt)

| Lượt | Healthy-50 | Last-seat-100 | Overlap |
| --- | --- | --- | --- |
| 1 | 50/50 accepted, p95 1.052,15 ms, 70/70 dưới 60 giây | 1/99, 21/21 dưới 60 giây | 14/14 cả hai cửa sổ |
| 2 | 50/50 accepted, p95 1.303,40 ms, 70/70 dưới 60 giây | 1/99, 21/21 dưới 60 giây | 14/14 cả hai cửa sổ |

Cả hai lượt bao phủ AT-02/25/112/113 và ghi đủ 5/5/10, core commit đến durable SUCCESS, DB/event/audit effects, zero DB connection rejection và ACTIVE → RETRYING → SUCCESS với Moodle read-back. Debit lead Last-seat xảy ra trước request đăng ký đầu tiên khoảng 759 ms và 767 ms. [Lượt 1](../../logs/s5-batch-c/t097-dec02-candidate-20261217T035324052Z-1-20261217T035324303Z/verified-per-window.json) · [Lượt 2](../../logs/s5-batch-c/t097-dec02-candidate-20261217T035324052Z-2-20261217T040238921Z/verified-per-window.json)

RCA xác nhận điểm nghẽn trước debit và cơ chế tranh chấp bốn lease Moodle giữa worker và read-only reconciliation. Full root lỗi ghi 531 REST HTTP 200 ở giây 35–75, trong khi 15 attempt giao với đoạn này có cận trên 120 REST calls. Lượt chẩn đoán với lịch gốc thấy reconciliation giữ cả bốn lease sau warm-up, Healthy có 149 mẫu backlog và một mẫu lock wait, Camel zero OOM và CPU quota throttling. Full root cũ thiếu telemetry lease theo tick nên chưa thể quy toàn bộ các task zero-attempt cho một nguyên nhân duy nhất. Giữ raw failure, lượt compile exit 1 trước đo, lượt chẩn đoán và cả hai lượt targeted. [RCA và evidence](../../logs/s5-batch-c/t097-dec02-dispatch-rca.md)

## T-100 — Demo bốn vai trò

**IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING · 2026-12-16.** Các cảnh Student, Academic, Finance, System và Analytics chạy trên fixtures synthetic độc lập, dùng Gateway và Keycloak thật. Fault Moodle, SOAP read-back và coordinated restore dùng evidence cùng candidate ở T-097/T-098. Maven exit 0, 7/7 IT và 39/39 unit, Playwright 12/12, zero failure/error/skip, SHA-256 source 574/574. Ghi 12 WebM 800×450, giải mã từng file, xem contact sheet frame cuối và kiểm hash. Gitleaks metadata/XML exit 0. Media giữ trong thư mục ACL riêng. [Demo runbook](s5-acceptance.md) · [Lệnh](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/command.txt) · [Recordings](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/recordings-manifest.json) · [Browser summary](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/media-and-browser.summary.txt).

## T-099 — Reproducible deployment

**IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING · 2026-12-16.** Pinned Moodle bootstrap lặp giữ SHA-256 fixture manifest và qua năm REST functions, hai course, quyền giới hạn và membership read-back. Project Compose mới xác minh per-owner migrations, realm import/validation, seed, private ports, readiness và remotes. Broker healthy thuộc volume riêng. `ComposeSmokeIT,RestartPersistenceIT,FoundationSmokeIT,AnalyticsOperationsIT` exit 0, 10/10 IT và 39/39 unit, zero failure/error/skip và source 573/573. Restart giữ issuer, hàng DB, durable broker delivery và Accounting receipts. Analytics bảo toàn readiness và freshness policy. CI workflow đã đối chiếu pin scanner và Maven entry point, working copy không có remote để chạy hosted. [Runbook](bootstrap.md#s5-isolated-deployment) · [CI](ci-verification.md) · [Bootstrap UTC receipt](../../logs/s5-batch-c/t099-moodle-repeat-bootstrap.log) · [Compose broker](../../logs/s5-batch-c/t099-candidate-compose-broker.json) · [Lệnh](../../logs/s5-batch-c/t099-deployment-20261216T152918532Z/command.txt) · [JUnit summary](../../logs/s5-batch-c/t099-deployment-20261216T152918532Z/summary.txt).

## T-098 — Security và runtime pin remediation

**S5-DEC-03 · IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING · 2026-12-17.** `apps/web/package.json` và `package-lock.json` ghim Vitest 4.1.12 và `@vitest/mocker` 4.1.12. Lockfile đổi tám package dev trong nhóm Vitest, giữ 74 package entries còn lại. Ba file production build trùng SHA-256 với build trước bản vá. `npm ci`, production/full `npm audit`, `npm test` và `npm run build` đều exit 0. Cả hai audit có zero findings, Vitest 18/18, zero failure/skip/todo. Gitleaks quét manifest và nội dung lockfile, exit 0. Hai advisory Moderate đã được vá trong dependency tree này. [Lock và audit](../../logs/s5-batch-c/t098-dec03-20261217T041223097Z/lock-audit-scope.json) · [Vitest](../../logs/s5-batch-c/t098-dec03-20261217T041223097Z/unit.summary.txt) · [Build comparison](../../logs/s5-batch-c/t098-dec03-20261217T041223097Z/web-build-byte-comparison.json) · [GHSA-82fw-gwwq-j7x9](https://github.com/advisories/GHSA-82fw-gwwq-j7x9) · [GHSA-qxg6-89mg-rqv8](https://github.com/advisories/GHSA-qxg6-89mg-rqv8).

Playwright và real Compose/Foundation smoke exit 0, 9 IT + 39 unit, 15/15 Playwright trong tám XML và zero failure/error/skip. Các suite chạy Chromium, Gateway và Keycloak thật. Giữ evidence IAM, isolation, archive/recovery và image scan của T-098 cùng evidence deployment T-099 và recordings T-100 theo kiểm tra source scope. [Lệnh targeted](../../logs/s5-batch-c/t098-dec03-playwright-20261217T041223097Z-20261217T041334064Z/command.txt) · [Playwright](../../logs/s5-batch-c/t098-dec03-20261217T041223097Z/playwright-receipt.json) · [Composite T-098](../../logs/s5-batch-c/t098-security-composite.json) · [Đối chiếu các snapshot](../../logs/s5-batch-c/t097-session-resume-targeted-scope.json).

**ĐANG XÁC MINH REMEDIATION · 2026-12-16.** Project Owner đã phê duyệt cập nhật pin runtime có exposure đã xác minh và chạy lại các gate chịu ảnh hưởng. PostgreSQL 16.11 đang chạy khớp advisory CVE-2026-2006 (8.8), ảnh hưởng giả định cách ly của những role cùng instance. Các bản vá bổ sung trên nhánh 16, gồm CVE-2026-120150/120151, có trong 16.16. Pin Compose/Testcontainers và Moodle DB chuyển sang PostgreSQL 16.16, OCI index digest `sha256:dd87c419ad69e8562b03fd781b009f1c3c8bc23e01aa3b95621b7397385691f8`. Registry chưa có tag 16.17 trong lần tra cứu. Lab kiểm lại dùng project `sdu-s5-c-20261216-02`, cổng 18884 và volumes riêng. T-097 đã qua targeted trên pin cũ và cần xác minh lại trên candidate đã vá. [Advisory PostgreSQL](https://www.postgresql.org/support/security/CVE-2026-2006/) · [Release 16.16](https://www.postgresql.org/docs/release/16.16/) · [Runtime 16.11](../../logs/s5-batch-c/t098-postgres-runtime-version.txt) · [Registry manifest 16.16](../../logs/s5-batch-c/t098-postgres-16.16-registry.json).

`npm audit --omit=dev` exit 0 và zero finding. `npm audit` exit 1 với hai package moderate, `vitest` và `@vitest/mocker` 4.1.2. Cả hai advisory yêu cầu cấu hình standalone plugin và kết nối được vào dev server. Vite config hiện tại và lệnh `vitest run src` giữ phạm vi batch test. 18/18 Vitest, zero failure/skip. 4.1.12 là bản backport bao phủ cả hai advisory. S5-DEC-03 vẫn cần disposition nếu advisory còn mở trước T-101. [Audit full](../../logs/s5-batch-c/t098-npm-full.json) · [GHSA-82fw-gwwq-j7x9](https://github.com/advisories/GHSA-82fw-gwwq-j7x9) · [GHSA-qxg6-89mg-rqv8](https://github.com/advisories/GHSA-qxg6-89mg-rqv8).

Gitleaks pin CI quét 42 commit, exit 0. Scan evidence ban đầu đánh dấu 20 `resourceKey` là API key. Từng giá trị đã đối chiếu với đúng payment UUID trong workload inventory. Rescan biểu diễn JSON tái dựng được exit 0. Docker Scout yêu cầu đăng nhập. Trivy 0.77.0 được xác minh checksum và quét năm runtime image. OSV tra 215 Maven coordinates và ghi 24 advisory. Keycloak 26.7.0 có CVE-2026-18963, mốc vá 26.7.2. Các package CVE còn cần disposition theo phạm vi sử dụng. Lab xác minh không có AVX-512 VBMI, Moodle Apache đang dùng PHP 8.3.37 và danh sách loaded module không có `http2_module`. [Gitleaks proof](../../logs/s5-batch-c/t098-gitleaks-false-positive-proof.json) · [OSV inventory](../../logs/s5-batch-c/t098-maven-osv-complete.json) · [Trivy Keycloak](../../logs/s5-batch-c/t098-image-4.trivy.json) · [Keycloak 26.7.2 release](https://www.keycloak.org/2026/08/keycloak-2672-released).

PostgreSQL 16.16 qua `DatabaseIsolationIT,FoundationSmokeIT`, Maven exit 0, 6/6 IT và 39/39 unit với zero failure/error/skip. Xác minh CONNECT/DDL denial, Flyway migrate/validate và bootstrap lặp. Snapshot khớp 573/573 và 8/8 JAR giữ SHA-256, với delta hai file pin đã đối chiếu riêng. Trivy đã tạo báo cáo lớp image mới. [Lệnh](../../logs/s5-batch-c/t098-postgres-isolation-20261216T081127145Z/command.txt) · [XML DB](../../logs/s5-batch-c/t098-postgres-isolation-20261216T081127145Z/TEST-vn.sdu.infrastructure.DatabaseIsolationIT.xml) · [Image scan](../../logs/s5-batch-c/t098-postgres-patched.trivy.json).

CVE-2026-110932 ảnh hưởng tài nguyên theme Keycloak mà Gateway chuyển tiếp tại `/resources/**`. Candidate ghim image Keycloak 26.8.3 và quay.io OCI digest `sha256:d4b6ba7b426d96b94d4b47d631d6eaa435c86a4857785491522aec92c51bc222`. Moodle 4.5.16 phục vụ REST và giao diện fixture. Security release 4.5.17 vá CVE-2026-149802 ở REST ghi dùng cookie và CVE-2026-149805 ở TinyMCE. ESB vẫn gọi REST bằng service token, với đúng năm hàm và policy cũ. Bootstrap ghim Moodle v4.5.17 tại commit `9bf85a81cca25af2547355ad8950c40118567833`, fixture report yêu cầu `4.5.17 (Build: 20261207)`. Project kiểm cuối dùng cổng loopback 18885 và volumes riêng. [Keycloak advisory](https://access.redhat.com/security/cve/cve-2026-110932) · [Keycloak 26.8.3](https://www.keycloak.org/2026/12/keycloak-2683-released) · [Moodle 4.5.17](https://moodledev.io/general/releases/4.5/4.5.17) · [Advisory Moodle](https://rescuephp.com/news/moodle-msa-26-0063-0068-advisories-published-tinymce-stored-xss-rest-csrf-phpspr) · [Tag commit](../../logs/s5-batch-c/t098-moodle-4.5.17-tag.txt).

Trivy trên Keycloak 26.8.3 exit 0, zero Critical, một High CVE-2026-91403 về CA trust store. `KeycloakIT,FoundationSmokeIT` qua 3/3 IT và 39/39 unit, Maven exit 0, zero failure/error/skip, snapshot 573/573 và 8/8 JAR giữ SHA-256. [Trivy](../../logs/s5-batch-c/t098-keycloak-patched.trivy.json) · [JUnit Keycloak](../../logs/s5-batch-c/t098-keycloak-pin-20261216T081942652Z/TEST-vn.sdu.infrastructure.KeycloakIT.xml) · [JAR provenance](../../logs/s5-batch-c/t098-keycloak-pin-20261216T081942652Z/source-equivalence.txt).

**T-098 — RabbitMQ, cần quyết định Project Owner.** GHSA-9h6g-46wc-m2f5 (High) bao gồm RabbitMQ 4.1.4 và áp dụng cho kết nối AMQP 0-9-1 đã xác thực. Các service SDU dùng AMQP 0-9-1 và có credential broker riêng. Broker private giới hạn đối tượng truy cập, còn rủi ro cạn tài nguyên từ một kết nối đã xác thực ảnh hưởng availability của các owner dùng chung broker. Các tag Docker Hub 4.1.17-management và 4.2.12-management không có trong lần kiểm. Image 4.4.2-management có digest `sha256:55a4d0c7057da93a9888eaba861745a673c863b6fd161e2bb01f0de4802c1df5`. SDD §25.7 và ADR S4-D04-A quy định RabbitMQ 4.1.4, packaged Ra 2.16.13 và một consistent query cho cả ready/unacked. Cần Owner phê duyệt amendment cho pin mới và giữ nguyên oracle observer trên lab với volumes mới. Giữ các lượt đang chạy và hoãn lần đo mới đến khi chốt broker candidate. [Advisory RabbitMQ](https://github.com/rabbitmq/rabbitmq-server/security/advisories/GHSA-9h6g-46wc-m2f5) · [SDD §25.7](../sdd/SDD-v2.0.md#257-dashboard-freshness) · [S4-D04-A](../adr/sdd-v2.0-s4-analytics-frontend-decisions.md#s4-d04-a--quorum-depth-observation) · [Manifest 4.4.2](../../logs/s5-batch-c/t098-rabbitmq-4.4.2-management-registry.txt).

Lượt security trên snapshot pin cũ hoàn tất với Maven exit 0, 31/31 IT và 39/39 unit trong 26 XML, zero failure/error/skip. Phạm vi gồm IAM/Gateway, database và RabbitMQ isolation, replay/reconciliation, archive, Moodle/SOAP và browser foundation. Runner exit 1 ở bước so với working tree vì remediation đã cập nhật `moodle-bootstrap.md` trong khi snapshot cũ còn chạy. Đã kiểm độc lập 573/573 SHA-256 trên snapshot và giữ chứng cứ 8/8 JAR. Lượt này là evidence pin cũ. [Lệnh](../../logs/s5-batch-c/t098-security-20261216T075944120Z/command.txt) · [Maven exit](../../logs/s5-batch-c/t098-security-20261216T075944120Z/maven.exit.txt) · [Tổng XML](../../logs/s5-batch-c/t098-security-20261216T075944120Z/old-pin-xml-summary.json) · [Source](../../logs/s5-batch-c/t098-security-20261216T075944120Z/source-snapshot-recheck.txt) · [Kiểm kê S3/A/B 18/18](../../logs/s5-batch-c/protected-after-additional-pins.txt).

Project Owner đã duyệt amendment RabbitMQ 4.4.2-management. Image ghim đã xác minh `rabbitmqctl version` = 4.4.2 và `ra.app` = 3.2.0. SDD §25.7, ADR S4-D04-A, image lock và version matrix đã ghi pin mới. Broker test dùng container/volume mới. Kiểm kê S3/A/B giữ 18/18 dòng, đã ghi inventory 12 dòng cho hai fixture Batch C trước remediation RabbitMQ. Trivy image exit 0, zero Critical và ba High ở lớp image. [Phiên bản thực tế](../../logs/s5-batch-c/t098-rabbitmq-runtime-version.txt) · [Image scan](../../logs/s5-batch-c/t098-rabbitmq-patched.trivy.json) · [Inventory C](../../logs/s5-batch-c/protected-c-pre-rabbit-remediation.txt).

Lượt broker đầu trên 4.4.2 exit 1. Foundation 2 pass và RabbitTopology 6 pass, observer trả 503 khi đọc queue trống. Ra 3.2.0 yêu cầu callback MFA tại `consistent_query/3`. Observer dùng MFA cố định với cùng hàm đếm, identity validation, timeout và một consistent query. Lượt kiểm lại exit 0 với 1/1 observer IT, 39/39 unit và SHA-256 source 573/573, xác minh unauthorized probes, ready/unacked, NACK, ACK, restart, timeout và missing queue theo oracle cũ. [Lượt lỗi và topology](../../logs/s5-batch-c/t098-broker-remediation-20261216T102025662Z/verify.log) · [Observer XML](../../logs/s5-batch-c/t098-observer-ra-mfa-20261216T102435661Z/TEST-vn.sdu.infrastructure.AnalyticsQuorumObserverIT.xml) · [Ra 3.2.0 API](https://github.com/rabbitmq/ra/blob/v3.2.0/src/ra.erl).

Moodle 4.5.17 bootstrap exit 0 trên project `sdu-s5-c-20261216-03`, năm REST functions, hai course, kiểm giới hạn quyền và read-back đạt trước/sau restart. Project `-02` đã bootstrap Moodle 4.5.16 trên PostgreSQL 16.16, sau đó lượt kiểm trả exit 1 ở assertion phiên bản do verifier đã chốt pin 4.5.17 trong lúc bootstrap. Evidence và volumes của cả hai project được giữ. [Fixture 4.5.17](../../logs/s5-batch-c/fixture-03/t090-moodle-lab.log) · [Fixture trước đó](../../logs/s5-batch-c/fixture-02/t090-moodle-lab.log).

Lượt recovery candidate đầu khôi phục tám database và xác minh identity/fence trước khi guard volume rỗng dừng restore broker. Image 4.4.2 có `.wget-hsts` tại mount point, Docker copy file này vào volume mới khi tạo container. Image 4.1.4 có mount point rỗng. Chỉ project đích restore dùng Compose overlay `volume.nocopy: true`. Giữ kiểm project ownership, target chưa chạy, volume rỗng và matching broker node/version trước/sau restore. Đường benchmark và Compose deployment thông thường không dùng overlay này. [Lượt lỗi](../../logs/s5-batch-c/t098-candidate-security-20261216T105341606Z/verify.log) · [Inventory copy-up](../../logs/s5-batch-c/t098-rabbit-restore-volume-copyup-rca.txt).

**IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING · 2026-12-16.** Recovery retry Maven exit 0, 1/1 IT và 39/39 unit, zero failure/error/skip. AT-111 xác minh 56 artifacts, tám DB, chín bindings, 125 archive receipts, cohort khớp và zero known missing effects. RPO quan sát 30,246 giây, RTO 268,618 giây. AT-160 khôi phục coordinated set B, giữ đúng một ledger row và kết quả same-key. Composite gate đối chiếu 73 JUnit đã đạt trong lượt trước với recovery XML mới, tổng 35/35 IT và 39/39 unit. Chứng minh delta chỉ nằm trong constructor được gọi bởi `RecoveryRehearsal` và tài liệu evidence. T-097 giữ hai snapshot hash 573/573 và cùng pin runtime. [Recovery XML](../../logs/s5-batch-c/t098-recovery-nocopy-20261216T113934848Z/TEST-vn.sdu.infrastructure.RecoveryCheckpointIT.xml) · [Recovery summary](../../logs/s5-batch-c/t098-recovery-nocopy-20261216T113934848Z/recovery-report/results.json) · [Composite](../../logs/s5-batch-c/t098-security-composite.json) · [T-097 scope](../../logs/s5-batch-c/t097-post-recovery-source-scope.txt).

**Kiểm kê runtime trước lượt S5-DEC-03.** Trivy RabbitMQ 4.4.2 ghi ba package findings High cùng CVE-2026-136270, đường local privilege trong image. Broker AMQP roles không có quyền shell/container. Keycloak scan còn High về trust store và hai realm thực tế có `reset_password_allowed=false`. Gitleaks candidate source exit 0. Scope và kết quả kiểm hai advisory Vitest được ghi trong mục S5-DEC-03 ở trên. [RabbitMQ OS inventory](../../logs/s5-batch-c/t098-rabbitmq-os-privileged-files.txt) · [Keycloak realm flags](../../logs/s5-batch-c/t098-keycloak-reset-password-runtime.txt) · [Source scan](../../logs/s5-batch-c/t098-candidate-source-scan.log).

## T-097 — S5 Batch C preflight và workload fixture

**IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING · 2026-12-16.** Project Owner cho phép hoàn thiện cadence canary, seed và timing trong T-097 theo S5-DEC-02. [Quyết định](../../specs/004-s5-system-verification/plan.md#6-governance-và-quyết-định) · [Cấu hình workload](../../tests/performance/s5-workload.md).

**Preflight.** Project Owner đã chỉ thị Batch C tại `9a7eac1c4854b7d75daad7d8abc3237b724d91a8` và phê duyệt Docker lab cách ly với dữ liệu tổng hợp theo S5-DEC-01. `git status --short` rỗng ở preflight. Hai bản Constitution 2.4.0 cùng SHA-256 `A1F62E34983769043A190CD127A8FFE77606ED2A5B85BD3E0334CCC1246F0752`. Checklist planning 11/11. Đối chiếu XML và exit markers của hai checkpoint trước. Batch A có 440/440 JUnit và Batch B có 441/441 JUnit, cả hai exit 0 và zero failure/error/skip. [Batch A XML](../../logs/s5-batch-a/20261215T085100666Z-15700/root-verify.summary.xml) · [Batch B XML](../../logs/s5-batch-b/20261216T021132746Z-16420/root-verify.summary.xml).

Manifest T-090 ghi fixture Moodle hai course, bốn vai trò và mẫu tham chiếu 5/5/10. S5-DEC-02 bổ sung cadence bốn vai trò, seed cụ thể và lịch kích hoạt background/remote cho AT-02/25/112/113 theo cùng oracle. [Plan §2](../../specs/004-s5-system-verification/plan.md#2-full-system-concurrent-performance) · [Manifest T-090](../../logs/s5-batch-a/t090-environment.json).

**Môi trường và integrity.** Docker Linux 29.9.3, Compose 5.7.1, 16 CPU và 15,5 GiB RAM. Workspace D: còn 59,3 GiB, C: còn 4,8 GiB, filesystem Docker báo 951 GiB khả dụng. Kiểm lại 568 path từ manifest Batch B với baseline và snapshot. 564/568 trùng byte. Bốn delta là `backup-restore.md`, `task-evidence.md`, `acceptance-traceability.md` và `tasks.md`. Đối chiếu 8/8 JAR Batch B với digest đã lưu, launcher và 532 class/resource. [Docker preflight](../../logs/s5-batch-c/docker-preflight.txt) · [Kiểm kê fixture S3/A/B](../../logs/s5-batch-c/protected-before.txt) · [Source equivalence](../../logs/s5-batch-c/baseline-source-equivalence.csv) · [JAR integrity](../../logs/s5-batch-c/baseline-jar-integrity.txt).

**Fixture Batch C.** `infra/verify-s5-moodle-lab.ps1` dùng Moodle source đã pin và project mới `sdu-s5-c-20261216-01`, cổng `127.0.0.1:18883`, riêng network và volumes cho DB/data. Exit 0 sau khi kiểm năm REST functions thật, permission-filtered read-back, enrol/unenrol và restart. Kiểm kê trước và sau restart khớp 18/18 dòng về container, trạng thái, start time, mount, network và volume của S3/A/B. [Bootstrap và restart](../../logs/s5-batch-c/fixture-01/t090-moodle-lab.log) · [Kiểm kê lại S3/A/B](../../logs/s5-batch-c/protected-after-moodle.txt).

Lượt compile red exit 1 vì chưa có fixture full-system, compile green exit 0. `npm ci` và `npm run build` exit 0. Targeted đầu tiên gồm 39/39 unit và 1 IT lỗi, exit 1 ở Vite HTTPS trước khi phát tải. Node resolve `localhost` ưu tiên IPv6, Java ưu tiên IPv4. Sửa bind loopback của Vite trong fixture, giữ nguyên SHA-256 cấu hình benchmark. [Compile red](../../logs/s5-batch-c/t097-red-20261216T053939998Z/verify.log) · [Targeted run 1](../../logs/s5-batch-c/t097-full-20261216T054951046Z/verify.log) · [Loopback RCA](../../logs/s5-batch-c/t097-vite-loopback-rca.txt) · [Workload SHA-256](../../logs/s5-batch-c/t097-frozen-workload.sha256.txt).

Lượt đo đầu exit 1. Healthy-50 có 50/50 HTTP 201, p50/p95/p99 1.119,38/1.474,31/1.527,82 ms và 70/70 task dưới 60 giây, gồm 20/20 của mẫu 5/5/10. Last-seat-100 có 1 HTTP 201, 99 `SECTION_FULL`, p50/p95/p99 1.650,77/2.008,34/2.050,51 ms, delta đúng một ACTIVE/ghế/event/audit và ba credits, 99 rejection audits và zero rejected business effects. Cả hai có zero unexpected HTTP hoặc PostgreSQL connection rejection. Evidence Healthy thiếu Accounting ledger overlap. Lead Accounting attempt bắt đầu lúc 06:01:36.211582Z, commit ledger lúc 06:01:38.633694Z sau request đăng ký cuối lúc 06:01:37.606791Z. Last-seat lead Accounting đã warm và có khoảng 291 ms từ attempt tới ledger commit. Bổ sung một payment warm-up riêng qua canonical path trước các cửa sổ, giữ cadence, seed đo, cohort và ngưỡng. [JUnit và raw evidence](../../logs/s5-batch-c/t097-full-20261216T055517885Z/verify.log).

Last-seat có bốn Moodle REST requests bắt đầu trong giây 06:02:23Z và hoàn tất lúc 06:02:25.218–25.235Z. Collector cũ cắt ở response đăng ký cuối lúc 06:02:24.859365Z nên bỏ qua các request đang xử lý. Collector mới dùng cả giây bắt đầu và thời điểm log kết thúc để chứng minh overlap ngay trong cửa sổ đăng ký. Fault đầu xác nhận registration core ACTIVE nhưng hết thời gian quan sát RETRYING khi dừng container. Lab đã khôi phục Moodle. Lượt kế tiếp pause đúng Moodle web của Batch C để giữ DNS/route, ghi từng trạng thái durable trong fault window và giữ assertion RETRYING, SUCCESS và read-back sau unpause. [Moodle HTTP timeline đã lọc](../../logs/s5-batch-c/t097-full-20261216T055517885Z/moodle-http-last-seat-redacted.log).

Lượt Accounting đã warm-up chứng minh đủ 14/14 điều kiện overlap ở mỗi lượt. Healthy-50 có 50/50 accepted, p95 1.055,73 ms. Last-seat-100 đúng 1/99, p95 1.378,98 ms. Fault Moodle ghi core ACTIVE, RETRYING với `MOODLE_TIMEOUT` và SUCCESS/read-back sau khi unpause. JUnit exit 1 ở phép đo AT-113 vì collector dùng `xmin` hiện tại của task row và chỉ đếm 33/70 dưới 60 giây. Đối chiếu log sau commit với cùng correlation cho thấy một task chuyển SUCCESS lúc 06:14:11.541082Z trong khi collector lấy commit cập nhật row lúc 06:15:24.184996Z. `WorkerStore` cập nhật lease trên task SUCCESS khi đối soát định kỳ. Collector đã chuyển sang `pg_xact_commit_timestamp` của audit row bất biến ghi cùng giao dịch chuyển SUCCESS và vẫn lưu cả timestamp cập nhật task row. Cần lượt kiểm lại có audit commit trực tiếp để nghiệm thu AT-113. [JUnit](../../logs/s5-batch-c/t097-full-20261216T060730804Z/verify.log) · [Đối chiếu correlation và commit](../../logs/s5-batch-c/t097-full-20261216T060730804Z/camel-healthy-timing-rca.csv) · [Cùng cấu hình đo](../../logs/s5-batch-c/t097-warmed-workload.sha256.txt).

Lượt đo bằng audit commit có 70/70 Healthy task dưới 60 giây và 20/20 mẫu tham chiếu. Healthy-50 accepted 50/50, p95 1.486,53 ms. Last-seat-100 đúng 1/99, p95 1.071,23 ms và 21/21 task dưới 60 giây. JUnit exit 1 vì Catalog hoàn tất trước khi cohort đăng ký bắt đầu ở cả hai lượt. Healthy Catalog commit 06:26:41.234470Z và cohort bắt đầu 06:26:41.604276Z. Last-seat Catalog commit 06:27:26.693431Z và cohort bắt đầu 06:27:26.895208Z. Trong Last-seat, hai Moodle debit gần nhất bắt đầu trước cohort và HTTP access chồng lấp. Lượt kế tiếp gửi Catalog prepare cùng barrier với registration để tạo thêm tải Catalog trong chính cửa sổ cần kiểm, và xác minh interval ESB bằng debit và audit commit SUCCESS của task trong inventory. Evidence lượt invalid giữ nguyên và AT-113 vẫn cần cùng lượt đạt đủ overlap. [Lượt audit commit](../../logs/s5-batch-c/t097-audit-20261216T061929219Z/verify.log).

Lượt có Catalog phát cùng barrier đạt 50/50, p95 977,75 ms, 70/70 dưới 60 giây và Last-seat đúng 1/99. Last-seat có đủ overlap. Healthy ghi Catalog prepare HTTP từ 06:36:25.633229Z tới 06:36:25.882794Z trong cửa sổ registration 06:36:25.626152Z–06:36:26.627868Z. Gate cũ chỉ nhìn mốc Catalog terminal và Billing invoice issue, hai mốc kết thúc lúc 06:36:26.806854Z và 06:36:26.708071Z. Lượt kế tiếp lấy thêm audit commit của Catalog prepare command, fee freeze và Billing verified snapshot để xác định từng bước đã thực thi, đồng thời kiểm terminal SUCCESS và đủ năm invoice. Workload giữ lịch phát request và cohort của lượt này. [JUnit và raw evidence](../../logs/s5-batch-c/t097-overlap-20261216T063014542Z/verify.log).

**Kết quả targeted.** Healthy-50 đạt 50/50, p50/p95/p99 961,87/1.391,51/1.406,57 ms. 70/70 task dưới 60 giây, gồm 20/20 mẫu 5/5/10. Task lâu nhất 35,769 giây. Last-seat-100 đạt đúng 1/99, p50/p95/p99 976,32/1.371,49/1.389,86 ms và 21/21 task dưới 60 giây. Delta đúng một ACTIVE, một ghế, ba credits, một outbox và một success audit. 99 rejection audits và zero hiệu ứng nghiệp vụ từ request bị từ chối. Cả hai đo đủ 14/14 overlap, zero lỗi HTTP ngoài dự kiến và zero PostgreSQL connection rejection. Fault riêng ghi ACTIVE, RETRYING, rồi SUCCESS và đúng membership sau unpause. [Số đo và overlap](../../logs/s5-batch-c/t097-worker-phase-20261216T063951374Z/verified-per-window.json) · [XML full-system](../../logs/s5-batch-c/t097-worker-phase-20261216T063951374Z/TEST-vn.sdu.infrastructure.FullSystemPerformanceIT.xml).

**Lượt candidate sau remediation · exit 1.** Healthy-50 đạt 50/50 accepted, p95 1.807,61 ms, 14/14 overlap và 20/20 mẫu tham chiếu dưới 60 giây. Toàn mẫu chỉ đạt 58/70 dưới 60 giây, 68 task SUCCESS và còn hai Moodle ENROL tại thời điểm collector chốt. Last-seat đạt 1/99, p95 2.196,54 ms và 21/21 task dưới 60 giây. Không có PostgreSQL connection rejection. Backlog Integration cuối cohort tăng từ 8 lên 20 ready, cả hai lượt có 10 unacked. Moodle debit đến durable SUCCESS có median 2.504,57 ms và max 5.374,25 ms, so với 1.586,81 và 3.347,99 ms ở pin cũ. Accounting khỏe hơn về tổng thời gian và vẫn có 10/10 dưới 60 giây. Probe read-only ngoài burst trên fixture Moodle mới có median 198,84 ms, pin cũ 373,22 ms. Cả hai bật OPcache với timestamp validation. Chưa đủ bằng chứng quy phần tăng cho một pin cụ thể. Lượt tái lập có giám sát sẽ giữ nguyên cấu hình đo, resource limits và 4 worker slots mỗi target theo SDD. [JUnit](../../logs/s5-batch-c/t097-patched-full-20261216T102652039Z/TEST-vn.sdu.infrastructure.FullSystemPerformanceIT.xml) · [REST probe](../../logs/s5-batch-c/t097-moodle-rest-rca.json).

**Candidate 16.16 / RabbitMQ 4.4.2 / Keycloak 26.8.3 / Moodle 4.5.17 · IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING.** Cùng workload đã hash, Healthy-50 50/50 accepted, p50/p95/p99 988,75/1.296,09/1.330,96 ms. 70/70 durable SUCCESS dưới 60 giây, tối đa 33,302 giây và 20/20 mẫu 5/5/10. Last-seat-100 đúng 1 accepted và 99 `SECTION_FULL`, p50/p95/p99 1.044,68/1.226,90/1.245,98 ms, 21/21 dưới 60 giây với tối đa 5,817 giây. Hai lượt đạt 14/14 overlap và zero connection rejection/HTTP ngoài dự kiến. Fault Moodle xác minh core ACTIVE, RETRYING, SUCCESS và real read-back, quan sát SUCCESS 24,107 giây từ lúc pause. Lượt full-system exit 0, 1/1 IT và 39/39 unit. Core regression exit 0, 5/5 IT và 39/39 unit. Cả hai đạt zero failure/error/skip và source 573/573. [Cấu hình đã hash](../../logs/s5-batch-c/t097-patched-workload.sha256.txt) · [Tổng hợp performance](../../logs/s5-batch-c/t097-patched-full-20261216T103803576Z/verified-per-window.json) · [JUnit full-system](../../logs/s5-batch-c/t097-patched-full-20261216T103803576Z/TEST-vn.sdu.infrastructure.FullSystemPerformanceIT.xml) · [Lệnh regression](../../logs/s5-batch-c/t097-patched-regression-20261216T104613912Z/command.txt) · [Tổng regression](../../logs/s5-batch-c/t097-patched-regression-20261216T104613912Z/summary.txt) · [Broker pin và volume mới](../../logs/s5-batch-c/t097-candidate-broker-volume.txt).

Hai lượt Maven Wrapper targeted và regression đều exit 0 với lần lượt 1/1 và 7/7 IT, mỗi lượt 39/39 unit, zero failure/error/skip. Kiểm lại source 573/573 cho mỗi snapshot trước khi dùng lại evidence. Runtime input 334/334 và 8/8 JAR khớp Batch B. Regression gồm CoreAcceptanceIT, FoundationSmokeIT, AccountingSimulatorIT và full-stack Compose smoke. T-098 được mở theo Fast-track. [Lệnh full-system](../../logs/s5-batch-c/t097-worker-phase-20261216T063951374Z/command.txt) · [Lệnh regression](../../logs/s5-batch-c/t097-regression-20261216T064838549Z/command.txt) · [XML core regression](../../logs/s5-batch-c/t097-regression-20261216T064838549Z/TEST-vn.sdu.infrastructure.CoreAcceptanceIT.xml).

## S5 Batch B acceptance checkpoint

**PASS · 2026-12-16 · T-093–T-096.** Root `clean verify` exit 0 với 441/441 JUnit, zero failure/error/skip. Vitest 18/18, Playwright 15/15, source integrity 568/568 và executable JAR integrity 8/8. Gitleaks history và public artifacts exit 0. Moodle S3 và Batch A khớp inventory trước/sau. [Root XML](../../logs/s5-batch-b/20261216T021132746Z-16420/root-verify.summary.xml) · [Gate summary](../../logs/s5-batch-b/20261216T021132746Z-16420/final-gates.json) · [Source](../../logs/s5-batch-b/20261216T021132746Z-16420/source-equivalence-final.csv) · [JAR](../../logs/s5-batch-b/20261216T021132746Z-16420/root-jar-integrity.log).

Lượt quét evidence đầu nhận nhầm 13 SHA-256 trong manifest CSV là API key. Từng giá trị đã được tính lại trên nguồn và snapshot. Quét lại bằng cùng image và rules trên manifest JSON giữ đủ trường và giá trị, với path và hash ở các dòng riêng. Giữ manifest CSV, scan lỗi ban đầu và biên bản đối chiếu. [Đối chiếu checksum](../../logs/s5-batch-b/20261216T021132746Z-16420/gitleaks-checksum-triage.csv) · [Scan cuối](../../logs/s5-batch-b/20261216T021132746Z-16420/gitleaks-artifacts-rescan.log).

AT-111 chứng nhận 124 receipts với cohort gốc 100 và Student ACTIVE hiện tại 98. Cohort SHA-256 khớp, không thiếu effect đã commit trong tập kiểm tra. RPO quan sát 33,988 giây và RTO 281,011 giây. AT-160 giữ incident và resolution liên kết, original payment/event/reference, response cùng idempotency key và đúng một Accounting ledger row sau restore set B. [Manifest](../../logs/s5-batch-b/20261216T021132746Z-16420/recovery-report/checkpoint-manifest.json) · [Checksums](../../logs/s5-batch-b/20261216T021132746Z-16420/recovery-report/checkpoint-checksums.csv) · [Reconciliation](../../logs/s5-batch-b/20261216T021132746Z-16420/recovery-report/results.json) · [Incident](../../logs/s5-batch-b/20261216T021132746Z-16420/recovery-report/incident.json) · [Resolution](../../logs/s5-batch-b/20261216T021132746Z-16420/recovery-report/resolution.json).

Số đo áp dụng cho Docker lab single-node với dữ liệu tổng hợp. Khả năng phục hồi phụ thuộc vào coordinated set có thẩm quyền và bằng chứng độc lập để xác minh. Nếu thiếu set B hoặc proof gốc, giữ fence và áp dụng S5-DEC-04. Batch C cần chỉ thị riêng, fixture tải cách ly và tài nguyên/versions theo plan.

## T-096 — AT-160 missing payment sau restore

**PASS · S5 Batch B acceptance gate · 2026-12-16.** `PaymentIncidentRehearsal` khôi phục Billing tại checkpoint A và Accounting cùng các owner còn lại tại set B trong target riêng. Tại A, invoice ISSUED cùng closure/totals gốc và thiếu payment, idempotency record và payment event. SOAP `GetPaymentStatus` xác nhận POSTED cùng payment ID, invoice ID, amount, paid time và acceptance reference. Proof thiếu reference và lỗi ghi audit đều giữ mutation path fenced.

Incident ghi operator, correlation, cuts và hash, rồi được đọc lại sau khi restart Accounting. Remediation phục hồi Billing về set B đã xác minh, giữ ledger gốc. Cùng key qua Gateway trả response gốc. Kiểm lại đúng một payment, một `PaymentRecorded.v1` và một ledger row, với Integration worker vẫn dừng. Resolution giữ liên kết đến SHA-256 của incident ban đầu. [Incident](../../logs/s5-batch-b/t096-20261216T015620172Z/recovery-report/incident.json) · [Resolution](../../logs/s5-batch-b/t096-20261216T015620172Z/recovery-report/resolution.json).

Red trên snapshot sạch exit 1 vì chưa có incident rehearsal. Lượt targeted exit 0 với 39/39 unit và 3/3 IT, zero failure/error/skip, source 568/568. Lượt này đồng thời tái xác minh checkpoint, restore, replay và safe resume của AT-111 trên cùng fixture. [Red](../../logs/s5-batch-b/t096-red.log) · [Lệnh](../../logs/s5-batch-b/t096-20261216T015620172Z/command.txt) · [JUnit](../../logs/s5-batch-b/t096-20261216T015620172Z/verify.log).

## T-095 — Reconciliation và số đo AT-111

**PASS · S5 Batch B acceptance gate · 2026-12-16.** `RecoveryReconciliation` và `RecoveryCheckpointIT` xác minh Enrollment seat/credit và closure hash/rows, Billing fee/invoice/payment/audit/idempotency, latest Moodle pair và SOAP read-back với một ledger row gốc. Analytics chứng nhận 126 receipts từ năm archive owner và chín binding, đối chiếu fingerprints và heads, rồi đọc dashboard `FRESH` bằng `ACADEMIC_ADMIN`. Original cohort vẫn gồm 100 thành viên với SHA-256 khớp và 100 LOW_CREDITS trong khi Student còn 98 ACTIVE. Same-key registration và payment trả lại response đã commit. [Certification](../../logs/s5-batch-b/t095-20261215T145812758Z/10-certified-before-ingress.json) · [Cohort](../../logs/s5-batch-b/t095-20261215T145812758Z/original-cohort.json).

RPO quan sát 34,499 giây từ cut đã kiểm đến fault, với 0 effect đã commit được biết bị thiếu. RTO 285,059 giây từ fault đến safe resume. Recovery audit ghi UTC và thời gian từng pha. Red trên snapshot sạch exit 1 vì chưa có reconciliation helper. Lượt đầu kiểm dashboard bằng sai vai trò; lượt chạy lại exit 0, 39/39 unit, 3/3 IT, không có failure/error/skip và nguồn 567/567. [Số đo và safe resume](../../logs/s5-batch-b/t095-20261215T145812758Z/11-safe-resume.json) · [Red](../../logs/s5-batch-b/t095-red.log) · [Lệnh](../../logs/s5-batch-b/t095-20261215T145812758Z/command.txt) · [JUnit](../../logs/s5-batch-b/t095-20261215T145812758Z/verify.log).

## T-094 — Restore và replay có gián đoạn

**PASS · S5 Batch B acceptance gate · 2026-12-16.** AT-111. `RecoveryRehearsal`, `RecoveryCheckpointIT`, `FoundationCompose` và `S1Flyway` diễn tập trên project, network, volumes, cấu hình runtime và cổng loopback riêng. Checksum sai bị từ chối trước khi tạo container hoặc volume. Restore tám DB bằng migration roles, đối chiếu PostgreSQL grants, Flyway histories và Keycloak Liquibase history. Token OIDC thật giữ issuer và subject gốc. Analytics từ chối proof cohort thiếu, giữ fence và giữ `INCOMPLETE` khi readiness vẫn UP.

Khôi phục đúng RabbitMQ node và message durable với original ID, route, persistent mode và canonical body. Rebuild topology từ definitions đã ghim, xác minh binding thiếu và inbox gap, sửa binding và replay đúng ID được duyệt. Sau khi receipt đã commit, dừng Analytics/RabbitMQ trước certification và khởi động lại. Receipt gốc giữ nguyên khi replay lặp. Student publisher phục hồi event pending cùng payload hash. Ingress tiếp tục đóng. [Recovery stages](../../logs/s5-batch-b/t094-20261215T143147847Z/recovery-stages.json) · [Thăm dò RabbitMQ](../../logs/s5-batch-b/t094-rabbit-binding-diagnostic.log).

Lượt red trên snapshot sạch exit 1 vì chưa có `RecoveryRehearsal`. Hai lượt tích hợp đầu phát hiện audit reference trùng và cờ Compose không được hỗ trợ. Dùng reference riêng liên kết cùng checkpoint và cú pháp Compose đã xác minh. Lượt snapshot cuối exit 0 với 39/39 unit, 3/3 IT, zero failure/error/skip, nguồn 566/566 và executable JAR 8/8. [Red](../../logs/s5-batch-b/t094-red-snapshot.log) · [Logs](../../logs/s5-batch-b/t094-20261215T143147847Z/verify.log) · [Lệnh](../../logs/s5-batch-b/t094-20261215T143147847Z/command.txt).

## T-093 — Coordinated checkpoint trên Docker lab

**PASS · S5 Batch B acceptance gate · 2026-12-16.** Project Owner phê duyệt Batch B ngày 2026-12-15 tại baseline `82e5dbe`. Working tree sạch khi bắt đầu, 92/92 predecessor đã verified, S0–S4 GO, S5 Planning GO và Constitution 2.4.0 byte-identical. Docker Desktop Linux có 16 CPU, 15,5 GiB RAM. Preflight xác minh dung lượng host và Docker, cổng riêng `127.0.0.1:18882` và project `sdu-s5-b-20261215-01`. Hai project Moodle được bảo toàn có cùng container IDs, start times, networks và volume inventory trước/sau bootstrap và restart. [Quyết định](../../specs/004-s5-system-verification/plan.md#6-governance-và-quyết-định) · [Preflight Docker](../../logs/s5-batch-b/docker-preflight.log) · [Moodle restart](../../logs/s5-batch-b/moodle-restart-verification.log).

`RecoveryCheckpointIT`, `RecoveryFixture`, `RecoveryCheckpoint`, `FoundationCompose` và runbook thêm oracle cho AT-111 và checkpoint A/B dùng ở AT-160. Fixture giữ registration ACTIVE/CANCELLED, DRAFT/ISSUED/PAID, closure và effect LOW_CREDITS gốc, Moodle membership thực tế, Accounting POSTED, một confirmed delivery còn trong quorum queue và một event còn pending trong Student outbox. Manifest kiểm checksum và kích thước của tám DB dump cùng table inventories theo owner, broker topology và volume, hai cut UTC, năm archive và Analytics cohort. Bản Billing trước payment và bằng chứng ledger/response gốc được lưu riêng trong cùng checkpoint inventory. [Manifest](../../logs/s5-batch-b/t093-20261215T135641254Z/checkpoint-manifest.json) · [Checksums](../../logs/s5-batch-b/t093-20261215T135641254Z/checkpoint-checksums.csv).

Maven Wrapper chạy `-pl tests/infrastructure -Dit.test=RecoveryCheckpointIT,FoundationSmokeIT integration-test failsafe:verify@infrastructure-integration-tests`, exit 0, 39/39 unit và 3/3 IT, zero failure/error/skip. Snapshot khớp 565/565 nguồn và dùng 8/8 executable JAR đã xác minh từ Batch A sau khi kiểm source equivalence. Lượt red và các lần chẩn đoán Windows, Accounting identity và thin JAR được lưu cùng evidence. T-094 dùng checkpoint tương đương để diễn tập phục hồi. [Lệnh](../../logs/s5-batch-b/t093-20261215T135641254Z/command.txt) · [JUnit](../../logs/s5-batch-b/t093-20261215T135641254Z/verify.log) · [Chẩn đoán](../../logs/s5-batch-b/t093-diagnostics.md).

## T-090 — S5 Batch A fixture

**PASS · S5 Batch A acceptance gate · 2026-12-15.** Project Owner phê duyệt S5-DEC-01 cho Batch A tại baseline `b63fffd`. Hai bản Constitution 2.4.0 cùng SHA-256 `A1F62E34983769043A190CD127A8FFE77606ED2A5B85BD3E0334CCC1246F0752`. [Quyết định](../../specs/004-s5-system-verification/plan.md#6-governance-và-quyết-định) · [Môi trường và seed](../../logs/s5-batch-a/t090-environment.json).

Diff chuẩn hóa script bootstrap, Compose và đích runtime Moodle dùng chung cho Java harness, smoke kết hợp S1/S3/S4 và checkpoint. Fixture dùng Docker Linux, PostgreSQL/RabbitMQ và Keycloak thật, TLS cho Gateway, Accounting simulator độc lập và Moodle 4.5.16 trên `127.0.0.1:18881`. Project `sdu-s5-a-20261215-02` sở hữu riêng network, PostgreSQL volume, Moodle data volume và credentials. Trước và sau restart, hai course giữ witness membership, phân biệt read-back bị lọc theo quyền, và enrol/unenrol trả hiệu ứng thực. Container IDs, start times và volume inventory của Moodle S3 trùng trước/sau. [Moodle bootstrap và restart](../../logs/s5-batch-a/fixture-02/t090-moodle-lab.log).

| Kiểm tra | Kết quả |
|---|---|
| Maven Wrapper, `MoodleTestTargetTest` và test-first Compose | Hai lượt red exit 1 lần lượt thiếu helper và `upSystem()`. Test cấu hình 3/3, Compose Failsafe 2/2, exit 0. Compose config kiểm bằng pinned profiles. [Target](../../logs/s5-batch-a/t090-target-green.log) · [Compose](../../logs/s5-batch-a/t090-compose-smoke.log) |
| Build và artifact | Snapshot khớp 562/562 tệp. `clean package` exit 0, reactor 10/10, 68/68 unit, zero failure/error/skip. Guard xác minh 8/8 executable JAR. Build trực tiếp tạo JAR Camel thiếu class/resource; build lại từ snapshot khớp byte đã đạt guard. [Manifest](../../logs/s5-batch-a/t090-snapshot-manifest.csv) · [Build](../../logs/s5-batch-a/t090-snapshot-package.log) · [JAR](../../logs/s5-batch-a/t090-artifacts/root-jar-integrity.log) |
| Hạ tầng và frontend | `FoundationSmokeIT` và `AccountingSimulatorIT` 4/4, zero failure/error/skip. `npm ci` và `npm run build` exit 0. [JUnit](../../logs/s5-batch-a/t090-infrastructure.log) · [Web build](../../logs/s5-batch-a/t090-web-build.log) |
| Traceability | 160/160 AT với scenario/oracle khớp SDD §31. Inventory ghi 159 AT có report tham chiếu lịch sử, gồm evidence thành phần cho AT-111. Coordinated recovery AT-111 và missing payment AT-160 thuộc Batch B. [Inventory](../../logs/s5-batch-a/t090-at-inventory.csv) |

## T-091 — S5 functional và contract regression

**PASS · S5 Batch A acceptance gate · 2026-12-15.** Bổ sung assertion AT-82 trong `MoodleRuntimeAcceptance` trên Moodle thật. Mapping trùng trả `MAPPING_CONFLICT`, không có row cho internal ID thứ hai, và mapping gốc giữ nguyên. Source Java và fixtures của snapshot khớp working tree khi resume. Diff sau snapshot chỉ thêm hồ sơ evidence này.

| Kiểm tra | Kết quả |
|---|---|
| Module `verify` cho Catalog, Enrollment và Analytics | Exit 0, 139/139 gồm 28 unit và 111 IT. PostgreSQL/RabbitMQ thật kiểm race, lock/clock, counter, rollback, audit và idempotency. [Module log](../../logs/s5-batch-a/t091-modules.log) |
| Failsafe regression chính | Exit 0, 64/64 IT và 39/39 unit/contract, zero failure/error/skip. Contract guard xác minh 12 schema, 11 event identities, references, OpenAPI và SOAP. Migration, immutable snapshots và exact VND được kiểm trên fixtures thật. [Regression log](../../logs/s5-batch-a/t091-functional.log) · [XML](../../logs/s5-batch-a/t091-raw/) |
| Nested test supplement | Lượt đầu chỉ chạy outer classes cho hai suite. Chạy đích riêng cho `CatalogAdminIT$PrepareIT`, `CatalogAdminIT$SectionPublishIT` và `StudentApiIT$RegistrationEndpointIT`: exit 0, 4/4 IT, zero failure/error/skip. [Supplement](../../logs/s5-batch-a/t091-nested.log) |
| Runtime và traceability | AT-14/15 và AT-82 qua Moodle thật. AT-18/19/158 xác minh PAID giữ bền, SUCCESS sau recovery và một ledger row qua Accounting simulator độc lập. Audit đối chiếu đủ 55/55 AT thuộc T-091 tới XML và exact selector. [Oracle và raw locator](../../logs/s5-batch-a/t091-oracle-results.csv) · [Audit exit](../../logs/s5-batch-a/t091-recovery-audit.exit.txt) |

## T-092 — S5 fault, restart và redelivery

**PASS · S5 Batch A acceptance gate · 2026-12-15.** T-092 ghép 27 integration tests mới, zero failure/error/skip, với evidence T-091 và các assertion S4 có cùng nguồn/fixture áp dụng. Accounting read-back sau mất phản hồi giữ ledger một dòng. RabbitMQ outage, confirm/return, claim expiry, restart, DLX outage và replay kiểm ID/bytes, receipts, audit và atomic effects. Moodle/ESB outage giữ ACTIVE/CANCELLED, worker fencing giữ phiên bản hiện tại, và read-back sau restart xác nhận kết quả remote. AT-55 chạy qua relay làm mất phản hồi HTTP sau commit, sau đó cùng key trả lại cùng payment, event và audit duy nhất. [IT](../../logs/s5-batch-a/t092-fault.log) · [AT-55](../../logs/s5-batch-a/t092-supplement.log) · [84 AT và XML](../../logs/s5-batch-a/t092-oracle-results.csv).

S3 giữ nguyên container IDs, start times và hai volumes trong suốt xác minh. S5 Moodle kiểm đủ chức năng trước/sau fault. Batch A giữ evidence single-node với synthetic fixtures. Coordinated backup/restore, replay gián đoạn quanh checkpoint, RPO/RTO và missing payment sau restore tiếp tục thuộc Batch B. Full-system concurrent workload, security disposition và release giữ theo plan.

Checkpoint chung T-090–T-092 chạy Maven Wrapper clean verify, exit 0, 440 JUnit (71 Surefire, 369 Failsafe), zero failure/error/skip. npm ci/build, Vitest và 15 Playwright tests đạt guard. Snapshot SHA-256 khớp 562 tệp và executable JAR 8/8. [Root log](../../logs/s5-batch-a/20261215T085100666Z-15700/root-verify.log) · [JUnit](../../logs/s5-batch-a/20261215T085100666Z-15700/root-verify.summary.xml) · [Source](../../logs/s5-batch-a/20261215T085100666Z-15700/source-equivalence-final.csv) · [JAR](../../logs/s5-batch-a/20261215T085100666Z-15700/root-jar-integrity.log) · [Frontend](../../logs/s5-batch-a/20261215T085100666Z-15700/frontend-unit.summary.txt) · [Checkpoint exit](../../logs/s5-batch-a/20261215T085100666Z-15700/checkpoint.exit.txt).

## T-089 — S4 Acceptance Gate

**PASS · S4 Acceptance Gate GO · 2026-12-15.** Project Owner chỉ thị riêng Batch 7. Baseline `bc2cfa6` clean, T-001–T-088 đã tick và S0–S3 GO. Hai bản Constitution 2.4.0 cùng SHA-256 `A1F62E34983769043A190CD127A8FFE77606ED2A5B85BD3E0334CCC1246F0752`. Hồ sơ Combined Acceptance Batch 4–6 được dùng cho prerequisite và truy vết. Đối chiếu toàn bộ 551 path của manifest cũ với HEAD hiện tại và snapshot cũ, 549 path khớp byte và hai khác biệt chỉ ở `task-evidence.md` và S4 `tasks.md`. [Đối chiếu nguồn](../../logs/s4-batch-7/20261215T035440020Z-21428/combined-source-review.csv) · [Audit báo cáo Batch 4–6](../../logs/s4-batch-7/20261215T035440020Z-21428/combined-raw-audit.log)

Diff T-089 gồm [báo cáo S4 acceptance](s4-acceptance.md), evidence này, tick và trạng thái trong [S4 tasks](../../specs/003-s4-analytics-frontend/tasks.md) và sửa nhãn phiên bản Constitution ở [S4 plan](../../specs/003-s4-analytics-frontend/plan.md). Báo cáo ánh xạ FR-S4-01–15, SC-S4-01–04, S4-J1–J5 và các AT của S4 vào oracle, gồm D-01–D-09, D-04-A và D-04-B. Các oracle giữ lock order, transaction/isolation, immutable snapshot/cohort, receipt/fingerprint, exact VND, quyền dịch vụ, archive certification và độc lập core/sync.

| Gate | Lệnh, exit code và kết quả |
|---|---|
| Checkpoint T-089 riêng | `powershell.exe -NoProfile -ExecutionPolicy Bypass -File logs/s4-batch-7/verify-t089.checkpoint.ps1` exit 0. Dùng checkpoint combined với HEAD và thư mục evidence Batch 7, giữ các guard. Snapshot root chạy `mvnw.cmd -B -ntp -Dmaven.repo.local=D:/DevTools/Maven/repository clean verify` exit 0, 10/10 reactor. Maven kết thúc 13:35:05 UTC+07:00 sau 2 giờ 39 phút. JUnit 435/435 (68 Surefire, 367 Failsafe) từ 117 XML, zero failure/error/skip. S0–S3 gates và nonzero report guard đạt, Analytics module unit 8/8. [Root](../../logs/s4-batch-7/20261215T035440020Z-21428/root-verify.log) · [XML](../../logs/s4-batch-7/20261215T035440020Z-21428/root-verify.summary.xml) · [Audit XML gốc](../../logs/s4-batch-7/20261215T035440020Z-21428/raw-audit.log) |
| Web | `npm.cmd ci`, `npm.cmd test -- --reporter=json --outputFile=<report>` và `npm.cmd run build` đều exit 0. Vitest 18/18, Playwright 15/15 từ 8 báo cáo của 6 browser suites qua Keycloak và Gateway thật, zero failure/error/skip. AT-141 browser và D-08 exact money đạt. [Vitest](../../logs/s4-batch-7/20261215T035440020Z-21428/frontend-unit.summary.txt) · [Build](../../logs/s4-batch-7/20261215T035440020Z-21428/frontend-build.log) · [AT-141](../../logs/s4-batch-7/20261215T035440020Z-21428/s4-batch-6-t088-browser-analytics-fresh.spec.ts.xml) · [D-08](../../logs/s4-batch-7/20261215T035440020Z-21428/s4-batch-6-t088-browser-analytics-finance.spec.ts.xml) |
| Compose và integrity | `docker compose --env-file infra/images.lock.env --env-file <config-fixture-env> -f infra/compose/compose.yaml --profile foundation --profile s1 --profile s3 --profile s4 config --quiet` exit 0. Preflight chạy thiếu env bị từ chối như thiết kế. Actual smoke qua fixture thật chạy trong root. Source SHA-256 551/551 trước/sau, executable JAR 8/8, Moodle 4.5.16 smoke trước/sau và giữ hai volume. Windows 11, JDK 21.0.9, Maven 3.9.11, Docker 29.9.3, Compose 5.7.1, PostgreSQL 16.11, RabbitMQ 4.1.4/Ra 2.16.13, Keycloak 26.7.0, Node 22.23.5/npm 10.9.9 và Chromium đã pin. [Config exit](../../logs/s4-batch-7/20261215T035440020Z-21428/compose-config.exit.txt) · [Môi trường](../../logs/s4-batch-7/20261215T035440020Z-21428/root-environment.log) · [Integrity](../../logs/s4-batch-7/20261215T035440020Z-21428/root-jar-integrity.log) |
| Security | Gitleaks 8.24.3 digest CI, `git --log-opts=--all` và `dir` exit 0 trên 38 commit và 162 artifact text, zero finding. `npm audit --json` exit 1 cho hai mục moderate dev-only `vitest` và `@vitest/mocker` 4.1.2. `npm audit --omit=dev --json` exit 0, zero advisory. [Git scan](../../logs/s4-batch-7/20261215T035440020Z-21428/gitleaks.log) · [Artifact scan](../../logs/s4-batch-7/20261215T035440020Z-21428/log-scan.log) · [Dependency audit](../../logs/s4-batch-7/20261215T035440020Z-21428/npm-audit.json) |
| Performance | Hai scenario k6 exit 0. Healthy-50 p95 1.799,70 ms, 50/50 accepted, threshold 2.000 ms. Last-seat p95 2.996,05 ms, 1 accepted và 99 SECTION_FULL. Zero unexpected failure và PostgreSQL connection rejection. AT-113 20/20 dưới 60 giây, tối đa 3.295 ms. [Performance](../../logs/s4-batch-7/20261215T035440020Z-21428/root-performance.log) · [Đối chiếu chỉ số](../../logs/s4-batch-7/20261215T035440020Z-21428/performance-audit.log) |

Không phát hiện blocker chuẩn tắc hoặc P0/P1 integrity đang mở trong phạm vi S4. Evidence single-node RabbitMQ bao phủ restart/re-election. Multi-node failover nằm ngoài kết quả nghiệm thu. Giữ AT-111, AT-160, full-system concurrent performance, full acceptance, fault injection và security/release review ở S5. S5 cần chỉ thị thực thi riêng, fixture đã khóa và coordinated checkpoint có thể đối soát. [Bàn giao S5](s4-acceptance.md#bàn-giao-s5)

## S4 Batch 4-6 Combined Acceptance PASS (20261214T235411980Z-21820)

Maven root clean verify and combined checkpoint both exit 0. JUnit 435 passed, with zero failures, errors or skips. npm ci, Vitest (Vitest PASS: 18/18 tests, 0 failed/skipped/todo, 6 files), TypeScript/Vite build and all six browser suites passed. Playwright reports record 15 tests with zero failure/error/skip. 551 source files matched the original manifest and eight executable JARs passed layout and packaged byte checks. Real Moodle smoke passed before and after root, with both persistent volumes and container state preserved.

Healthy-50 p95 975.95 ms (< 2,000 ms), 50 accepted. Last-seat 100 had one accepted and 99 SECTION_FULL rejections. CoreAcceptanceIT passed its PostgreSQL side-effect oracles. This root verification closes the root gate for T-083 through T-088 using their separate targeted evidence below. AT-111, AT-160 and full-system concurrent performance remain deferred to S5.

[Root summary](../../logs/s4-batch-4/20261214T235411980Z-21820/root-verify.summary.xml) | [Performance](../../logs/s4-batch-4/20261214T235411980Z-21820/root-performance.log) | [JAR integrity](../../logs/s4-batch-4/20261214T235411980Z-21820/root-jar-integrity.log) | [Moodle](../../logs/s4-batch-4/20261214T235411980Z-21820/root-environment.log)

## S4 Batch 4–6 — Recovery của combined acceptance · 2026-12-15

Checkpoint `20261214T130737189Z-24404` có Maven và checkpoint exit `1`. XML tổng hợp ghi 432 test, 1 failure, 1 error, 0 skip. `CoreAcceptanceIT.start` nhận lỗi PostgreSQL Compose `unhealthy` trước warm-up. `S1GateTest` báo lỗi dây chuyền khi kiểm báo cáo Core. Healthy-50 và last-seat chưa chạy trong checkpoint. Source equivalence và tám executable JAR đạt. [Root summary](../../logs/s4-batch-4/20261214T130737189Z-24404/root-verify.summary.xml).

Container PostgreSQL bị lỗi đã được dọn trước khi chẩn đoán. Không còn trạng thái, health history hoặc startup logs để xác định vì sao probe thất bại. Docker hiện có 16 CPU và khoảng 15,5 GiB RAM, disk và inode trong VM dùng khoảng 1%, không có test container sót sau targeted trước recovery. Các số liệu hiện tại không chứng minh điều kiện lúc lỗi. Thêm capture trạng thái, OOM, healthcheck và các dòng startup được lọc khi `FoundationCompose.up()` lỗi, trước khi cleanup. Không sửa timeout, Compose healthcheck, schema hay volumes. Targeted trước sửa khởi động được PostgreSQL nhưng Healthy-50 p95 2.375,35 ms (k6 exit 99); last-seat đúng 1 accepted, 99 business rejections. [Targeted log](../../logs/s4-batch-4/fixture-recovery-targeted.log).

RCA trước đó ghi thời gian giữ khóa ghế p95 86,79 ms và p95 lấy khóa 873,81 ms. `RegistrationJdbc` gửi thêm lệnh cài timeout trước mỗi câu SQL, kể cả khi cả hai giá trị vẫn bằng cap. Thay đổi dùng lại hai cap 1.000/3.000 ms đã áp dụng trong cùng Spring transaction holder nếu budget còn ít nhất 3.000 ms. Khi budget giảm, vẫn tính lại giới hạn theo thời gian còn lại và kiểm tra trước commit. Lệnh giữ nguyên READ COMMITTED, thứ tự khóa, transaction boundary, idempotency, audit và outbox. Oracle trên PostgreSQL kiểm hai giao dịch rollback dùng cùng physical connection vẫn cài lại cap và trả connection về timeout ban đầu. Enrollment `clean verify` exit 0, 17 unit và 86 IT, 0 failure/error/skip. [Module log](../../logs/s4-batch-4/combined-recovery/enrollment-verify.log).

`core-1` exit 1 tại warm-up vì `503 STUDENT_SERVICE_UNAVAILABLE` sau khi fixture PostgreSQL đã khởi động. Bổ sung chẩn đoán theo bước token/identity/eligibility chỉ ghi loại lỗi và correlation ID. Build lại năm executable JAR core từ working tree bằng `-pl apps/gateway,services/student,services/catalog,services/enrollment,services/billing package`. `core-2` exit 0, 2/2, không skip. Healthy-50 p95 1.681,70 ms, 50 accepted. Last-seat p95 2.647,30 ms, 1 accepted và 99 business rejections. Cả hai ca k6 exit 0, không unexpected failure hoặc PostgreSQL connection rejection. Healthy ghi tổng thời gian lấy khóa ghế 4,086 s gồm warm-up, so với 17,284 s ở lượt trước sửa. Không cộng percentile theo công đoạn. T-083–T-088 tiếp tục `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING` đến khi combined checkpoint hoàn tất. [Warm-up failure](../../logs/s4-batch-4/combined-recovery/core-1.log) · [Core acceptance](../../logs/s4-batch-4/combined-recovery/core-2.log).

Hai lượt fixture độc lập `core-3` và `core-4` cùng exit 0, 2/2 mỗi lượt, không failure/error/skip. Healthy-50 p95 lần lượt 1.867,15 và 1.678,15 ms, 50 accepted mỗi lượt. Last-seat vẫn 1 accepted và 99 business rejections, không unexpected failure hoặc PostgreSQL connection rejection. Ba lượt đủ cả hai ca đều đạt với JAR hiện hành. Warm-up 503 và PostgreSQL unhealthy chưa tái hiện trong ba lượt, nên nguyên nhân của từng lỗi startup cũ vẫn chưa xác định. [Core 3](../../logs/s4-batch-4/combined-recovery/core-3.log) · [Core 4](../../logs/s4-batch-4/combined-recovery/core-4.log).

Enrollment `verify` lần cuối exit 0, 17 unit và 86 IT, 0 failure/error/skip. Checkpoint `20261214T211328532Z-12196` exit 1 trước Maven vì smoke Moodle lỗi transport trong `core_user_get_users_by_field`. Apache ghi POST HTTP 200 trước khi preflight dừng, postflight PASS và cả hai container không OOM. Smoke PowerShell dùng kết nối riêng cho từng HTTP request với `-DisableKeepAlive`, giữ timeout 10 giây, các assertion và số lần gọi mutation. Lỗi transport ghi tên loại lỗi và WebException status. Hai lượt smoke liên tiếp sau `docker compose start --wait` PASS với Moodle thật, giữ hai volume. [Module](../../logs/s4-batch-4/combined-recovery/enrollment-final.log) · [Preflight lỗi](../../logs/s4-batch-4/20261214T211328532Z-12196/checkpoint-errors.log) · [Smoke](../../logs/s4-batch-4/combined-recovery/moodle-fresh-connection.log).

Checkpoint `20261214T211458425Z-19808` chạy toàn bộ vòng Failsafe và dừng tại S1 gate. Maven và checkpoint exit 1. XML ghi 431 test, 1 failure, 1 error dây chuyền và 0 skips. `BillingReadIT.start` không bind được Gateway vào `127.0.0.1:51027` (address already in use). Chẩn đoán trước cleanup xác nhận PostgreSQL healthy, 0 failing streak, OOM=false và đã accepting connections. Lỗi startup này độc lập với lỗi PostgreSQL unhealthy cũ. `netsh` ghi Windows IPv4/IPv6 cấp cổng động từ 49152 đến 65535. Fixture đã chọn cổng trong dải động rồi nhả cổng trước khi Docker bind. `FoundationCompose` nay probe loopback trong dải 20000–29999 trên Windows, trước khi cấu hình issuer và khởi động container. Code và cấu hình production giữ nguyên.

Trong root đó `CoreAcceptanceIT` đạt 2/2, Healthy-50 p95 947,95 ms và last-seat p95 814,20 ms. Hai ca k6 exit 0, đúng 50 accepted và 1 accepted/99 SECTION_FULL tương ứng, 0 unexpected failure, 0 PostgreSQL connection rejection. Source equivalence và tám JAR integrity đạt. Smoke Moodle và các Failsafe suite browser đều chạy đạt. T-083–T-088 vẫn chờ root chung vì lỗi fixture BillingRead. [Root summary](../../logs/s4-batch-4/20261214T211458425Z-19808/root-verify.summary.xml) · [BillingReadIT](../../logs/s4-batch-4/20261214T211458425Z-19808/verify-src/tests/infrastructure/target/failsafe-reports/vn.sdu.infrastructure.BillingReadIT.txt) · [Performance](../../logs/s4-batch-4/20261214T211458425Z-19808/root-performance.log).

Targeted sau sửa cổng chạy `BillingReadIT,CoreAcceptanceIT,FoundationSmokeIT`, Maven/Failsafe exit 0, 7/7 test, 0 failure/error/skip. `BillingReadIT` đạt cả 3 ca qua Gateway, `FoundationSmokeIT` 2/2. Core Healthy-50 p95 888,05 ms và last-seat p95 921,25 ms. k6 exit 0 cho cả hai workload với 50 accepted và 1 accepted/99 business rejections tương ứng. [Targeted regression](../../logs/s4-batch-4/combined-recovery/fixture-port-regression.log).

## S4 Batch 5 — giới hạn ngoại lệ thứ tự · 2026-12-14

Project Owner cho phép bắt đầu T-085/T-086 tuần tự bằng các phần T-083/T-084 đã TARGETED PASS dù Batch 4 root còn fail Healthy-50 và T-083/T-084 ROOT VERIFY PENDING. Ngoại lệ chỉ đổi thứ tự triển khai và hoãn recovery Healthy-50, không đổi acceptance criteria, performance threshold hay root gate. Kiểm tra `specs/003-s4-analytics-frontend/tasks.md` Batch 4–6, plan, spec, SDD §16.7/§16.9–16.12, ADR S4-D05/D06/D09, canonical Catalog/Billing OpenAPI, Fast-track ADR và constitution. Hai bản constitution byte-identical SHA-256 `A1F62E34983769043A190CD127A8FFE77606ED2A5B85BD3E0334CCC1246F0752`. Các dependency provider có contract đã duyệt; fee policy setup dùng Billing API canonical. Không sửa Batch 4 files/evidence ngoài các file foundation `main.tsx`/`transport.ts` được Batch 5 mở rộng. Giữ HikariCP và Moodle fixture correction. Bốn checkbox T-083–086 giữ `[ ]`. Không chạy root hay Healthy-50 trong lượt này.

## T-085 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Diff Batch 5 T-085: Catalog `GET /api/v1/admin/courses` trả CoursePage theo courseId, version hiện tại; Catalog và Gateway cùng ACADEMIC_ADMIN. Academic UI ở `apps/web/src/academic/` dùng foundation, tạo/sửa kỳ/môn/lớp, If-Match từ version đã chọn, publish, prepare 202, registration-status authoritative, open/close theo cửa sổ thời gian và backend, phân trang và trạng thái lỗi/loading/empty. Browser fixture dùng Catalog/Enrollment/Billing/Gateway/Keycloak thật và tạo fee policy qua Billing API canonical. Test oracle provider đỏ 403 trước implementation, xanh 1/1 sau implementation với PostgreSQL/Keycloak; oracle UI unit đỏ do module chưa tồn tại, xanh 12/12 toàn web. Browser lượt đầu lỗi strict selector; lượt hai tìm lỗi UI giữ term PREPARING sau status READY; sửa UI dùng status authoritative và refresh term, lượt ba PASS.

Commands/evidence: Maven Wrapper offline với `MAVEN_USER_HOME=D:\DevTools\Maven` và `-Dmaven.repo.local=D:/DevTools/Maven/repository`. `-pl tests/infrastructure -Dit.test=CatalogAdminIT#academicCourseDiscoveryExposesCurrentVersionForConditionalEdit test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 0, 1/1. `-Dit.test=WebAcademicBrowserIT,FoundationSmokeIT` cùng phase exit 0, 3/3 JUnit/Failsafe, 1/1 Playwright, 0 failure/error/skip; [browser log](../../logs/s4-batch-5/targeted/t085-browser/playwright.log). `-pl services/catalog,apps/gateway clean verify` exit 0; Gateway và Catalog module suites PASS. `npm.cmd ci`, `npm.cmd test` 12/12 và `npm.cmd run build` đều exit 0. `git diff --check` không có whitespace error. Windows, JDK 21, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0, Node 22.23.5, Chromium pin theo Batch 4. Trace FR-S4-08/10/12/15, S4-D05 và S4-J2 phần quản trị; dashboard/alerts giữ T-088. Root còn pending theo ngoại lệ; T-086 là task kế tiếp.

## T-086 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Diff Batch 5 T-086: Catalog thêm term-options theo role (Finance thấy DRAFT; System chỉ PREPARED, filter trước count/page), Billing thêm fee-policy GET local với strong version ETag, Gateway route theo S4-D06/D09. Finance UI dùng provider cho policy/ETag, finalization/status, invoice pages, payment mô phỏng riêng FINANCE_ADMIN, giữ Idempotency-Key khi kết quả không chắc chắn và trình bày Accounting sync tách khỏi PAID. VND render từ amount backend.

Provider oracle đỏ trước implementation với 403; sau implementation 2/2 targeted xanh trên PostgreSQL/Keycloak/Gateway thật. Finance unit oracle đỏ khi module chưa có, web suite sau implementation 14/14. Đã tái sử dụng report cuối, không chạy lại: [Playwright report](../../logs/s4-batch-5/targeted/t086-browser/playwright.log), WebFinanceBrowserIT 1/1 và FoundationSmokeIT 2/2, zero failure/error/skip. Hành trình xác minh policy 404/create/reload, strong ETag đọc được từ browser, PUT If-Match, frozen policy, finalization SUCCESS, invoice 1.350.000 VND, timeout và retry cùng Idempotency-Key, PAID cùng Accounting sync 503/UNKNOWN. Lượt browser trước report cuối lỗi do locator oracle cũ; report cuối PASS. [JUnit Finance](../../tests/infrastructure/target/failsafe-reports/vn.sdu.infrastructure.WebFinanceBrowserIT.txt) · [JUnit smoke](../../tests/infrastructure/target/failsafe-reports/vn.sdu.infrastructure.FoundationSmokeIT.txt).

Mandatory module gates: `-pl services/catalog,services/billing,apps/gateway clean verify` exit 0 với PostgreSQL 16.11/RabbitMQ 4.1.4; Gateway 1/1 unit, Catalog 3/3 unit và 25/25 IT (migration 6, inbox 11, outbox 8). `-pl services/billing clean verify` exit 0. Provider targeted command cho CatalogAdminIT và BillingGatewayIT exit 0, 2/2. `npm.cmd ci`, `npm.cmd test` 14/14, `npm.cmd run build` exit 0; browser final report 1/1. `git diff --check` không có whitespace error. Trace FR-S4-08/10/13/15, S4-D06/D09, S4-J3 và AT-11/59/133/158 phần Finance UI. Root pending theo ngoại lệ; T-083–086 checkbox `[ ]`. Dừng Batch 5.

## T-083 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Baseline HEAD `9a0081f`, working tree sạch trước edit; S4 Batch 3 root PASS theo hồ sơ hiện hành. Constitution 2.4.0 và mirror cùng SHA-256 `A1F62E34983769043A190CD127A8FFE77606ED2A5B85BD3E0334CCC1246F0752`. Batch 4 chưa chạy root theo chỉ thị Project Owner. Checkbox T-083 giữ `[ ]`.

Diff: `apps/web` giữ scaffold React 19.3.0, Vite 8.4.0 và Node/npm 22.23.5/10.9.9; thêm Vitest 4.1.2 và Playwright 1.58.2 được T-082 chốt vào exact package lock. `.npmrc` chốt legacy peer resolution vì npm 10.9.9 Arborist lỗi `edgesOut` khi cài peer tree bình thường. Thêm OIDC Authorization Code + PKCE S256, public `sdu-web`, token chỉ trong React memory, refresh/hết phiên/logout, role union, route guard, shell tiếng Việt, responsive layout, focus, common form và loading/empty/error states. Transport chỉ nhận `/api/v1/`, chuyển Bearer và correlation ID, giữ canonical `code/message/traceId`, phân biệt 401/403/404/409/412/428/429/503, không tự retry mutation. `tests/infrastructure` thêm fixture HTTPS Vite + Playwright chạy với Keycloak, Gateway, Student và Catalog thật; không đổi service production. `.gitignore` loại test-results/Playwright report tạm khỏi source inventory. Screenshots và JUnit report ở `logs/s4-batch-4/targeted/t083-browser/` (ignored, không chứa committed credentials/token).

Test-first: `npm.cmd test` ban đầu exit 1 vì các module oracle chưa tồn tại. Sau implementation: `npm.cmd ci` exit 0; `npm.cmd test` exit 0, 5/5 unit; `npm.cmd run build` exit 0, TypeScript và Vite build. Lượt `npm.cmd install --save-dev --save-exact` đầu exit 1 do npm Arborist; lượt với `.npmrc`/legacy peer resolution exit 0. Lượt browser đầu exit 1 do callback cập nhật `history.replaceState` nhưng router chưa nhận `popstate`; đã sửa. Lượt browser mở rộng thứ hai exit 1 vì oracle chờ tiêu đề Student sau khi bắt đầu ở `/`; đã sửa oracle. Lượt cuối:

`mvnw.cmd -B -ntp -o '-Dmaven.repo.local=D:/DevTools/Maven/repository' -pl tests/infrastructure '-Dit.test=WebFoundationBrowserIT,FoundationSmokeIT' test-compile 'failsafe:integration-test@infrastructure-integration-tests' 'failsafe:verify@infrastructure-integration-tests'` exit 0; JUnit 5/Failsafe 3/3, zero failure/error/skip. `FoundationSmokeIT` dùng PostgreSQL 16.11 và RabbitMQ 4.1.4 thật. `WebFoundationBrowserIT` dùng Keycloak 26.7.0, Gateway và S1 backend thật, Chromium pinned 145.0.7632.6; Playwright 3/3, zero failure/skip. Browser chứng minh login PKCE, Student route và wrong-role denial, logout, session expiration khi refresh bị từ chối, keyboard/mobile/desktop, request Bearer/correlation tới Student `/me`, cross-origin CORS và browser-readable strong ETag từ Catalog create term. Browser screenshots: `t083-login-mobile.png`, `t083-shell-mobile.png`, `t083-shell-desktop.png`, `t083-denied.png`. Không có token/credential trong source hoặc screenshots; fixture password chỉ đọc từ file tạm. `git diff --check` không báo whitespace error.

Traceability: FR-S4-08/10/15, SC-S4-03 (phần nền web); AT-22/23/98–101 phần JWT, role và direct-route, S4-J5 phần role/responsive/session. Backend RBAC vẫn là security boundary; browser guard chỉ hỗ trợ điều hướng. Những AT phần Student business thuộc T-084 chưa được nhận là PASS. Environment: Windows, JDK 21, Docker Engine 29.9.3, Node 22.23.5, npm 10.9.9. Lỗi còn lại cho T-083: root verify pending; không có targeted failure mở. Task kế tiếp T-084 bị blocker quy phạm bên dưới.

## T-084 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Project Owner xác nhận correction: Student chỉ xem invoice/payment status và Accounting sync; `simulate-payment` vẫn dành cho FINANCE_ADMIN tại T-086. Blocker của chỉ thị Batch 4 ban đầu được giải quyết trước edit T-084. Không đổi SDD, OpenAPI, Gateway RBAC hay backend authorization. T-083 giữ TARGETED PASS; hai checkbox T-083/T-084 vẫn `[ ]` đến manual root verification.

Diff T-084: `apps/web/src/student/{model,api,useLoad,StudentPage,student.css}` và route trong `main.tsx` cung cấp hồ sơ/eligibility từ Student, kỳ/lớp từ Catalog, ghế từ Enrollment, register/cancel và danh sách từ Enrollment, lịch/tín chỉ theo kỳ, hóa đơn và chi tiết từ Billing, Moodle/Accounting sync từ Integration. UI tiếng Việt có loading/empty/error/retry, mobile/desktop, labels và focus. Không có nút thanh toán. Mutation dùng Idempotency-Key cho một logical registration, chặn double click, giữ cùng key qua timeout và retry thủ công, đọc lại authoritative state sau mutation. Core ACTIVE/PAID được trình bày độc lập với sync; HTTP 503 chuyển UNKNOWN, 404 giữ riêng. Không dùng mock runtime hoặc client-side fee calculation.

Test-first: unit oracle đầu tiên red vì module Student chưa có; browser oracle phát hiện tổng tín chỉ cộng nhầm giữa hai kỳ (27 thay vì 24), bổ sung unit red rồi sửa phép tổng theo term. Fixture browser dùng Keycloak, Gateway, PostgreSQL, RabbitMQ, S3 services, Camel ESB, SOAP simulator và Moodle runtime thật. Các lượt fixture ban đầu lỗi JAR ESB cũ thiếu `IntegrationCircuits`, redirect URI của helper, precision thời gian và rate limit setup; đã sửa helper/fixture, build lại riêng module ESB, không đổi production contract hoặc gate. Lượt hồi quy T-083 sau tích hợp ban đầu exit 1 vì harness chạy cả Student spec thiếu fixture; giới hạn harness vào foundation spec, sau đó PASS.

Final gates: `npm.cmd ci` exit 0; `npm.cmd test` exit 0, Vitest 10/10; `npm.cmd run build` exit 0, TypeScript/Vite; `git diff --check` exit 0. Maven Wrapper offline với `-Dmaven.repo.local=D:/DevTools/Maven/repository`, `-pl tests/infrastructure`, `-Dit.test=WebFoundationBrowserIT,WebStudentBrowserIT,FoundationSmokeIT`, `test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 0 lúc 2026-12-13 22:03 +07; JUnit/Failsafe 4/4, 0 failure/error/skip. PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0, Chromium pinned 145.0.7632.6. Playwright foundation 3/3 và Student 2/2, 0 failure/skip. T-083 regression đã chạy vì `main.tsx` đổi, không chạy lại toàn bộ task.

Browser Student chứng minh login, profile/eligibility, term/availability, 1 POST sau double click, PENDING command response, full section, schedule conflict, credit limit, cancel, timeout retry cùng key, SUPERSEDED của registration cũ, current 24 credits đúng kỳ, PAID/DRAFT invoice và NOT_APPLICABLE, UNKNOWN khi sync 503 trong khi core ACTIVE, empty/mobile, wrong-owner sync 404 và Student `simulate-payment` 403. Màn hình desktop/mobile và ảnh trong `logs/s4-batch-4/targeted/t084-browser/`: `t084-profile-desktop.png`, `t084-terms-desktop.png`, `t084-registrations-desktop.png`, `t084-sync-unknown.png`, `t084-invoice-paid.png`, `t084-invoices-empty-mobile.png`; JUnit/Playwright reports cùng thư mục. Fixture password nằm ngoài source snapshot, không commit; không lưu token trong evidence.

Traceability: T-084 FR-S4-08/10/11/15, SC-S4-03, S4-J1 và S4-J5 phần Student, UI oracle AT-01/04–09/17/29/101, AT-22/23/98–101 phần ownership/JWT/role. Các AT backend concurrency/Moodle không được tuyên bố lại; AT-141 browser giữ T-088, AT-111/160 và full-system concurrent performance giữ S5. Root verify còn pending; chưa tick task. Task kế tiếp trong batch là manual root checkpoint, không bắt đầu T-085/T-086.

Checkpoint `infra/verify-s4-batch-4.ps1 -PrepareOnly` đầu tiên exit 0 tại `logs/s4-batch-4/20261213T150424193Z-16004/`: 519 source files, source và snapshot SHA-256 manifest trùng `9BBDDF7AABBF6250D2DA1D1EF59F1B8D33464BC523E228649121ABB38C4AEB0B`; marker root `NOT_RUN`. Moodle smoke PASS, hai volume persistent và trạng thái container trước/sau khớp. Script giữ Maven root gates/report guards/JAR integrity/core-only benchmark isolation của Batch 3 và thêm npm ci/unit/build, hai browser IT/Playwright report guards; manual root chưa chạy.

## S4 Batch 4 — frontend checkpoint guard recovery

Project Owner manual checkpoint gốc `logs/s4-batch-4/20261213T151134323Z-22136/` giữ nguyên: checkpoint exit 1, root `NOT_RUN`, Moodle smoke trước/sau PASS. `frontend-install.log` và `frontend-build.log` thành công; `frontend-unit.log` ghi Vitest 4.1.2 chạy 10/10 PASS, không failure/skip. `checkpoint-errors.log` dừng tại guard `Select-String 'Tests\s+10 passed'`. Tái hiện trên log gốc: guard trả `False` dù có 10 passed vì Vitest tô màu ANSI giữa `Tests`, `10` và `passed`. Đây là lỗi parser text của checkpoint, không phải frontend unit failure, npm exit propagation hay production code.

Diff recovery chỉ ở `infra/verify-s4-batch-4.ps1`, helper `infra/verify-s4-frontend-unit-report.ps1` và evidence này. Checkpoint chạy `npm.cmd test -- --reporter=json --outputFile=...`, bắt buộc npm exit 0 rồi kiểm Vitest JSON: report tồn tại/hợp lệ, `success=true`, total > 0, passed bằng total, failed/pending/todo bằng 0, file/assertion inventory đều PASS. Không hardcode số test. `-FrontendOnly` thực thi đúng frontend stage trên isolated snapshot và dừng trước Maven để regression; root mode vẫn giữ npm ci/unit/build, browser IT/Playwright, Maven gates/report guards, JAR integrity và core-only benchmark isolation.

Guard regression: report thật 10/10 được chấp nhận; report thiếu, JSON hỏng, zero tests, failed, skipped, todo và assertion thất bại đều bị từ chối (7/7 negative cases). `-FrontendOnly` tại `logs/s4-batch-4/20261213T151527686Z-2784/` exit 0: npm ci, Vitest JSON 10/10 (2 files, 0 failed/skipped/todo), TypeScript/Vite build PASS, root marker `NOT_RUN`; Moodle smoke trước/sau PASS. Manifest 520 source files, source/snapshot SHA-256 trùng `C207C8AB5E12C26C05DAFBB79A00532C07F6334935A34FE19EBDDC5F0A455F1A`. T-083/T-084 tiếp tục `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`, checkbox `[ ]`; manual root re-verification còn chờ.

## S4 Batch 4 — Manual root performance diagnosis

Lượt `logs/s4-batch-4/20261213T151757919Z-17468/` có 424 test đã báo cáo, 422 PASS, 1 failure, 1 error, 0 skip, reactor 9/10. Primary failure là `CoreAcceptanceIT#healthy50ConcurrentRegistrations`: k6 exit 99 do `registration_round_trip` p95 2.448,80 ms vượt ngưỡng < 2.000 ms. Cả 50 request được chấp nhận, 0 lỗi bất ngờ, 0 PostgreSQL connection rejection. Last-seat exit 0, 1 accepted, 99 business rejections, 0 lỗi bất ngờ, p95 1.932 ms. `S1GateTest#requiredEvidenceAndNoSkippedTests` báo lỗi dây chuyền khi đọc Failsafe XML của CoreAcceptanceIT. Maven chưa chạy S2/S3 acceptance gates, Failsafe verify và guard tổng hợp `require-smoke-test-results`. Checkpoint chưa chạy guard tổng hợp Playwright/XML dành cho Maven exit 0.

Frontend npm ci, Vitest 10/10 và build PASS. XML gốc xác nhận WebFoundationBrowserIT 1/1, WebStudentBrowserIT 1/1 và Playwright 3/3 + 2/2. OverduePaymentIT PASS, AT-113 đạt 20/20 trong 60 giây, JAR integrity 74/108/23 và Moodle restoration PASS. Giữ nguyên hai lượt lỗi `20261213T151134323Z-22136` và `20261213T151757919Z-17468`.

Healthy cùng workload ở Batch 3 có p95 1.558,90 ms và Enrollment tổng handler 55,454 s, so với 79,226 s ở lượt lỗi Batch 4. K6 p95 HTTP waiting 2.369,48 ms chiếm phần lớn round trip trong lượt lỗi. SHA-256 của CoreAcceptanceIT, S1Applications, workload và image lock trùng giữa Batch 3, lượt lỗi và workspace. Năm JAR core tại workspace khớp từng mục ZIP với JAR của lượt lỗi. Cả hai lượt đều cô lập Moodle. Dữ liệu cho thấy latency phía xử lý request tăng, nhưng thiếu telemetry đồng thời để xác định CPU, DB lock hay I/O cụ thể. Không có bằng chứng race hay fixture defect.

Dependency audit: `npm audit --json` exit 1 với hai mục moderate, dev dependency trực tiếp `vitest@4.1.2` và gián tiếp `vitest → @vitest/mocker@4.1.2`. [GHSA-82fw-gwwq-j7x9](https://github.com/advisories/GHSA-82fw-gwwq-j7x9) liên quan đọc file ngoài phạm vi qua redirect mock, bản vá nhánh 4.1 là 4.1.11. [GHSA-qxg6-89mg-rqv8](https://github.com/advisories/GHSA-qxg6-89mg-rqv8) liên quan code injection qua manual mock, bản vá nhánh 4.1 là 4.1.12. Cấu hình hiện hành dùng `vitest run src`; Vite config không đăng ký mocker/interceptor. `npm audit --omit=dev --json` exit 0, 0 advisory production. Chưa có evidence phân loại P0/P1 hoặc blocker cho batch. Giữ nguyên dependency pins.

Targeted reproduction: `mvnw.cmd -B -ntp -o -Dmaven.repo.local=D:/DevTools/Maven/repository -pl tests/infrastructure -Dit.test=CoreAcceptanceIT,FoundationSmokeIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests`, với `SDU_CORE_BENCHMARK_ISOLATE_MOODLE=true`. Exit 1, 3/4 PASS, 1 failure, 0 error/skip. Healthy-50 tái hiện k6 exit 99, p95 2.834,45 ms, 50 accepted, tổng Enrollment handler 98,959 s. Last-seat k6 exit 0, p95 3.752,10 ms, đúng 1 accepted và 99 business rejections. Cả hai ca có 0 unexpected failure và 0 PostgreSQL connection rejection, Moodle được khôi phục sau mỗi ca. FoundationSmokeIT 2/2 trên PostgreSQL/RabbitMQ thật. [Targeted evidence](../../logs/s4-batch-4/root-performance-recovery/targeted.log).

Chẩn đoán xác nhận vi phạm ngưỡng hiệu năng tái hiện trên cùng artifacts. Chưa khoanh vùng được tài nguyên hoặc công đoạn gây chậm, vì vậy không có căn cứ sửa implementation, fixture hoặc threshold. Gate Healthy-50 còn **BLOCKED**. T-083/T-084 vẫn `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`, checkbox giữ `[ ]`.

## S4 Batch 4 — Controlled latency diagnosis

So sánh snapshot Git của HEAD `9a0081f` với source snapshot Batch 3 đã PASS và Batch 4 root lỗi. Năm JAR Gateway, Student, Enrollment, Catalog và Billing giữa hai lượt root khớp từng mục ZIP. Compose, image lock, realm, launcher JVM `-Xmx256m`, fixture RabbitMQ và k6 workload khớp sau chuẩn hóa newline. Giữ PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0, dataset 50 người dùng/lớp 100 ghế và warm-up hiện có. Lần probe đầu ghi Testcontainers lỗi trước khi gửi tải vì Docker Engine chưa hoạt động. Khởi động Docker Desktop và Moodle từ chính hai volume hiện hữu, sau đó đo trên hai snapshot có instrumentation tạm.

HEAD đo Healthy-50 p95 3.042,20 ms và candidate 2.764,30 ms, cả hai vẫn 50/50 accepted. Lượt candidate có JWT p95 2,46 ms ở Gateway và 4,32 ms ở Enrollment. Lấy kết nối Student qua DriverManagerDataSource p95 355,85 ms trên 117 lần mở kết nối ghi nhận trong cửa sổ fixture, gồm các hoạt động nền. Enrollment p95 theo từng bước là lookup idempotency 473,15 ms, Student preflight 1.350,92 ms, bắt đầu giao dịch 243,76 ms, SQL trước seat lock 80,96 ms, seat lock 561,43 ms, SQL kiểm tra sau khóa 25,66 ms, ghi registration/counters 15,02 ms, ghi outbox 5,28 ms, hoàn tất idempotency/audit 13,41 ms và commit 7 ms. Các p95 từng bước không cộng thành p95 toàn request. Probe PostgreSQL trên HEAD ghi tối đa 31 session tại seat tuple lock. WSL snapshot ghi memory pressure 0, CPU pressure some 2,98%, I/O full 0,33% trong khoảng avg10. Snapshot process không thấy Vite/Playwright/Node còn sót. Không đủ số liệu để gán chênh lệch lịch sử Batch 3 cho một tài nguyên cụ thể.

[Đối chiếu artifacts](../../logs/s4-batch-4/rca-controlled/equivalence.txt) · [Candidate timings](../../logs/s4-batch-4/rca-controlled/candidate-diag.log) · [PostgreSQL waits](../../logs/s4-batch-4/rca-controlled/pg-sample.log) · [Runtime sampling](../../logs/s4-batch-4/rca-controlled/candidate-environment.txt).

Hai probe HikariCP 7.0.2 dùng phiên bản đã khóa trong Spring Boot BOM 4.1.1, chỉ thay snapshot chẩn đoán. Với pool Student 12, p95 mượn JDBC giảm 355,85 → 1,15 ms và Healthy-50 giảm 2.764,30 → 2.317,90 ms (k6 exit 99). Với thêm pool Enrollment 24, p95 bắt đầu giao dịch giảm 243,76 → 18,05 ms và Student preflight giảm 1.350,92 → 475,20 ms so với candidate. Probe dùng giao dịch chỉ đọc cho lookup idempotency để giới hạn PostgreSQL timeout theo giao dịch và kết thúc trước khi gọi Student. Seat lock vẫn là phần chờ lớn, p95 920,56 ms khi request vào giao dịch nhanh hơn. Kết quả probe 4/4, 0 failure/error/skip. Healthy-50 p95 1.983 ms, 50 accepted. Last-seat p95 2.622 ms, 1 accepted và 99 business rejections. Hai ca k6 exit 0, 0 unexpected failures, 0 PostgreSQL connection rejections và Moodle trở về trạng thái ban đầu sau mỗi ca. FoundationSmokeIT 2/2.

Kết luận từ can thiệp có kiểm soát: chi phí mở kết nối vật lý ở Student/Enrollment là bottleneck có thể giảm được, cùng với độ trễ tuần tự khi nhiều giao dịch tranh khóa ghế. Baseline cũng fail trong môi trường đo lại, vì vậy dữ liệu không quy được regression cho thay đổi Batch 4 hoặc xác định riêng nguyên nhân môi trường của chênh lệch lịch sử. Kết quả 1.983 ms chỉ cách ngưỡng 17 ms và mới được đo một lần trên prototype có instrumentation. `AGENTS.md` §1 yêu cầu phê duyệt trước khi thêm dependency HikariCP vào module Student/Enrollment. Batch **BLOCKED** trước production recovery và full root. Sau phê duyệt, cần test regression cho việc tái sử dụng kết nối và timeout scope, rồi chạy các lượt targeted độc lập đã định trước trước khi tự chạy checkpoint. T-083/T-084 còn root pending. Finding Vitest/@vitest/mocker moderate dev-only và production audit 0 advisory giữ nguyên.

[Pool Student](../../logs/s4-batch-4/rca-controlled/hikari-diag.log) · [Pool Student và Enrollment](../../logs/s4-batch-4/rca-controlled/hikari-both-diag.log) · [Latency theo bước](../../logs/s4-batch-4/rca-controlled/latency-summary.json).

## S4 Batch 4 — HikariCP recovery

Project Owner phê duyệt HikariCP 7.0.2 cho đúng hai module Student và Enrollment, dùng pin Spring Boot 4.1.1 BOM. Runtime tạo một DataSource do Spring quản lý và đóng khi context dừng. Student tối đa 12 kết nối, Enrollment tối đa 24, theo probe có kiểm soát. Tổng cap 36 trên PostgreSQL fixture cap 160, phía Compose dùng mặc định PostgreSQL 100. Phần còn lại dành cho các service khác, Keycloak và kết nối vận hành. Acquisition timeout 1.000 ms, validation timeout 500 ms, lifecycle idle/lifetime theo mặc định Hikari của phiên bản đã pin. URL và file mật khẩu runtime hiện hành vẫn dùng role database riêng của từng service. Seed/migration giữ đường hiện tại.

Lookup idempotency dùng một giao dịch chỉ đọc READ COMMITTED kết thúc trước khi gọi Student. PostgreSQL `lock_timeout` và `statement_timeout` chỉ áp dụng trong giao dịch, nên cả commit và rollback đều dọn chúng trước khi Hikari cấp lại connection. Write transaction, thứ tự khóa và outbox cùng giao dịch tiếp tục theo oracle hiện hành. Test PostgreSQL mới kiểm tái sử dụng cùng backend PID, rollback và reset isolation/timeout/autocommit/read-only, timeout khi pool hết kết nối, mượn lại sau release và từ chối mượn sau shutdown. Benchmark ghi tổng thời gian từng bước qua JMX sau khi tải kết thúc, gồm connection acquisition, Student preflight, transaction start và seat lock.

Lượt module đầu giữ tại `logs/s4-batch-4/hikari-recovery/module-verify.log`. Enrollment IT ghi 86 test, 4 failure và 2 error. Freshness check khi retry vẫn gọi DB clock ngoài giao dịch và bị guard timeout từ chối. Sửa bằng cùng template chỉ đọc. Hai fixture commit hooks trước đó bắt cả commit lookup chỉ đọc, nên trigger cập nhật Student và đóng kỳ trước write. Thu hẹp hook về commit ghi. Giữ nguyên điều kiện và assertion lock, retry, expiry và snapshot.

Lượt `final-modules.log` gặp class incremental có lỗi biên dịch ở overload Timer và biến registry trong fixture. Dùng đúng overload Supplier để bảo toàn kết quả seat lookup nullable, cấp registry cho fixture và chạy clean verify riêng hai module để xác minh bằng lớp biên dịch mới.

Clean module verification `-pl services/student,services/enrollment clean verify` exit 0. Student 12/12 IT, Enrollment 17/17 unit và 86/86 IT, 0 failure/error/skip. Enrollment gồm test pool và 6 ca concurrency failure. [Module log](../../logs/s4-batch-4/hikari-recovery/clean-modules.log).

Ba lượt Healthy-50 liên tiếp trên executable JAR production với fixture độc lập đều exit 0. p95 theo thứ tự 1.998,10 ms, 1.994,45 ms và 1.970,35 ms, mỗi lượt 50 accepted, 0 unexpected failure và 0 PostgreSQL connection rejection. Last-seat p95 2.583,05 ms, 1 accepted và 99 Business rejections. Lượt đầu CoreAcceptanceIT, FoundationSmokeIT và Student registration endpoint đạt 5/5. Hai lượt sau 1/1 mỗi lượt, 0 failure/error/skip. JMX ghi Student preflight tổng 24,325 / 15,222 / 20,485 s và seat lock tổng 9,687 / 13,762 / 14,347 s, bao gồm warm-up. Biên ngưỡng chỉ 1,90–29,65 ms. [Lượt 1](../../logs/s4-batch-4/hikari-recovery/stability-1.log) · [Lượt 2](../../logs/s4-batch-4/hikari-recovery/stability-2.log) · [Lượt 3](../../logs/s4-batch-4/hikari-recovery/stability-3.log).

Checkpoint tự động `20261214T040534344Z-16388` dừng ở Moodle smoke, root `NOT_RUN`. Moodle trả `invalidtoken`. Metadata xác nhận service và hai tài khoản còn active, một token đã hết hạn và tài khoản còn lại không có token hợp lệ. Gia hạn đúng hai token fixture theo thời hạn bảy ngày, dùng cùng service và quyền hiện hành. Moodle smoke xác nhận lại đủ năm REST functions và hai course, exit 0. Giữ cả hai volume và evidence lượt preflight lỗi. [Checkpoint preflight](../../logs/s4-batch-4/20261214T040534344Z-16388/checkpoint-errors.log).

Checkpoint tự động `20261214T040746844Z-5060` kết thúc exit 1, Maven exit 1 sau 2 giờ 24 phút, reactor 9/10. XML tổng hợp có 425 test, 1 failure và 2 error, 0 skip. Hai lỗi gốc độc lập:

- Healthy-50 k6 exit 99, p95 2.231 ms, 50 accepted, 0 unexpected failure và 0 PostgreSQL connection rejection. Last-seat exit 0, p95 2.636,30 ms, 1 accepted và 99 business rejections. Healthy HTTP waiting p95 1.973,66 ms, TCP connect p95 356,80 ms. Tổng Enrollment handler 42,09 s, acquisition 0,178 s trên 250 borrow, preflight 26,20 s, transaction start 0,096 s và seat lock 5,18 s, gồm warm-up ở các timer JMX. So với targeted, thời gian chờ khóa đã giảm nhưng p95 đầu cuối vẫn tăng. Dữ liệu này không hỗ trợ tăng pool hay đổi khóa. Cần phân rã tail theo cùng request qua Gateway, Enrollment và từng call Student, đồng thời lấy resource samples đúng cửa sổ burst. Các container test còn xuất hiện ngay sau checkpoint đã được Ryuk dọn. Chưa có bằng chứng về mức đóng góp của chúng trong cửa sổ Healthy-50.
- `MoodleRuntimeAcceptance#healthyCoreCommitsReachRealMoodleAndAccountingWithinTheS3Budget` lỗi EOF khi read-back tại dòng 122 sau UNENROL. Đây là lỗi transport trước HTTP headers, không phải lỗi token preflight và chưa có đủ evidence để kết luận nguyên nhân. Kiểm tra container không ghi OOM. Cần tái hiện riêng ca healthy AT-113 và đối chiếu từng request với Apache/container timestamps trước khi chạy lại root.

`S1GateTest` báo lỗi dây chuyền do đọc report CoreAcceptanceIT. S2/S3 acceptance gates và Failsafe verify cuối chưa chạy. npm ci, Vitest 10/10, build, WebFoundationBrowserIT/StudentBrowserIT và Playwright 3/3 + 2/2 PASS. 520 source hashes trước/sau khớp. Checkpoint JAR integrity đạt Analytics 74, ESB 108, Accounting 23 mục. Đối chiếu bổ sung JAR Student 37 và Enrollment 102 mục khớp SHA-256 nội dung đóng gói và chứa HikariCP 7.0.2. Moodle smoke sau root PASS, trạng thái và hai persistent volumes được khôi phục. Finalizer thấy exit 1 và không tick T-083/T-084. **S4 BATCH 4 BLOCKED**. Giữ Vitest moderate dev-only và production audit 0 advisory. [Root summary](../../logs/s4-batch-4/20261214T040746844Z-5060/root-verify.summary.xml) · [Performance](../../logs/s4-batch-4/20261214T040746844Z-5060/root-performance.log) · [Moodle restoration](../../logs/s4-batch-4/20261214T040746844Z-5060/root-environment.log).

## S4 Batch 4 — Đối chiếu latency và Moodle read-back

Root `20261214T040746844Z-5060` báo EOF trong fixture `MoodleRuntimeAcceptance.healthyCoreCommitsReachRealMoodleAndAccountingWithinTheS3Budget` dòng 122, sau sự kiện ENROL thành công. Nơi lỗi chính xác là lượt kiểm visibility của witness gọi `core_enrol_get_users_courses` bằng JDK HttpClient, trước khi kiểm target user. Adapter production xử lý kết nối đóng sớm thành MOODLE_CONNECTION retryable; worker đọc lại theo luồng reconciliation hiện có. Không có exception Moodle API hoặc HTTP status ở lần EOF. Dấu vết Apache cho thấy fixture trước đó nhận 200 tại 06:06:15 UTC, Reactor tiếp tục nhận 200 và access log fixture kế tiếp tại 06:06:20 khớp cửa sổ Apache KeepAlive 5 giây. Apache restart ghi lúc 06:08:45/51 thuộc ca outage tiếp theo. Đây là bằng chứng ủng hộ socket idle của fixture, chưa phải packet trace xác nhận socket nào bị đóng. Lượt targeted trước sửa fixture không tái hiện EOF, AT-113 20/20 từ 353 đến 2.946 ms.

Đổi riêng fixture để mỗi lượt đọc membership có JDK HTTP client mới, đóng ngay sau khi đọc. Giữ hai lượt đọc witness/target, HTTP timeout, assertion, cleanup và adapter. EOF vẫn là lỗi và không có retry mutation. [Apache timeline](../../logs/s4-batch-4/dual-blocker/moodle-original-agents.log) · [Ca targeted trước sửa](../../logs/s4-batch-4/dual-blocker/moodle-targeted.log).

Trace Healthy-50 thứ nhất ghép 50/50 bằng X-Correlation-Id trên snapshot chẩn đoán, giữ workload và cách tính k6. p95 2.510,80 ms, có overhead từ instrumentation, không dùng làm gate. Cùng request hậu tố 041 mất 2.538 ms, trong đó preflight 1.241 ms, chờ boundedElastic 389 ms và lấy khóa ghế 793 ms. Hai Student server spans khoảng 15 ms và 87 ms, phần còn lại nằm ngoài thời gian xử lý Student. Các p95 riêng gồm Gateway dispatch đến Enrollment ingress 586,75 ms, Enrollment ingress đến controller sau security/parse 258,47 ms, worker queue 347,26 ms, Student identity 817,44 ms, eligibility 453,86 ms, transaction start 81,78 ms, seat acquisition 948,74 ms, giữ khóa đến commit 73,83 ms, ghi registration 18,64 ms, ghi outbox 9,11 ms và commit 35,50 ms. Không cộng các p95. PostgreSQL thấy 20 session chờ tuple và hai session chờ transactionid cùng mẫu. EXPLAIN ANALYZE ngoài burst dùng `seat_ledger_pkey`, execution 0,060 ms. Không có bằng chứng cần thêm index cho seat lookup, bỏ Student call hoặc đổi logic khóa.

[Trace theo request](../../logs/s4-batch-4/dual-blocker/trace-first/correlated-summary.json) · [PostgreSQL waits](../../logs/s4-batch-4/dual-blocker/trace-first/healthy-pg.trace).

Targeted sau sửa fixture exit 0, 8/8 gồm MoodleAdapterIT 7/7 và S3 healthy integration 1/1. AT-113 đạt 20/20 trong 60 giây, 772–3.914 ms, có read-back thật sau ENROL/UNENROL. Trạng thái và volume Moodle được giữ trong targeted. [Moodle targeted](../../logs/s4-batch-4/dual-blocker/moodle-fresh-readback.log).

Trace Healthy-50 thứ hai thu đủ 50 request và 100 lượt Student, p95 2.297,70 ms, 50/50 accepted, k6 exit 99, 0 unexpected failure và PostgreSQL connection rejection. Dữ liệu channel (kèm hai call warm-up) có 102 response qua 30 channel, 25 channel reuse. Median trước khi gửi identity lần đầu 203,76 ms so với reuse 2,63 ms. Eligibility tương ứng 176,99 và 2,75 ms. Tail vẫn có reuse 485,69 và 460,96 ms. NET init đến connected p95 730,21 ms gồm scheduling, không đồng nhất với TCP handshake. Student identity processing p95 109,39 ms, eligibility processing 34,84 ms. Worker queue p95 519,31 ms, seat acquisition 873,81 ms, lock hold p95 86,79 ms. Mẫu PostgreSQL chạm 21 tuple waiters. Không thấy Full GC trong ba JVM được đo. Trong tám mẫu host quanh burst, tổng CPU tối đa 12,86%, queue tối đa 5, RAM trống tối thiểu 10.695 MiB, disk latency tối đa khoảng 6 ms. Chưa khoanh vùng được phần tail trước khi gửi trên kết nối tái sử dụng hoặc nguyên nhân delay đăng ký channel. Toàn bộ thay đổi instrumentation và correlation của k6 nằm trong snapshot bỏ qua bởi Git.

**BLOCKED tại Healthy-50**. Quyết định giữ nguyên Student 12/Enrollment 24 và runtime code. Hướng tiếp theo là ghép Netty event-loop enqueue/execute, socket connect/SYN và call send trên cùng channel, đồng thời đo lịch chạy boundedElastic trong burst để tách OS/network khỏi scheduler. Kiểm tra trên production artifact sau khi có thay đổi đo được, rồi mới chạy stability gate và full checkpoint. Không có full root mới trong lượt này. Checkbox T-083/T-084 giữ pending. [Trace 2](../../logs/s4-batch-4/dual-blocker/snapshot/tests/infrastructure/target/performance/correlated-summary.json) · [GC và host samples](../../logs/s4-batch-4/dual-blocker/trace2-cpu-io-window.log) · [Raw trace 2](../../logs/s4-batch-4/dual-blocker/trace-run-2.log).

## T-081 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Baseline `3c1a07e`, working tree sạch tại đầu batch. Batch 2 root `20261212T112619672Z-19992` có 414 tests, 0 failure/error/skip, exit 0. Hai bản Constitution 2.4.0 cùng SHA-256 `A1F62E34983769043A190CD127A8FFE77606ED2A5B85BD3E0334CCC1246F0752`. Môi trường Windows, Java 21.0.9, Docker Engine 29.9.3 và PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak theo image lock.

Diff gồm `AnalyticsController`, `AnalyticsHttp`, `AnalyticsSecurity`, `AnalyticsVisibility`, `AnalyticsReads`, `DashboardFreshness`, V6 và hai public Gateway routes. Các query chỉ dùng Analytics DB tại một snapshot statement READ COMMITTED. V6 lưu dạng dữ liệu đọc của baseline/sample/gap. Runtime Analytics ở phạm vi T-081 chỉ có quyền đọc các bảng evidence. Các fixture đặt evidence có kiểm soát để test API. D-04 runtime certification thuộc T-082.

Lệnh dùng `MAVEN_USER_HOME=D:\DevTools\Maven` và `-Dmaven.repo.local=D:/DevTools/Maven/repository`. Logs trong `logs/s4-batch-3/targeted/`.

| Gate | Lệnh và kết quả |
|---|---|
| Test-first | `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=AnalyticsApiIT,AnalyticsGatewayIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 1, 0 skip. JAR baseline Analytics trả 404 với oracle 401. Lượt đóng gói lại làm mất JAR Gateway khi ca red thứ hai khởi động. |
| Module | `mvnw.cmd -B -ntp -o -pl services/analytics,apps/gateway clean verify` exit 0, 7/7, 0 failure/error/skip. `t081-modules-verified.log`. |
| Infrastructure regression | Cùng lệnh Failsafe với `AnalyticsApiIT,AnalyticsGatewayIT,AnalyticsSchemaIT,AnalyticsInboxIT,IntegrationProjectionIT,FoundationSmokeIT` exit 0, 11/11, 0 failure/error/skip. `t081-targeted.log`. |
| Final targeted | Cùng lệnh Failsafe với `AnalyticsApiIT,AnalyticsGatewayIT,CohortEvaluationIT,FoundationSmokeIT` exit 0, 5/5, 0 failure/error/skip. `t081-targeted-final.log`. |
| Canonical contracts | `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dtest=OpenApiContractTest,ConstitutionMirrorTest surefire:test` exit 0, 19/19, 0 failure/error/skip. `t081-contract.log`. |

AT-141 kiểm FAILED v4 → SUCCESS v5 → FAILED v4 với event ID mới. Inbox giữ `IGNORED_STALE`, latest giữ SUCCESS v5, Gateway trả cùng RESOLVED alert, evidence và resolvedAt, failedTasks=0 và successfulTasks=1. Các ca HTTP kiểm JWT, 401/403, lọc vai trò trước pagination, lỗi filter và không route nội bộ. D-08 xác nhận cả issued và paid là chuỗi `"9382499223688525"`, giữ ngoài kỳ ra khỏi tổng. D-04 read oracle xác nhận unobserved/bootstrap INCOMPLETE, OPEN có evidence hợp lệ FRESH với snapshotComplete=false, sample quá hạn STALE và sample hợp lệ trở lại FRESH. AT-142 xác nhận CLOSED đã VERIFIED nhưng Student outage gây INCOMPLETE, snapshotComplete=true, academic vắng mặt và không phát sinh cohort/alert giả. Khi Student phục hồi, API đọc đúng cohort và LOW_CREDITS evidence. Runtime archive recovery và AT-107 fault matrix tiếp tục ở T-082. Browser assertions tiếp tục ở T-088.

## T-082 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Project Owner phê duyệt operational recovery với Analytics evidence còn nguyên và destructive recovery từ verified Analytics restore point. SDD §§25.2, 25.7, 30.6 và Constitution 2.4.0 được đối chiếu. Hai bản Constitution có cùng SHA-256. Amendment tại SDD §§25.7, 30.6, ADR, recovery runbooks và traceability matrix giữ nguyên first committed capture và S5 AT-111.

V7 cấp quyền riêng cho ghi mẫu và mở incident, giữ quyền chứng nhận baseline tại Analytics database owner. Capture worker kiểm durable authorization trước khi gọi Student và trước commit. Restore fence giữ historical captures, xóa mẫu vận hành từ checkpoint và giữ gap mở đến lần certify sau restore. Compose khởi động RabbitMQ plugin với secret riêng. Analytics theo dõi exact bindings, dependency readiness, Inbox processing và consistent queue depth. SYSTEM_ADMIN đọc health và metrics trên Analytics service. Dashboard dùng precedence hiện hành.

Maven Wrapper chạy offline với cache `D:/DevTools/Maven`. Gate module `-pl services/analytics,apps/gateway verify` exit 0, Analytics 8/8 và Gateway 1/1, 0 failure/error/skip. Các lượt infrastructure gọi `test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` với bộ chọn IT. Lượt red D-04-B thất bại do thiếu authorization schema, log `t082-d04b-red.log`. Lượt Compose trước khi fixture provision quorum secret và runtime dependencies gặp lỗi startup. Lượt Compose sau sửa qua config, Flyway, actual startup và operational sample valid.

`AnalyticsArchiveRecoveryIT` kiểm PostgreSQL 16.11 và RabbitMQ 4.1.4 thật với năm owner schema và controlled source cut. Catalog publish được broker confirm khi route Analytics mất. Manifest thiếu receipt làm certify rollback và để gap mở. Replay bằng publisher credential giới hạn kiểm hash, giữ ID, xác nhận mandatory delivery và phục hồi receipt. Chứng nhận sau đó đối chiếu envelope hash, version fingerprint và head payload rồi đóng gap trong cùng transaction. Replay lặp, stale và conflicting deliveries giữ latest SUCCESS và không tạo alert. Log `t082-archive-heads.log` và `t082-replay-freshness-final.log`.

`AnalyticsOperationsIT#missingBindingOnEmptyQueueIsPersistedAndSurvivesRestart` qua lived sample, observed OPEN bootstrap INCOMPLETE, quiet OPEN FRESH, broker stop/resume và binding gap lưu qua restart. Khi broker dừng, established OPEN thành STALE và unobserved term vẫn INCOMPLETE. `t082-runtime-final.log` exit 0, 3/3. `AnalyticsSchemaIT` và `CohortEvaluationIT` ở `t082-compose-restore-final.log` exit 0, 2/2, 0 failure/error/skip. Verified `pg_dump` khôi phục vào database cô lập và giữ original closure, capture, membership và LOW_CREDITS rows. Chạy restore fence thật làm mất hiệu lực mẫu cũ, ghi incident và giữ missing cohort INCOMPLETE với snapshotComplete=true và section academic vắng mặt. `t082-inbox-regression.log` exit 0, 7/7, 0 failure/error/skip cho Inbox, Integration projection và Foundation smoke.

Browser harness evidence cho T-083 dùng baseline Node 22.23.5, npm 10.9.9 và Vite 8.4.0. Vitest 4.1.2 (MIT) khai báo hỗ trợ Node 22 và Vite 8. Playwright Test 1.58.2 (Apache-2.0, Node >=18) pin Chrome for Testing và Chrome Headless Shell 145.0.7632.6, revision 1208. Chromium dùng BSD-3-Clause và có thông báo license thành phần kèm bản phân phối. Docker hiện có 16 CPU và khoảng 15.5 GiB RAM, ổ D còn khoảng 66 GiB. Các rủi ro cần xác minh khi setup gồm HTTPS issuer/CA, browser sandbox và tài nguyên khi chạy cùng infrastructure suites. Evidence này kiểm metadata chính thức, chưa cài đặt runner/browser hoặc thay đổi web lockfile. [Vitest package](https://raw.githubusercontent.com/vitest-dev/vitest/v4.1.2/packages/vitest/package.json) · [Playwright package](https://raw.githubusercontent.com/microsoft/playwright/v1.58.2/packages/playwright-test/package.json) · [Browser revisions](https://raw.githubusercontent.com/microsoft/playwright/v1.58.2/packages/playwright-core/browsers.json) · [Chromium license](https://raw.githubusercontent.com/chromium/chromium/145.0.7632.6/LICENSE)

`t082-cohort-verified.log` exit 0, 1/1, xác minh metric duplicate tăng sau closure replay rồi so sánh exact cohort và LOW_CREDITS state. `t082-replay-freshness-final.log` exit 0, 2/2, xác minh archive replay và Gateway ở ngưỡng backlog 60 giây, sample hết hạn, cùng AT-141 và oracle exact monetary đã có. Executable Analytics và Gateway JARs có manifest Start-Class, Boot launcher và đúng class entrypoint. Manual checkpoint [Batch 3](../../infra/verify-s4-batch-3.ps1) giữ các root suites, core benchmark isolation và JAR guards của Batch 2, thêm reports T-081/T-082. Cả hai task chờ Project Owner chạy root.

`powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\infra\verify-s4-batch-3.ps1 -PrepareOnly` exit 0. Run `20261213T000414114Z-18792` có 498 file trong isolated source manifest, SHA-256 của manifest đầu và cuối trùng nhau. Moodle health và smoke đạt, sau checkpoint khớp running state và tên hai persistent volume ban đầu. Maven Wrapper dùng cache `D:/DevTools/Maven`. `root-verify.exit.txt` ghi `NOT_RUN`.

## S4 Batch 3 — Manual root failure and fixture recovery

Original run `20261213T000718051Z-11380` tại HEAD `3c1a07e` có root/checkpoint exit 1, 422 test, 1 failure, 1 error, 0 skip và reactor 9/10. Primary failure là `OverduePaymentIT.evaluatesWithoutAnEventAndRetainsViolationAfterPaymentAndRestart:53`, tổng số alert expected 0, actual 1. `S1GateTest.requiredEvidenceAndNoSkippedTests` báo IllegalStateException từ `RequiredTestReports.requirePassed` khi đọc XML đã fail. S2 và S3 acceptance gates, Failsafe verify của infrastructure và smoke-report guard sau đó chưa chạy. S0 và lượt infrastructure integration-test đã chạy. Root XML, log, reports, performance và Moodle evidence của lượt gốc được giữ tại run directory.

Fixture dùng hai Analytics consumer, gửi PaymentRecorded trước InvoiceIssued và kiểm oracle cho trường hợp PAID được áp dụng trước issuance cũ. Publish confirm chỉ xác nhận broker đã nhận và định tuyến. PostgreSQL commit của hai consumer có thể theo thứ tự khác. Ca quá hạn này có thể áp dụng ISSUED trước, mở alert, rồi giữ alert RESOLVED sau payment. Root test kết thúc trong 27,5 giây, trước cửa sổ due 35 giây của invoice dùng để kiểm scheduler, kể cả sau làm tròn tới giây. Log XML chứa vòng đời PostgreSQL/RabbitMQ và stack trace. Run directory không có log Analytics riêng của fixture.

Probe test-first tạm thời giữ advisory lock của receipt PaymentRecorded trên PostgreSQL 16.11 thật. Trên RabbitMQ 4.1.4 với hai consumer, issuance commit và mở alert khi receipt PAID bị chặn. Nhả khóa cho payment commit để xác nhận alert RESOLVED và tái hiện expected 0, actual 1. Maven Failsafe exit 1, 1 test, 1 failure, 0 error/skip. Log `logs/s4-batch-3/targeted/t082-root-recovery-red.log`. Probe được thay bằng điều kiện fixture chờ đúng event ID có receipt `APPLIED` trước khi gửi InvoiceIssued cũ. Giữ nguyên oracle zero alerts, PAID và IGNORED_STALE, cùng các ca scheduler, payment, restart và lock race về sau. Production code và acceptance gates giữ nguyên.

Targeted recovery PASS trên PostgreSQL 16.11, RabbitMQ 4.1.4, JDK 21 và Maven cache `D:/DevTools/Maven`. `mvnw.cmd -B -ntp -o -Dmaven.repo.local=D:/DevTools/Maven/repository -pl services/analytics verify` exit 0, 8/8. `mvnw.cmd -B -ntp -o -Dmaven.repo.local=D:/DevTools/Maven/repository -pl tests/infrastructure -Dit.test=OverduePaymentIT,AnalyticsInboxIT,FoundationSmokeIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 0, 6/6, 0 failure/error/skip. Logs `t082-root-recovery-module.log` và `t082-root-recovery-regression.log` dưới `logs/s4-batch-3/targeted/`. T-081 và T-082 giữ `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`.

Recovery `PrepareOnly` run `20261213T092718701Z-23840` exit 0, 498 source files, SHA-256 manifest đầu và cuối cùng là `31082D8FD18EBD836D24CF8D631F51B3429C42538068EB57AEDFEC1ECF5F812C`. Moodle runtime smoke đạt, running state và hai persistent volume khớp trước/sau. Root exit marker `NOT_RUN`. Trạng thái `READY FOR MANUAL ROOT REVERIFICATION`.

## T-082 — S4-D04-A observer proof and archive coverage

Baseline HEAD `3c1a07e`. T-081 vẫn `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Observer proof từ lần chạy trước được giữ nguyên. Failsafe `AnalyticsQuorumObserverIT,AnalyticsOperationsIT#approvedObserverDistinguishesVerifiedEmptyFromAnUnacknowledgedDelivery` exit 0, 2/2, 0 failure/error/skip. `t082-quorum-final.log` ghi cùng một delivery chưa ACK với Management 0/0 và quorum 0/1. Lưu witness red gốc ở `t082-observer-witness.log`. Surefire `DashboardFreshnessTest,QuorumDepthObserverTest` exit 0, 4/4, 0 failure/error/skip, `t082-quorum-unit-verified.log`. Evidence dùng JDK 21 và Maven cache `D:/DevTools/Maven`.

Image RabbitMQ 4.1.4 đã pin chứa Ra 2.16.13 theo `ra.app`. Ra xác nhận quorum khi có peer và kiểm tra applied index trước khi truyền một state cho callback. Plugin xác minh identity và đếm ready/unacked từ cùng state. Endpoint GET nội bộ chỉ hỗ trợ queue/vhost cố định. Credential riêng bị từ chối trên Management overview và queue DELETE. Ca RabbitMQ thật xác nhận empty, confirmed ready, held unacked, ACK, NACK/requeue, timeout, queue bị xóa, broker outage và restart với message bền. Compose định nghĩa một broker node, nên ca restart bao phủ bầu lại leader trên cùng node. Failover sang node khác và mất đa số trên cluster nhiều node chưa được chạy. [S4-D04-A](../adr/sdd-v2.0-s4-analytics-frontend-decisions.md#s4-d04-a--quorum-depth-observation) · [Ra](https://github.com/rabbitmq/ra/blob/v2.16.13/src/ra_server.erl#L3270-L3387)

Client xác minh nonce, identity, kiểu và miền giá trị của hai count, đồng thời kiểm tra elapsed monotonic và UTC interval. Cận đầu request là timestamp bảo thủ. Module tests xác nhận malformed/expired observations bị loại, backlog 60 giây cho STALE và INCOMPLETE ưu tiên hơn operational failure. Persisted operational sampling và wiring Compose vẫn chờ T-082.

**RESOLVED — S4-D04-B approved.** Operational recovery uses intact Analytics evidence with the five producer archives and RabbitMQ. Destructive Analytics data loss requires the verified Analytics restore point under SDD §30.6; producer archives are not asserted to reconstruct Analytics-owned immutable cohort history. A missing committed capture remains INCOMPLETE, omits academic metrics, retains independent `snapshotComplete` semantics, records a durable blocker and prohibits replacement capture. Fresh bootstrap requires positive first-deployment evidence. This preserves the first committed cohort identity, capture time, closure and membership. See the approved [S4-D04-B amendment](../adr/sdd-v2.0-s4-analytics-frontend-decisions.md#s4-d04-b--recovery-scope-and-immutable-analytics-evidence).

Witness `CohortEvaluationIT` chạy với `mvnw.cmd -B -ntp -o -Dmaven.repo.local=D:/DevTools/Maven/repository -pl tests/infrastructure -Dit.test=CohortEvaluationIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests`. Exit 0, 1/1, 0 failure/error/skip trên PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak thật. Sau khi Student trở lại ACTIVE, cohort đã commit vẫn loại Student đó qua restart, còn Student API đưa Student vào kết quả. Hai lần đọc API cùng membership trả ID mới. Regression cũng giữ AT-142 trong thời gian Student outage. Log `logs/s4-batch-3/targeted/t082-cohort-recovery-witness.log`.

## S4 Batch 3 — Manual root verification PASS

Project Owner manual reverification `logs/s4-batch-3/20261213T093035478Z-23804/` completed with checkpoint exit 0 and root exit 0. `root-verify.summary.xml` reports 424 tests, 0 failures, 0 errors, 0 skips; reactor 10/10 SUCCESS and root duration 2h19m. Surefire and Failsafe suites, S0–S3 acceptance gates, and final required-report guards passed. The original failed run `20261213T000718051Z-11380/`, its report set, and the test-first red witness remain preserved. The `OverduePaymentIT` deterministic fixture repair has regression evidence in `logs/s4-batch-3/targeted/t082-root-recovery-regression.log` (6/6, no failures/errors/skips); the targeted module result is in `t082-root-recovery-module.log` (8/8).

The final checkpoint contains 498 source manifest rows and 498 final equivalence rows; every source and isolated-snapshot SHA-256 pair matches. Executable JAR guards passed: Analytics 74 entries, ESB 108, Accounting 23. Moodle runtime smoke passed before and after root; both Moodle containers returned to their original running state and the `sdu-s3-moodle_db` and `sdu-s3-moodle_data` persistent volumes were preserved. `git diff --check` and the byte-level Constitution 2.4.0 mirror check passed.

The batch root covered the required suites, including `AnalyticsApiIT`, `AnalyticsGatewayIT`, `AnalyticsArchiveRecoveryIT`, `AnalyticsOperationsIT`, `AnalyticsQuorumObserverIT`, `AnalyticsSchemaIT`, `CohortEvaluationIT`, and `OverduePaymentIT`, with all suite reports green. Targeted evidence above records AT-141 API latest-success/stale-event behavior, Gateway authorization/JWT, and the D-08 exact decimal string oracle `9382499223688525`; browser assertions remain at T-088. D-04-A evidence retains the Management API false-empty witness, Ra 2.16.13 consistent query and one-node restart/re-election proof; multi-node failover was not exercised or accepted. D-04-B recovery tests retain the immutable cohort, verify restore and missing-capture blocker, and recheck current operational freshness. Five producer archive inventory/cut, receipt/fingerprint reconciliation, audited binding repair/replay, duplicate/stale/conflict handling, AT-107/148/149 and Compose observability are evidenced in the T-082 test and runbook records above.

The separate original failure was a fixture delivery/commit ordering race, not a product defect: the recovered `OverduePaymentIT` waits for the exact payment receipt before sending the stale issuance event, while retaining its assertions. The original failed root evidence and red reproduction remain unchanged. S4 Batch 3 is **PASS** after root verification. T-081 and T-082 are complete. AT-141 browser/UI assertions remain assigned to T-088; AT-111, AT-160 and full-system concurrent performance remain in S5. No T-083 or Batch 4 work is included here.

## T-082 — Witness gốc của Management API

[S4-D04](../adr/sdd-v2.0-s4-analytics-frontend-decisions.md#s4-d04--freshness-and-auditable-baseline), [SDD §25.7](../sdd/SDD-v2.0.md#257-dashboard-freshness) và [runbook recovery, bước 4](core-messaging-recovery.md#s4-analytics-baseline-and-recovery) yêu cầu mẫu gồm ready và unacknowledged depth, đồng thời chỉ cập nhật mốc verified-empty bằng chứng có thể tin cậy. [T-082](../../specs/003-s4-analytics-frontend/tasks.md#batch-3--analytics-api-và-vận-hành) dùng mốc này cho AT-107, kể cả khi broker vừa restart.

Diff T-082 giới hạn ở `AnalyticsOperationsIT` và evidence này. Cả hai lượt dùng Maven Wrapper offline và cache `D:/DevTools/Maven`, trên Windows, JDK 21.0.9, Docker Engine 29.9.3 và RabbitMQ 4.1.4 theo digest trong `infra/images.lock.env`. Lượt red runtime còn dùng PostgreSQL 16.11 và Keycloak thật.

| Gate | Lệnh và kết quả |
|---|---|
| Test-first runtime | `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=AnalyticsOperationsIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 1, 1 test, 1 failure, 0 error/skip. Baseline ứng dụng chưa ghi operational sample. `t082-red.log`. |
| Probe trên broker thật | Cùng lệnh với `-Dit.test=AnalyticsOperationsIT#approvedObserverDistinguishesVerifiedEmptyFromAnUnacknowledgedDelivery` exit 1, 1 test, 1 failure, 0 error/skip. `t082-observer-witness.log`. |

Producer publish mandatory và nhận confirm. Test nhận đúng event ID từ quorum queue `sdu.analytics.events.v1` với manual ACK và giữ delivery chưa ACK. Passive declare trả ready=0. Observer nhận HTTP 200, state=running và ready/unacked=0/0 với cả endpoint mặc định lẫn `disable_stats=true&enable_queue_totals=true`. Khi delivery vẫn được giữ, endpoint totals sau đó mới báo unacked=1. Đây là trường hợp đếm 0 sai tại thời điểm Analytics lấy mẫu.

Trong bản broker đã pin, quorum queue totals đọc cache cập nhật theo tick và có nhánh trả toàn 0 nếu chưa có entry. Các trường ready/unacked của CLI có cùng nguồn. Quorum passive declare chỉ cung cấp ready và có nhánh trả 0 khi truy vấn leader thất bại. Management history lấy timestamp khi collector đọc metrics cache, vì vậy timestamp của lịch sử không chứng minh thời điểm quorum đo số liệu. [Queue totals và passive stat](https://github.com/rabbitmq/rabbitmq-server/blob/v4.1.4/deps/rabbit/src/rabbit_quorum_queue.erl#L1084-L1103) · [Quorum metric cache](https://github.com/rabbitmq/rabbitmq-server/blob/v4.1.4/deps/rabbit/src/rabbit_quorum_queue.erl#L1589-L1616) · [Management metric collector](https://github.com/rabbitmq/rabbitmq-server/blob/v4.1.4/deps/rabbitmq_management_agent/src/rabbit_mgmt_metrics_collector.erl#L94-L98)

Quyết định cần Project Owner phê duyệt là nguồn đo read-only có bằng chứng thời điểm và kết quả đọc ready/unacked từ quorum, cùng hành vi trả unknown khi nguồn đo thiếu hoặc thất bại. Dừng trước khi ghi baseline hoặc clear gap. Coverage của bounded cut qua năm producer archives, chín bindings và receipt/projection reconciliation, ma trận runtime AT-107/148/149, Compose gate và browser toolchain evidence của T-082 còn chờ. Manual root checkpoint yêu cầu cả hai targeted gates, nên Batch 3 chưa đến PrepareOnly. Hai task còn unchecked.

## S4 Batch 2 — manual root checkpoint

From the repository root, Project Owner runs `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\infra\verify-s4-batch-2.ps1`. Running the same command with `-PrepareOnly` checks preflight and source equivalence. The checkpoint uses an isolated copy of the tracked and relevant untracked source and preserves the Batch 1 clean verify, acceptance, executable JAR, and Moodle restoration checks. It additionally requires the three Analytics unit suites and the four Batch 2 integration suites.

Evidence for each invocation is written under `logs/s4-batch-2/<run-id>/`. The root result requires both exit files to report 0, matching SHA-256 source manifests, all reactor modules successful, successful mandatory acceptance and positive XML suite counts with zero failures, errors and skips. Inspect `root-verify.log`, `root-verify.summary.xml`, `root-jar-integrity.log`, `root-performance.log` and `root-environment.log` for acceptance, JAR integrity, performance and Moodle restoration. T-078–080 remain unchecked until this root evidence is confirmed.

## T-080 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Diff adds the latest logical Integration target projection, the S4-D02 failure rule, and V5 to materialize accepted Integration heads and evaluate latest failures at upgrade. Inbox, immutable fingerprint, target head, and alert effects share the existing transaction. Canonical producer schemas and events are unchanged.

| Gate | Command and result |
|---|---|
| Test-first | `mvnw.cmd -B -ntp -o -pl services/analytics test` exited 1 while the severity rule was absent. `IntegrationProjectionIT` against the T-079 JAR exited 1 with 2 failures, 0 errors/skips. Receipts were present without Integration alerts. |
| Module | `mvnw.cmd -B -ntp -o -pl services/analytics clean verify` exited 0, 4/4. See `t080-module.log`. |
| Targeted and infrastructure | `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=IntegrationProjectionIT,AnalyticsInboxIT,AnalyticsSchemaIT,FoundationSmokeIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exited 0, 9/9 with zero failures, errors or skips. See `t080-targeted.log`. |
| Final AT-141 oracle | Same command with `-Dit.test=IntegrationProjectionIT` exited 0, 2/2 with zero failures, errors or skips. See `t080-oracle-final.log`. |

AT-141 uses FAILED v4, SUCCESS v5, and redelivery of FAILED v4 with a new event ID. PostgreSQL records `IGNORED_STALE`, retains SUCCESS v5 in both heads, and retains the RESOLVED alert ID, severity, full last-violation evidence, resolvedAt and updatedAt after restart. The suite also proves unseen stale classification, known-version conflict quarantine, statusVersion/envelope mismatch quarantine, one Moodle target across re-enrollment, obsolescence resolution and reopening. Revoking alert INSERT induces rollback of receipt, fingerprint and both projection heads while RabbitMQ holds the delivery unacknowledged. A retry applies after restoration. AT-141 dashboard and API assertions remain assigned to T-081/T-088. T-082 owns D-04 runtime baseline/archive reconciliation. Full-system concurrent performance stays in S5.

## T-079 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Diff adds the Invoice full-state materializer, `OVERDUE_PAYMENT` v1 scheduler and rule, alert persistence, V4 backfill from accepted Inbox heads, the Billing fixture and targeted tests. Runtime and tools match T-078. The scheduler evaluates every 60 seconds, and invoice event evaluation is part of the Inbox transaction. Both paths serialize against Invoice rows. Payment resolves an existing alert while retaining its last violation evidence.

| Gate | Command and result |
|---|---|
| Test-first | `mvnw.cmd -B -ntp -o -pl services/analytics test` exited 1 while the overdue rule was absent. The first infrastructure red exited 1 (1 failure, 0 skip). Its event fixture used nanosecond timestamps for two deliveries and was corrected to canonical UTC precision. |
| Module | `mvnw.cmd -B -ntp -o -pl services/analytics clean verify` exited 0, 3/3. See `t079-module-final.log`. |
| First green | `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=OverduePaymentIT,AnalyticsInboxIT,AnalyticsSchemaIT,FoundationSmokeIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exited 0, 8/8 with zero failures, errors or skips. See `t079-targeted.log`. |
| Final infrastructure run | Same command with `-Dit.test=OverduePaymentIT,AnalyticsInboxIT,AnalyticsSchemaIT` exited 0, 6/6 with zero failures, errors or skips. See `t079-targeted-final.log`. |

AT-59 Analytics resolve, AT-104/105/106/144 and the applicable ordering/integrity assertions of AT-70/75/159: inclusive due boundary, scheduler without a new event, concurrent scheduler and Payment while the invoice row is locked, exact integer VND at maximum valid 24-credit pricing, Payment before Issued, stale and duplicate receipts, conflicting historical fingerprint quarantine, DRAFT/VOID absence, and resolved evidence after restart. The Billing fixtures pass the real Billing schema and have no producer event for DRAFT/VOID. API and frontend assertions stay at the mapped later tasks.

## T-078 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Baseline `9963e590e99c09099db4975c6c8fb6141693c425`, working tree clean before implementation. S4 Batch 1 root checkpoint `20261212T054243172Z-19836` passed 405/405, reactor 10/10. Constitution mirrors share SHA-256 `A1F62E34983769043A190CD127A8FFE77606ED2A5B85BD3E0334CCC1246F0752`. Windows, Java 21.0.9, Docker Engine 29.9.3, pinned PostgreSQL 16.11, RabbitMQ 4.1.4 and Keycloak fixture. Local targeted logs are under `logs/s4-batch-2/targeted/`.

Diff covers the Analytics scoped HTTP client, canonical page and ACTIVE cohort validators, fenced snapshot worker and persistence, LOW_CREDITS v1 and Flyway V3. V3 retains course code in staging for the §11.5 digest after restart. Test changes cover the Analytics unit suite, `CohortEvaluationIT`, `SnapshotProgressIT`, the migration upgrade oracle and the shared real-provider harness.

| Gate | Command and result |
|---|---|
| Test-first | `mvnw.cmd -B -ntp -o -pl services/analytics test` exited 1 with the rule missing. The initial `CohortEvaluationIT` against the Batch 1 JAR exited 1 (1 failure, 0 skipped). Its first polling query also asserted on an absent projection before the receipt arrived. The revised poll allows an absent row while waiting for VERIFIED. |
| Module | `mvnw.cmd -B -ntp -o -pl services/analytics clean verify` exited 0, 2/2 unit tests, JAR repackaged. |
| First infrastructure run | `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=CohortEvaluationIT,SnapshotProgressIT,AcademicProjectionIT,AnalyticsSchemaIT,FoundationSmokeIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exited 1, 8 tests, 1 failure, 0 errors/skips. The fresh-schema oracle counted 3 migrations where Batch 1 expected 2. The upgrade oracle now runs the 2 baseline migrations first and checks exactly 1 subsequent migration and 0 after restart. |
| Final infrastructure run | Same command exited 0, 8/8 with zero failures, errors or skips. `t078-targeted-final.log` includes the V3 upgrade and real Compose readiness. |

AT-24/103/142/143 and the Analytics snapshot portions of AT-129–131: scoped Enrollment and Student calls with real Keycloak, empty and multi-page snapshots, identity/count/hash checks, duplicate and conflicting rows, timeout, invalid cursor and restart from committed cursor. A replaced claim could write neither staging/cursor nor VERIFIED. A rejected cursor write rolled back the page. No early publication or cohort fabrication. Cohort reflects Student status at capture and survives restart. LOW_CREDITS evidence includes the zero- and 11-credit cases, while 12 credits passes the rule. Late registration delivery leaves final rows and alert evidence intact. API/dashboard assertions remain at their mapped tasks.

## S4 Batch 1 — PASS · 2026-12-12

Manual checkpoint `20261212T054243172Z-19836` do Project Owner chạy đạt checkpoint exit 0 và root exit 0. Root `clean verify` hoàn tất trong 1 giờ 54 phút, reactor 10/10 SUCCESS. Summary XML ghi 405 tests, 0 failure, 0 error, 0 skipped; raw log xác nhận 223 integration tests rồi lần lượt S1, S2, S3 acceptance gates đều PASS, tiếp đến `require-smoke-test-results`, Maven `BUILD SUCCESS`. Giữ nguyên [root log](../../logs/s4-batch-1/20261212T054243172Z-19836/root-verify.log), [summary XML](../../logs/s4-batch-1/20261212T054243172Z-19836/root-verify.summary.xml), exit codes, môi trường, performance, source manifest và equivalence CSV. [Checkpoint script](../../infra/verify-s4-batch-1.ps1)

Manifest và equivalence cuối đều có 443 mục; mỗi path, source SHA-256 và snapshot SHA-256 trùng nhau trước/sau root. Integrity guard xác nhận các class/resources trong JAR Analytics 26/26, ESB 108/108 và Accounting 23/23 khớp snapshot SHA-256. Constitution 2.4.0 mirror cũng bằng byte và cùng SHA-256.

`CoreAcceptanceIT` đạt healthy-50 50/50 accepted, p95 1.586,25 ms, 23,44 req/s; last-seat 1 accepted/99 business rejections, p95 1.869,40 ms. Cả hai k6 exit 0, không unexpected failure hay PostgreSQL connection rejection. Moodle chỉ bị cô lập trong benchmark core-only; được khôi phục trong `finally`, named volumes `sdu-s3-moodle_db` và `sdu-s3-moodle_data` được giữ nguyên. Runtime verification trước root và sau recovery PASS; inventory container/volume trước/sau recovery trùng nhau. AT-113 đạt 20/20 trong 60 giây (855–2.679 ms). Accounting, Moodle và ESB outage recovery đều PASS.

Root đã xác minh targeted suites T-075–077 cùng regression `BillingFinalizationRecoveryIT` (5/5) và `CoreAcceptanceIT` (2/2). Kết quả targeted và nguyên nhân lượt root lỗi đầu được giữ bên dưới; evidence lượt lỗi đầu `20261212T032251138Z-12776` không bị thay thế. Vì mọi targeted và mandatory root gates đều PASS, T-075, T-076 và T-077 được hoàn tất. AT coverage Batch 1 nằm tại task definitions: AT-66–68, 70–76, 75, 109–110, 140, 148–149, 159 theo các phần áp dụng cho Inbox, projection và isolation; AT-113 cùng fault/recovery assertions có kết quả root nêu trên. D-04 runtime baseline/archive reconciliation vẫn thuộc T-082; full-system concurrent performance vẫn thuộc S5.

## S4 Batch 1 — Root failure recovery · 2026-12-12

Checkpoint đầu `20261212T032251138Z-12776` có checkpoint exit 1, Maven exit 1 và 403 ca đã có báo cáo, 2 failure, 1 error, 0 skip. Manifest của 443 tệp khớp SHA-256 trước/sau. JAR Analytics 26, ESB 108 và Accounting 23 mục khớp từng byte với class/resources. Moodle được phục hồi với hai volume gốc. [Root XML](../../logs/s4-batch-1/20261212T032251138Z-12776/root-verify.summary.xml) · [Raw log](../../logs/s4-batch-1/20261212T032251138Z-12776/root-verify.log)

- **Primary** `BillingFinalizationRecoveryIT#staleWorkerCannotApplyAfterItsTokenIsReplaced` timeout tại dòng 229 khi tạo run rỗng thứ hai, sau khi replacement token của run đầu đã commit. Fixture dùng `freeze()` để đợi trạng thái tức thời `SNAPSHOT_VERIFIED` trong lúc issuer đang chạy và có thể chuyển ngay sang `PROCESSING` rồi `SUCCESS` giữa hai lần polling. XML cũ không lưu trạng thái cuối của run rỗng. Oracle mới đợi `SUCCESS` và kiểm một audit `FINALIZATION_SNAPSHOT_VERIFIED` đã commit cho chính run đó. Giữ các assertion replacement token, stale worker không ghi và recovery của run đầu. [XML gốc](../../logs/s4-batch-1/20261212T032251138Z-12776/verify-src/tests/infrastructure/target/failsafe-reports/TEST-vn.sdu.infrastructure.BillingFinalizationRecoveryIT.xml)
- **Primary** `CoreAcceptanceIT#healthy50ConcurrentRegistrations` lỗi threshold với k6 exit 99, p95 3.017,75 ms so với ngưỡng < 2.000 ms, 50/50 accepted, zero unexpected failure và zero PostgreSQL connection rejection. Last-seat qua với 1 accepted và 99 business rejections. Mã benchmark, workload k6, fixture core, image lock và realm khớp SHA-256 với S3 Batch 7. Benchmark chỉ khởi chạy Student, Catalog, Enrollment, Billing, Gateway và fixture hạ tầng. Analytics thuộc profile s4 và không chạy trong benchmark. [XML gốc](../../logs/s4-batch-1/20261212T032251138Z-12776/verify-src/tests/infrastructure/target/failsafe-reports/TEST-vn.sdu.infrastructure.CoreAcceptanceIT.xml)
- **Dây chuyền** `S1GateTest#requiredEvidenceAndNoSkippedTests` ném `IllegalStateException` từ `RequiredTestReports.requirePassed` tại XML Billing. Đó là guard báo cáo chạy bên trong S1 gate. Maven dừng trước các S2/S3 gates và guard tổng hợp tại cuối verify của infrastructure. [XML gốc](../../logs/s4-batch-1/20261212T032251138Z-12776/verify-src/tests/infrastructure/target/surefire-reports/TEST-vn.sdu.infrastructure.S1GateTest.xml)

S3 Batch 7 đạt healthy p95 1.710,90 ms và 58,65 giây tổng handler time so với 106,64 giây ở lượt lỗi. Hai lượt cùng i5-13400F, Windows/JDK 21.0.9, Docker 29.9.3/Compose 5.7.1, 16 logical CPU và 15,53 GiB RAM Docker. Root lỗi thiếu số đo contention tại thời điểm k6. Quan sát recovery thấy Ubuntu WSL dừng, Docker Desktop WSL2 chạy, hai fixture Moodle và không có workload container ngoài test/fixture. Giới hạn isolation theo cách đã dùng ở S3, tạm dừng hai container Moodle trong `runK6`, khôi phục ngay trong `finally`. Checkpoint chỉ bật isolation cho `CoreAcceptanceIT`. Các bài kiểm thử Moodle thật vẫn chạy trong root. [S3 performance](../../logs/s3-batch-7/20261211T170513585Z-14344/root-performance.log) · [Môi trường recovery](../../logs/s4-batch-1/recovery-20261212/host-diagnosis.log)

Ba suite Analytics trong root ban đầu đạt 7/7. AT-113 đạt 20/20 trong 60 giây và các ca phục hồi Accounting/Moodle/ESB đều qua.

Recovery dùng `mvnw.cmd -B -ntp -o -pl apps/gateway,services/student,services/catalog,services/enrollment,services/billing -am package`, exit 0, reactor 6/6. Đối chiếu SHA-256 từng class/resource bên trong năm JAR core giữa package targeted, root lỗi và S3 Batch 7 đều khớp. Cả hai suite dùng `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=<suite> test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests`.

| Suite | Exit | Kết quả targeted |
|---|---|---|
| `BillingFinalizationRecoveryIT` | 0 | 5/5, zero failure/error/skip. PostgreSQL, RabbitMQ và Keycloak thật. Dùng `-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS`. |
| `CoreAcceptanceIT` | 0 | 2/2, zero failure/error/skip. `SDU_CORE_BENCHMARK_ISOLATE_MOODLE=true`. Healthy-50 p95 **1.548,75 ms**, 50 accepted. Last-seat-100 p95 **1.827,45 ms**, 1 accepted và 99 business rejections. Cả hai có k6 exit 0, zero unexpected failures và zero PostgreSQL connection rejections. |

Probe isolation đầu dừng trước k6. Hai container đã dừng nhưng Compose `ps` trả LF cho danh sách rỗng. Sửa parsing bằng `strip()`, xác minh lại isolation và đo workload đúng một lượt. Sau cả hai benchmark, checksum của danh sách container/volume trước–sau khớp nhau và `infra/moodle/verify.ps1` exit 0 với năm REST functions. [Probe](../../logs/s4-batch-1/recovery-20261212/core-isolation-probe.log) · [Billing targeted](../../logs/s4-batch-1/recovery-20261212/billing-recovery.log) · [Core targeted](../../logs/s4-batch-1/recovery-20261212/core-recovery.log) · [Moodle sau recovery](../../logs/s4-batch-1/recovery-20261212/moodle-restored.log)

Root tiếp theo vẫn là manual checkpoint do Project Owner thực thi. T-075–077 chờ root evidence.

## T-077 — PASS

Diff thêm `AcademicProjection`, nối projection vào transaction của Inbox, giữ full-state head cho ordering, thêm `AcademicProjectionIT` và tái sử dụng fixture runtime. Student, Section, Term Open/Close và Registration Create/Cancel được materialize từ canonical events. Closed ghi bền vững closure ID, closedAt, count, hash và snapshot work cùng Inbox. T-077 chỉ ghi handoff cho worker của T-078.

| Lệnh | Exit | Kết quả |
|---|---|---|
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=AcademicProjectionIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 1 | Red, 2 failure, 0 skip trên PostgreSQL/RabbitMQ. Thiếu tombstone, và Closed receipt commit khi quyền ghi snapshot work bị thu hồi do runtime cũ chưa thực hiện handoff. Trước lượt red có một lỗi compile khi tách fixture, đã sửa. |
| `mvnw.cmd -B -ntp -o -pl services/analytics clean verify` | 0 | Build/repackage mới qua. Lượt integration dùng JAR trước bản đồng nhất kiểu số JSONB đã được dừng. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=AcademicProjectionIT,AnalyticsInboxIT,FoundationSmokeIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 7/7 IT, gồm academic 2, Inbox regression 3 và foundation 2. Zero failure/error/skip. |

Windows, JDK 21.0.9, Docker Desktop 29.9.3, PostgreSQL 16.11 và RabbitMQ 4.1.4 theo image lock. Xác minh Section bất biến, Cancel trước Create, registration ID độc lập khi đăng ký lại, cộng tín chỉ không lặp, projection đến trước lifecycle, CLOSED trước OPEN, hash/count/closedAt bền vững, rollback toàn bộ khi lỗi local effect và restart/redelivery. Phủ phần Analytics của AT-70/75/140/159 và NV-11/19/24. Manual root checkout dùng [checkpoint Batch 1](../../infra/verify-s4-batch-1.ps1). Chỉ tick T-075–077 sau khi xác minh root evidence.

## T-076 — PASS

Diff gồm consumer Analytics, validation từ envelope và chín JSON Schema canonical, repository Inbox, Flyway V2 cho full-state heads, wiring RabbitMQ và `AnalyticsInboxIT` với socket barrier test-only. Receipt và lịch sử fingerprint append-only. Locks theo event ID rồi aggregate, so hash của version đã thấy trước khi phân loại stale. Receipt, fingerprint và full-state head cùng transaction. Xử lý poison dùng quarantine PostgreSQL, backoff khi DB không sẵn sàng và manual ACK sau commit.

| Lệnh | Exit | Kết quả |
|---|---|---|
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=AnalyticsInboxIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 1 | Red sau khi sửa metadata AMQP của fixture. 1 failure, 0 skip, không có receipt khi runtime thiếu consumer. |
| `mvnw.cmd -B -ntp -o -pl services/analytics clean verify` | 0 | Build và repackage qua; oracle thực thi nằm trong module infrastructure. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dtest=EventContractTest -Dit.test=AnalyticsInboxIT,AnalyticsSchemaIT,FoundationSmokeIT,RabbitTopologyIT test-compile surefire:test@default-test failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 4 contract + 13 IT. Inbox 3, schema/runtime 2, foundation 2, topology 6. Zero failure/error/skip. |

Windows, JDK 21.0.9, Docker Desktop 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 theo image lock. Bao phủ duplicate và canonical serialization, hai consumer song song, conflict receipt và known stale version, giữ head, sáu aggregate type qua đủ chín route, SQL rollback trước commit, restart/redelivery sau commit trước ACK, mất quyền ghi quarantine và mất quyền kết nối DB, broker DLQ tạm vắng và recovery. Truy vết phần Analytics của AT-66–68, 70–76, 149 và 159 trong phạm vi consumer. AT-148 và đối soát archive/baseline S4-D04 vẫn chờ T-082. Root checkpoint chờ Project Owner.

## T-075 — PASS

Baseline `951961b`, Constitution 2.4.0 với hai bản SHA-256 trùng. Diff gồm executable JAR, JDBC/transaction manager và Flyway V1 của Analytics, bootstrap/runtime Compose và ba fixture/test infrastructure. Schema dành cho projection, Inbox, lịch sử fingerprint, quarantine, closure và snapshot work/staging, cohort, Integration evidence và ba rule v1. Runtime dùng `analytics_runtime`. Flyway migrate/validate dùng `analytics_migration`.

| Lệnh | Exit | Kết quả |
|---|---|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=AnalyticsSchemaIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 1 | Red, 1 error, 0 skip vì thiếu Analytics migration. PostgreSQL thật đã khởi động. |
| `mvnw.cmd -B -ntp -o -pl services/analytics clean verify` | 0 | Compiler, Maven Enforcer và Spring Boot repackage qua. Integration suite của tính năng nằm trong module infrastructure. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=AnalyticsSchemaIT,DatabaseIsolationIT,FoundationSmokeIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 8/8, gồm 2 Analytics schema/runtime, 4 isolation và 2 foundation smoke, zero failure/error/skip. Lượt trước 6/7 do fixture dùng cổng trước khi restart. |

Windows, JDK 21.0.9, Docker Desktop 29.9.3, PostgreSQL 16.11 và RabbitMQ 4.1.4 theo image lock. Compose `config --quiet`, migration launcher và actual readiness của JAR trên Compose đều qua. Xác minh role không DDL/cross-DB, ba seed v1, constraint Inbox, quyền append-only và dữ liệu còn sau PostgreSQL restart với Flyway idempotent. Phủ isolation §10 và phần persistence của AT-110. Quét log AT-109 và baseline/recovery S4-D04 chờ các gate có phạm vi tương ứng. Root checkpoint chờ Project Owner.

## T-074 — S3 Batch 7 PASS · 2026-12-12

- Baseline `351f70a`, working tree sạch khi bắt đầu. T-062–T-073 verified, S0/S1/S2 GO và Batch 6 root 384/384. `check-prerequisites.ps1 -Json -RequireTasks -IncludeTasks` exit 0 với `specs/002-s3-camel-esb`. Hai bản Constitution 2.3.0 trùng SHA-256 `C679CB799B7D53171A6F7992D70286B53F5D318749CFA9E89B2E2D719C922572`.
- Diff gồm S3 gate và cấu hình report trong `tests/infrastructure`, oracle Camel/Moodle/Accounting và fixture liên quan, ma trận nghiệm thu S3, script `infra/verify-s3-batch-7.ps1` và hồ sơ này. Runtime production, API/event contracts và applied migrations giữ nguyên.
- Targeted chạy trên Windows, Java 21.0.9, Docker 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0 và Moodle 4.5.16. `.\mvnw.cmd -B -ntp -pl apps/gateway,services/student,services/catalog,services/enrollment,services/billing,integrations/camel-esb,external/legacy-accounting-soap -am package` trong snapshot exit 0, reactor 8/8 và 21 unit đạt. Kiểm tra executable ESB 108 và Accounting 23 class/resource khớp SHA-256. JAR ESB cũ tại working tree thiếu `IntegrationCircuit`, nên lượt in-place được dừng và thay bằng bản đóng gói cô lập. [Package](../../logs/s3-batch-7/targeted-package.log) · [JAR integrity](../../logs/s3-batch-7/root-jar-integrity.log)
- `.\mvnw.cmd -B -ntp -pl tests/infrastructure surefire:test@default-test` exit 0, **33/33**, zero failure/error/skip. S3 gate red qua `surefire:test@s3-acceptance-gate` exit 1 do thiếu XML CoreRecoveryIT, đúng oracle nonzero. [Unit](../../logs/s3-batch-7/targeted-unit.log) · [Gate red](../../logs/s3-batch-7/s3-gate-red.log)
- `.\mvnw.cmd -B -ntp -pl tests/infrastructure "-Dsdu.repository.root=<gate-aggregate>" surefire:test@s3-acceptance-gate` exit 0, **1/1**. Hồ sơ tổng hợp dùng XML đã đạt từ T-072/T-073 và các testcase targeted mới nhất của T-074. Root sạch sẽ tạo toàn bộ báo cáo mới và chạy S3 gate trong Maven verify. [Gate aggregate](../../logs/s3-batch-7/s3-gate-aggregate.log)
- Lượt `.\mvnw.cmd -B -ntp -pl tests/infrastructure "-Dit.test=MoodleRuntimeAcceptance,AccountingAdapterIT#billingCommitsDuringActualOutageAndEsbPostsOnceAfterRestart,CoreRecoveryIT#expiredOutboxAfterRestart,IntegrationOutboxIT#retriesUnchangedStatusEventAfterRealBrokerConfirmTimesOut,IntegrationInboxIT#redeliversOnBothSidesOfCommitAndKeepsOneEffect+concurrentConsumersSerializePairVersions,FoundationSmokeIT" test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 1, 11/12 đạt. PostgreSQL từ chối fixture healthy đã truyền đảo thứ tự termId và studentId, dẫn đến dùng lại khóa kỳ Billing. Sửa fixture và dùng hai event hợp lệ Cancel R1 v2 / Create R2 v3 cho AT-75. Cùng lệnh Failsafe với `-Dit.test=MoodleRuntimeAcceptance#healthyCoreCommitsReachRealMoodleAndAccountingWithinTheS3Budget,IntegrationInboxIT#concurrentConsumersSerializePairVersions` exit 0, **2/2**. Tổng hợp theo testcase dùng kết quả mới nhất **12/12**, zero failure/error/skip. [Lượt đầu](../../logs/s3-batch-7/targeted-final.log) · [Chạy lại](../../logs/s3-batch-7/targeted-recheck.log) · [XML tổng hợp và SHA-256 báo cáo nguồn](../../logs/s3-batch-7/targeted-summary.xml)
- AT-14/15 thấy active enrolment và xác nhận vắng mặt trên Moodle thật, mỗi task một logical attempt. AT-17/114 giữ ACTIVE khi Moodle web dừng, rồi đạt SUCCESS. Ca ESB dừng giữ CANCELLED và đồng bộ UNENROL sau restart. AT-18/19/158 giữ PAID, payment, audit và outbox trong lúc JVM simulator dừng. Sync RETRYING độc lập, sau restart giữ một ledger row và reference gốc sau redelivery. AT-13 Camel tạo một effect sau producer crash, AT-64 timeout giữ event ID/body, AT-66/67 giữ đúng một effect qua hai cửa sổ commit/ACK, AT-75 giữ pair version mới.
- AT-113 dùng commit timestamp thật của PostgreSQL. 5 ENROL, 5 UNENROL và 10 SUBMIT_PAYMENT đạt **20/20** dưới 60 giây, khoảng **363–2.963 ms**. Mẫu healthy không có fault injection. Các lỗi Moodle, ESB và Accounting có kịch bản riêng. P0/P1 và blocker quy phạm đã biết còn 0. [Ma trận FR/SC/US và AT](s3-acceptance.md) · [AT-113](../../logs/s3-batch-7/targeted-recheck.log)
- Project Owner chạy `.\mvnw.cmd -B -ntp clean verify` qua checkpoint PowerShell. Kết thúc 02:04:01 ngày 2026-12-12 (UTC+07:00), checkpoint/root exit 0. Reactor 10/10, **395/395 PASS** từ 94 XML gốc, zero failure/error/skip. S3GateTest 1/1, các gate S0/S1/S2 và `require-smoke-test-results` đạt. Đối chiếu 421 file với hai manifest và snapshot, kiểm lại từng class/resource trong ESB (108) và Accounting (23). Ba file chốt hồ sơ được cập nhật sau đối chiếu. [Root log](../../logs/s3-batch-7/20261211T170513585Z-14344/root-verify.log) · [Root XML](../../logs/s3-batch-7/20261211T170513585Z-14344/root-verify.summary.xml)
- Root xác nhận AT-14/15 và các ca outage bắt buộc. AT-113 20/20 trong 775–3.242 ms. Healthy-50 đạt 50/50, p95 1.710,90 ms. Last-seat-100 đạt 1 thành công và 99 business rejections, p95 1.857,75 ms. Hai phép đo core có 0 lỗi ngoài dự kiến và 0 PostgreSQL connection rejections. Moodle verification đạt trước/sau root và giữ hai volume. [Performance](../../logs/s3-batch-7/20261211T170513585Z-14344/root-performance.log) · [Runtime](../../logs/s3-batch-7/20261211T170513585Z-14344/root-environment.log)
- Đối chiếu đầy đủ AT bắt buộc, FR-S3-01–10, SC-S3-01–05 và US1–US4. Không còn P0/P1 hoặc blocker quy phạm. Hoàn tất T-074 và chốt **S3 Acceptance Gate GO**. AT-141 giữ ở S4. AT-111, AT-160 và full-system concurrent performance giữ ở S5. S4 chờ chỉ thị thực thi riêng. [Hồ sơ nghiệm thu S3](s3-acceptance.md)

## T-073 — S3 Batch 6 PASS · 2026-12-11

- Baseline `a492efc`, working tree sạch, T-072 và root Batch 5B 382/382 PASS. `check-prerequisites.ps1 -Json -RequireTasks -IncludeTasks` exit 0 với thư mục `specs/002-s3-camel-esb`. Constitution 2.3.0 và bản mirror cùng SHA-256 `C679CB799B7D53171A6F7992D70286B53F5D318749CFA9E89B2E2D719C922572`.
- Phạm vi diff dự kiến gồm `infra/compose/compose.yaml`, runtime cấu hình/observability của `integrations/camel-esb` và `external/legacy-accounting-soap`, oracle Compose/restart và bootstrap Flyway tại `tests/infrastructure`, cùng runbook bootstrap/Moodle. Dùng lại SQL bootstrap, RabbitMQ definitions và Keycloak realm hiện có. Migration đã applied giữ nguyên.
- Docker preflight ghi 16 CPU, 16.672.223.232 byte RAM VM, khoảng 75,71 GiB trống trên ổ D tại kiểm tra đầu, hai container Moodle đang chạy với DB healthy. Batch 5B đo core p95 1.708,45 ms trong lúc Moodle dừng. Bằng chứng đó thuộc baseline core. [Môi trường](../../logs/s3-batch-6/environment.log)
- Red `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=ComposeSmokeIT#s3ProfileStartsPrivateIntegrationAndAccounting' test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 1, 1 test, 1 failure, 0 error/skip. `config --services` thiếu `camel-esb` và `legacy-accounting-soap`. [Log red](../../logs/s3-batch-6/compose-red.log)
- Build hai JAR qua `./mvnw.cmd -B -ntp -pl integrations/camel-esb,external/legacy-accounting-soap -am package` exit 0. Compose config render được. Lượt actual smoke đầu dừng tại startup Accounting vì readiness group tham chiếu sai tên health contributor. Đã sửa liên kết readiness và build lại, exit 0. Targeted runtime đang xác minh. AT-12/26/61–65/76/85–87/89–90/109–110/148–149/156–157 chỉ được ghi đạt theo oracle thực tế. [Log build](../../logs/s3-batch-6/package-observability.log) · [Smoke đầu](../../logs/s3-batch-6/compose-first.log)
- Lượt `targeted-deployment` exit 1, **6/8 đạt**, 1 failure, 1 error, 0 skip. `DatabaseIsolationIT` 4/4 và `FoundationSmokeIT` 2/2 dùng PostgreSQL/RabbitMQ thật. Compose đã khởi động runtime và qua route Integration với Keycloak. Oracle nội bộ được đồng bộ theo phản hồi 403 của Gateway Security. `RestartPersistenceIT` xác nhận Billing ghi PAID khi Accounting bị dừng, đồng thời thấy retry, latency và remote `DEGRADED`; sau khi dừng ESB, Gateway đã vượt timeout của client trước khi trả 503. Đã đặt connect timeout 2 giây và response timeout 7 giây riêng cho upstream Integration, giữ nguyên đường dẫn và retry policy. [Log targeted](../../logs/s3-batch-6/targeted-deployment.log)
- Request qua DNS riêng `web` tới Moodle thật nhận 303 vì Host không trùng canonical URL. Probe read-only gửi `Host: 127.0.0.1:18880` qua chính mạng riêng trả HTTP 200 và đúng course fixture, exit 0. Cấu hình mới giữ nguyên Moodle runtime, volumes, canonical URL, allowlist và token file. ESB tiếp tục không đi theo redirect. Oracle Compose cuối cần xác nhận từ chính container ESB.
- Lượt `targeted-recovery` exit 1, **11/12 đạt**, 1 failure do 303 Moodle, 0 error/skip. `IntegrationGatewayIT` 1/1, `IntegrationMessagingRecoveryIT` 1/1, `IntegrationOutboxIT` 2/2, `IntegrationWorkerIT` 5/5, một ca `MoodleReconciliationRuntimeAcceptance` và ca restart S3 đều đạt. Restart xác minh Gateway trả 503 khi ESB dừng, core vẫn phục vụ, Billing `PAID` và ledger giữ nguyên posting đã nhận, retry tiếp tục từ task cũ. Các oracle quan sát được outbox age, mandatory return, queue depth, retry, trạng thái breaker, lease hết hạn và drift thật. Docker snapshot sau recovery ghi ESB 342 MiB / 896 MiB và Accounting 201 MiB / 640 MiB. PostgreSQL thấy 4 kết nối `legacy_accounting_runtime`. Lượt cuối bổ sung đối chiếu mapping, reconcile schedule qua restart, một restart SOAP độc lập và kiểm tra log redaction. [Log recovery](../../logs/s3-batch-6/targeted-recovery.log) · [XML](../../logs/s3-batch-6/targeted-recovery.summary.xml)
- `targeted-final` đã qua `ComposeSmokeIT` S3 **1/1**, 0 failure/error/skip, trên build ESB có canonical Host. Kiểm tra Compose config, thứ tự bootstrap, các port nội bộ, auth Gateway và SOAP, verified Moodle mappings qua chính container ESB. Cắt riêng đường mạng Moodle của ESB cho thấy `DEGRADED` trong khi ESB readiness và Enrollment read còn hoạt động. Gắn lại mạng, worker retry thành công với Moodle thật. Moodle web và PostgreSQL tiếp tục chạy trên volumes hiện có. [Log targeted cuối](../../logs/s3-batch-6/targeted-final.log)
- Khi `targeted-final` kết thúc, tổng **3/4 đạt**, exit 1, 1 failure, 0 error/skip. Hai ca inbox quan sát đúng số duplicate và quarantine. Oracle bổ sung của `RestartPersistenceIT` đã kỳ vọng một yêu cầu reconcile Accounting thủ công cho task `SUCCESS` tiếp tục lặp sau lần đọc không thành công khi simulator dừng. SDD §24.9 quy định kiểm tra định kỳ cho Moodle, còn §24.10 quy định read-back Accounting và xử lý `FAILED`. Đã chuyển oracle của reconciliation định kỳ sau restart sang Moodle và giữ oracle retry Accounting, ledger, Billing `PAID`, mapping và restart độc lập. Runtime worker và acceptance threshold giữ nguyên. [XML](../../logs/s3-batch-6/targeted-final.summary.xml)
- Gate Compose cuối `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=ComposeSmokeIT#s3ProfileStartsPrivateIntegrationAndAccounting,RestartPersistenceIT#s3RestartsDurableWorkAndLedgerWhileCoreRuns' test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 0, **2/2 PASS**, 0 failure/error/skip. `config --quiet` exit 0. Periodic Moodle read-back tiếp tục sau ESB restart. Full restart giữ mapping, inbox event/task identity, desired version, audit/outbox history và cùng Accounting ledger reference. Retry tiếp tục từ số attempt đã lưu. Vòng stop/start chỉ Accounting giữ nguyên instance Billing và ESB. Oracle log xác nhận không chứa JWT hay các giá trị secret đã tiêm. Tổng **20 ca targeted đạt** từ các XML liên quan, dùng kết quả cuối cho hai ca Compose. Snapshot cuối ghi ESB 331,6 MiB / 896 MiB và simulator 199,3 MiB / 640 MiB. Actuator và PostgreSQL xác nhận pool Accounting 4. [Log Compose](../../logs/s3-batch-6/targeted-compose-gate.log) · [XML](../../logs/s3-batch-6/targeted-compose-gate.summary.xml) · [Volumes Moodle](../../logs/s3-batch-6/moodle-volumes.log)
- Lượt root trên working tree lúc 14:44 UTC+07:00 exit 1 và dừng sau ba lỗi startup trong `AccountingAdapterIT`. `target/classes` có đủ đầu ra, nhưng `jar.original` và executable JAR của ESB thiếu 14 entry. Lượt chạy lại dùng bản sao nguồn và giữ Moodle chạy. [Log lượt lỗi](../../logs/s3-batch-6/in-place/root-verify.log) · [XML một phần](../../logs/s3-batch-6/in-place/root-verify.summary.xml)
- Root `./mvnw.cmd -B -ntp clean verify` từ 14:55:02 đến 16:34:34 UTC+07:00 exit 0, **384/384 PASS** gồm 56 Surefire và 328 Failsafe, reactor **10/10 SUCCESS**, 0 failure/error/skip. S0/S1/S2 gates và `require-smoke-test-results` đạt. `ComposeSmokeIT` 3/3 và `RestartPersistenceIT` 2/2. Tổng hợp targeted **20/20 PASS** dùng các kết quả đạt theo từng oracle. [Root log](../../logs/s3-batch-6/root-verify.log) · [Root XML](../../logs/s3-batch-6/root-verify.summary.xml) · [Targeted XML](../../logs/s3-batch-6/targeted-summary.xml)
- Trước khi chốt evidence, đối chiếu 418 file giữa working tree, bản sao và manifest SHA-256. Kiểm lại SHA-256 của cả executable JAR và từng class/resource trong JAR với `target/classes`. ESB khớp 108 entry và simulator khớp 23 entry. Moodle dùng bind mount chỉ đọc tới fixture hiện hữu. Sau root, Moodle web đang chạy, PostgreSQL healthy và hai volume `sdu-s3-moodle_data` / `sdu-s3-moodle_db` giữ nguyên. [Manifest](../../logs/s3-batch-6/root-source-equivalence.txt) · [Kiểm tra toàn vẹn](../../logs/s3-batch-6/final-evidence-integrity.log) · [Trạng thái runtime](../../logs/s3-batch-6/root-environment.log)
- AT-61–65/76/148–149/156 dùng `IntegrationOutboxIT`, `IntegrationMessagingRecoveryIT`, `RabbitTopologyIT` và `CoreRecoveryIT` để xác nhận thiếu binding, confirm/return, khôi phục claim, giữ event ID/body và replay có một hiệu ứng. AT-26/85–87/89–90 dùng `IntegrationWorkerIT`, `IntegrationReconciliationIT`, ca drift với Moodle thật và Compose S3 để xác nhận lease, debit, breaker, read-back và recovery. AT-12/109–110/157 dùng `CoreRecoveryIT`, `ComposeSmokeIT` và `RestartPersistenceIT` để xác nhận core còn phục vụ, log redaction và persistence qua restart. [Root XML](../../logs/s3-batch-6/root-verify.summary.xml) · [Targeted XML](../../logs/s3-batch-6/targeted-summary.xml)
- `CoreAcceptanceIT` 2/2 khi Moodle đang chạy. Healthy 50 có 50 HTTP 201, p95 **1.716,70 ms** so với ngưỡng 2.000 ms. Last-seat 100 có đúng 1 HTTP 201 và 99 `SECTION_FULL`. Cả hai có 0 lỗi ngoài dự kiến và 0 lỗi cấp kết nối PostgreSQL. Full-system concurrent performance giữ checkpoint S5. AT-113 giữ checkpoint T-074. T-073 hoàn tất và dừng tại Batch 6. [Báo cáo tải](../../logs/s3-batch-6/performance-summary.md) · [Container snapshots](../../logs/s3-batch-6/root-performance-containers.log)

## T-072 — S3 Batch 5B PASS · 2026-12-11

- Baseline sạch tại `1adcc1b`. Hai bản Constitution 2.3.0 có cùng SHA-256. Dùng kết quả Batch 5A root 379/379 và AT remote đã ghi bên dưới. `check-prerequisites.ps1 -Json -RequireTasks -IncludeTasks` xác định `specs/002-s3-camel-esb`.
- Docker engine ban đầu tắt. Khởi động Docker Desktop và dùng lại các container, volumes và fixture Moodle hiện có. `infra/moodle/verify.ps1` exit 0, Moodle 4.5.16 xác minh năm chức năng REST, hai course, token giới hạn và quyền read-back. Log và trạng thái containers tại `logs/s3-batch-5b/`.
- Oracle red `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=IntegrationReconciliationIT' test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` trên JAR baseline exit 1, 1 failure, 0 error/skip. Accounting đã có posting đúng nhưng local task không thoát FAILED trước deadline. Lượt tiền kiểm trước đó phát hiện thư mục fixture chưa tạo. Log `red-oracle.log` và `red.log`.
- Package ESB và simulator exit 0 sau khi đổi tên helper Camel trùng với phương thức lớp cha. Lượt `IntegrationReconciliationIT,MoodleReconciliationRuntimeAcceptance` exit 0, **4/4 PASS**, 0 failure/error/skip. Kiểm chứng PostgreSQL 16.11 và RabbitMQ 4.1.4 Testcontainers, Accounting simulator thật và Moodle 4.5.16 thật. Đang bổ sung kiểm chứng HTTP manual, rollback khi incident audit lỗi và barrier cho mutation Moodle cũ đến muộn. Log `targeted.log`.
- Targeted bổ sung exit 0, **6/6 PASS**, gồm 2 ca Accounting, 2 ca reconciliation Moodle thật và 2 ca real Moodle AT-134/135. AT-87 xác nhận ENROL cũ đang in-flight đến Moodle sau UNENROL của desired version mới, rồi corrective cycle khôi phục kết quả mới nhất. AT-136–138 xác nhận periodic drift, giới hạn exhausted, read-back với token hạn chế, recovery đúng không tiêu hao budget, và historical SUCCESS. Accounting kiểm chứng HTTP manual, lỗi audit bắt buộc rollback, thiếu dữ liệu và claim token bị thay thế. Đang xác minh thêm replay sau khi sửa nguồn read-back và trường hợp HTTP unavailable. Log `targeted-final.log`, exit và XML cùng thư mục.
- Hai ca Accounting bổ sung exit 0, **2/2 PASS**. HTTP 503 và response POSTED thiếu field giữ nguyên FAILED, counters và outbox. Lỗi read-back từ relay kiểm soát được khắc phục trong khi giữ nguyên posting thật. Replay của SYSTEM_ADMIN sau khi khắc phục trả 202, retryCycle tăng đúng một, same-key giữ response, FINANCE_ADMIN trả 403. Worker read-back xác nhận posting thật với 0 SubmitPayment qua relay. Log `targeted-accounting-replay.log` và XML cùng thư mục. Cả hai route sau đó dùng chung circuit breaker theo target để áp dụng OPEN/HALF_OPEN chung giữa mutation worker và read-only probe. Đang chạy regression trên bản dùng chung circuit.
- Gate targeted cuối gồm `./mvnw.cmd -B -ntp -pl integrations/camel-esb -am package` exit 0 và `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dtest=IntegrationRetryTest' '-Dit.test=IntegrationReconciliationIT,IntegrationWorkerIT,MoodleReconciliationRuntimeAcceptance' test failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 0, **11/11 PASS**, 0 failure/error/skip. Cộng 2 ca Moodle thật AT-134/135 đã qua với cùng adapter, tổng evidence targeted **13/13**. Route chạy với `SDU_INTEGRATION_RECONCILE_ENABLED=true`. Các probe dùng lease tài nguyên và circuit theo target, giữ TX claim/complete tách read-back, không debit. Diff runtime gồm `IntegrationReconciliationRoute`, `WorkerStore`, `IntegrationCircuits`, dispatch worker và phân biệt definitive conflict trong `AccountingSoapRoutes`. Giữ nguyên schema và contracts. [Log targeted cuối](../../logs/s3-batch-5b/targeted-shared-circuit.log)
- Lượt root `./mvnw.cmd -B -ntp clean verify` đã hoàn tất 01:28:20–03:04:02 (UTC+07:00), exit 0, reactor 10/10. **382/382 PASS** gồm 56 Surefire và 326 Failsafe, 0 failure/error/skip. Đối chiếu tổng hợp với đủ 91 XML gốc. S0/S1/S2 gates và `require-smoke-test-results` đạt. Trước khi sửa trạng thái, đối chiếu đủ 10 file thay đổi giữa working tree, bản sao nguồn và SHA-256 trong manifest. Dùng lại lượt root đã hoàn tất khi resume. [Root log](../../logs/s3-batch-5b/root-verify.log) · [Root XML](../../logs/s3-batch-5b/root-verify.summary.xml) · [Đối chiếu nguồn](../../logs/s3-batch-5b/root-source-equivalence.txt) · [Targeted XML](../../logs/s3-batch-5b/targeted-summary.xml)
- AT-87/93/134–138 có evidence reconciliation thực tế cho Moodle và Accounting. AT-21/84/88/154 được đối chiếu qua replay đã sửa precondition, idempotency, stale version và historical SUCCESS. Các assertion worker của AT-26/85–86/89–90 và SOAP của AT-91–97/151–152 dùng regression root và evidence runtime đã ghi ở các batch trước. Reconciliation giữ counters và failure history, completion/audit/outbox nguyên tử và Billing PAID được giữ trong ca conflict. [Gate targeted và AT runtime](../../logs/s3-batch-5b/targeted-final.log) · [Accounting replay](../../logs/s3-batch-5b/targeted-accounting-replay.log)
- `CoreAcceptanceIT` 2/2. Healthy 50 p95 round-trip **1.708,45 ms**, 50/50 accepted. Last-seat 100 đúng một accepted, 99 business rejections. Cả hai có 0 unexpected failures và 0 PostgreSQL connection rejections. Moodle dừng khi đo. Root runner khởi động lại hai container từ volume hiện hữu, exit 0. Khi resume, web đang chạy và PostgreSQL healthy. `infra/moodle/verify.ps1` exit 0, xác nhận Moodle 4.5.16, năm chức năng được duyệt và hai course với read-back kiểm soát quyền. Hiệu năng toàn hệ thống còn cần xác minh. [Performance](../../logs/s3-batch-5b/root-performance-summary.md) · [Container snapshots](../../logs/s3-batch-5b/root-performance-containers.log) · [Volume và container](../../logs/s3-batch-5b/resume-moodle-containers.log) · [Moodle verify](../../logs/s3-batch-5b/resume-moodle-verify.log)
- Hoàn tất T-072 sau khi đối chiếu root và runtime. Dừng ở Batch 5B.

## T-071 — Batch 5A PASS · 2026-12-07

- Project Owner duyệt cấm U+0000 ở ba lệnh ghi audit và đồng bộ điều kiện non-blank hiện hành của Mapping. Canonical OpenAPI, validation runtime và [ADR S3](../adr/sdd-v2.0-s3-camel-esb-decisions.md#t-071-audit-reason-character-validation) dùng cùng quy tắc. Replay và Reconcile tiếp tục nhận chuỗi whitespace không rỗng. Giữ nguyên giá trị audit khi hợp lệ.
- Red contract và Mapping runtime đều exit 1. Contract cũ nhận U+0000. Mapping runtime cũ không trả lỗi validation tại fixture vì giá trị tới PostgreSQL. [Log red](../../logs/s3-batch-5a/reason-validation-red.log). Build `./mvnw.cmd -B -ntp -pl apps/gateway,integrations/camel-esb -am clean package` exit 0. Bằng chứng targeted và root ghi tiếp theo checkpoint.
- Targeted lượt đầu exit 1. `OpenApiContractTest` 15/15, `KeycloakIT` 1/1 và `MoodleMappingIT` 3/3 PASS. Hai lỗi HTTP 500 được xử lý bằng cách khai báo tường minh tên path variable. Lỗi fixture đọc timestamp được sửa để dùng kiểu JDBC thật `java.sql.Timestamp`. Các assertion giữ nguyên. Đã lưu XML của OpenAPI và Keycloak để tái sử dụng bước xác minh không đổi. Log `t071-targeted.log`.
- Diff runtime gồm chín operation canonical qua Gateway và ESB, JWT và scoped authority clients, các view ownership/status/management, Mapping ETag, replay claim/audit/outbox/response và reconcile scheduling có audit. ESB kiểm tra Unicode và body trước remote hoặc mutation. Mode S1 cũ chạy khi Gateway chưa cấu hình Integration origin. Applied migrations, Constitution, Enrollment và Billing production code giữ nguyên.
- Lượt lặp `./mvnw.cmd -B -ntp -pl apps/gateway,integrations/camel-esb -am package` exit 0, Gateway module 1/1. `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=IntegrationApiIT,IntegrationGatewayIT,MoodleMappingIT' test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` có Registration lifecycle 1/1, Gateway 1/1 và Mapping 3/3 PASS. Ca Invoice tới Accounting replay dừng do JAR cục bộ thiếu `AccountingLedger$Conflict`. Package simulator từ bản sao cô lập bằng `./mvnw.cmd -B -ntp -pl external/legacy-accounting-soap -am clean package` exit 0. Kiểm tra class và migration bên trong JAR. SHA-256 `7BEBEA1E4FBD46804E8F0B336F05ACA3AA12120272BE1738AE80AD568B8F008C`.
- Chạy lại riêng ca Invoice/Accounting bằng `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=IntegrationApiIT#validatesCommandsBeforeEffectsAndSecuresStatusAndManagement' initialize failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 0, 1/1 PASS. Tổng targeted qua các report phù hợp **22/22 PASS**, 0 failure/error/skip. Java 21, PostgreSQL 16.11 và RabbitMQ 4.1.4 Testcontainers, Keycloak 26.7.0, Accounting simulator độc lập thật. Ca Mapping/Moodle dùng HTTP fixture với thời điểm kiểm soát. [Log và XML](../../logs/s3-batch-5a/).
- Bằng chứng AT phần T-071 gồm AT-21/84/88/154 với corrected replay, stale 409 cho failed/historical SUCCESS, rollback audit, same-key response sau thay đổi state và một ledger posting Accounting. AT-22/23/98–99/101 qua ownership, role, audience, internal scope và D02 trước ingestion. AT-108/145–147 qua schema đóng, giới hạn body, ETag thiếu và sai version. Mapping IT giữ oracle uniqueness, precondition và freeze. Phần drift và recovery của T-072 nằm ngoài checkpoint này.
- Root `./mvnw.cmd -B -ntp clean verify` chạy 18:47:12–20:17:15 (UTC+07:00), exit 0, reactor 10/10. **379/379 PASS** từ 90 XML, gồm 56 Surefire và 323 Failsafe, 0 failure/error/skip. S0GateTest, S1GateTest, S2GateTest và `require-smoke-test-results` đều đạt. Sau root, đối chiếu 29 file thay đổi hoặc tạo mới trùng byte với bản sao chạy gate trước khi cập nhật trạng thái. [Log root](../../logs/s3-batch-5a/root-verify.log) · [Tổng hợp XML](../../logs/s3-batch-5a/root-verify.summary.xml) · [Manifest](../../logs/s3-batch-5a/verification-source.txt)
- `CoreAcceptanceIT` 2/2 PASS. Healthy 50 có p95 round-trip **1.878,8 ms**, 50/50 accepted. Last-seat 100 có đúng 1 accepted, 99 business rejections. Cả hai có 0 lỗi ngoài dự kiến và 0 PostgreSQL connection rejections. Hai container Moodle đã dừng trong phép đo và khởi động lại sau root. Xác nhận Moodle web đang chạy và PostgreSQL healthy. Giữ hiệu năng toàn hệ thống trong danh sách cần xác minh. [Kết quả đo](../../logs/s3-batch-5a/root-performance-summary.md) · [Container snapshots](../../logs/s3-batch-5a/root-performance-containers.log) · [Trạng thái sau khôi phục](../../logs/s3-batch-5a/root-moodle-restored.log)
- Đánh dấu T-071 hoàn tất sau root gate. Dừng tại Batch 5A.

## T-071 — Reason length correction verified, Batch 5A BLOCKED · 2026-12-07

- Project Owner duyệt `maxLength: 1000` cho `reason` ở Mapping PUT và Reconcile POST. Đã cập nhật Integration OpenAPI và [ADR S3](../adr/sdd-v2.0-s3-camel-esb-decisions.md#t-071-mapping-and-reconcile-reason-length). `MoodleMappingService` kiểm tra số Unicode code point trước khi gọi Moodle hoặc ghi DB. `MoodleMappingStore` chuyển nguyên giá trị vào audit trong cùng transaction. Oracle Mapping dùng PostgreSQL thật để đối chiếu giá trị audit và kiểm tra request quá dài không gọi Moodle, tăng version hay ghi audit thành công.
- Red contract `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dtest=OpenApiContractTest#mappingAndReconcileReasonsUseUnicodeCharacterBoundaries' test` exit 1 vì schema cũ chấp nhận 1.001 ký tự. Red Mapping `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=MoodleMappingIT#validatesUnicodeReasonBeforeRemoteOrMutationAndAuditsTheFullValue' initialize failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 1 vì cách đếm UTF-16 cũ từ chối lý do hợp lệ dài 999 code point. Lượt gọi Failsafe trực tiếp trước đó thiếu `initialize` nên dừng khi Testcontainers chưa nhận image pin. Log trong `logs/s3-batch-5a/`.
- Green package `./mvnw.cmd -B -ntp -pl integrations/camel-esb -am clean package` exit 0. Green `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dtest=OpenApiContractTest' '-Dit.test=MoodleMappingIT' test failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 0. `OpenApiContractTest` 14/14, `MoodleMappingIT` 3/3, 0 failure/error/skip. Java 21, PostgreSQL 16.11/RabbitMQ 4.1.4 Testcontainers theo image pin, Moodle HTTP fixture cho điều kiện test xác định. Oracle contract thử 999/1.000/1.001 ký tự ASCII, tiếng Việt và emoji ở cả hai schema. Oracle Mapping so giá trị audit nguyên vẹn kể cả khoảng trắng ở hai đầu, từ chối 1.001 code point kể cả khoảng trắng cuối và xác nhận số lần gọi remote cùng dữ liệu lưu. `git diff --check` exit 0.
- Rà soát request constraints của cả chín operation ghi tại `logs/s3-batch-5a/t071-request-constraints-review.md`. Hai điểm cần quyết định cùng lượt gồm U+0000 trong `reason` của Replay, Mapping và Reconcile, cùng chuỗi trắng ở Mapping. PostgreSQL từ chối lưu U+0000, còn schema hiện cho phép. Mapping runtime từ chối chuỗi trắng, còn schema và PostgreSQL chấp nhận. Cần duyệt quy tắc Unicode có thể lưu nguyên vẹn và cách thống nhất semantics non-blank của Mapping trước khi tiếp tục T-071.
- Reconcile HTTP runtime, các targeted gate còn lại của T-071, Keycloak và root Batch 5A chưa chạy. Kiểm thử Mapping hiện có chạy lại thành công, gồm kiểm tra version, uniqueness và freeze ở tầng service. Chưa có AT PASS mới của T-071 hoặc kết quả performance. Hiệu năng toàn hệ thống vẫn cần xác minh. T-071 còn mở, T-072 chưa bắt đầu.

## T-071 — Replay header correction PASS, Batch 5A BLOCKED · 2026-12-07

- Project Owner duyệt đồng bộ `Idempotency-Key` cho Integration replay với SDD §14.1. Diff gồm canonical `contracts/openapi/integration-v1.yaml`, `OpenApiContractTest` và [ADR S3](../adr/sdd-v2.0-s3-camel-esb-decisions.md#t-071-replay-header-contract-correction). Header bắt buộc, phân biệt hoa thường, giới hạn 1–128 ký tự và dùng đúng pattern đã duyệt. Constraint PostgreSQL hiện hành tương đương.
- Red `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dtest=OpenApiContractTest#integrationReplayRequiresACaseSensitiveBoundedKey' test` exit 1, 1 test fail đúng oracle vì API schema cũ chấp nhận khoảng trắng. Green `./mvnw.cmd -B -ntp -pl tests/infrastructure '-Dtest=OpenApiContractTest' test` exit 0, 13/13 PASS, 0 failure/error/skip. Oracle bao phủ hoa/thường, tập ký tự hợp lệ, ký tự cấm, chuỗi rỗng, 128 và 129 ký tự.
- Blocker tiếp theo thuộc `PUT /api/v1/integrations/mappings/{entityType}/{internalId}` và `POST /api/v1/integrations/reconcile`. Canonical OpenAPI chỉ có `minLength: 1` cho hai trường `reason`, cho phép giá trị 1.001 ký tự. SDD §10.9 và migration đã applied định nghĩa `integration_audit.reason` là `VARCHAR(1000)`. SDD §27.9 yêu cầu lưu lý do và commit audit cùng mutation. `MoodleMappingService` hiện từ chối lý do vượt 1.000. Cần Project Owner duyệt đồng bộ cả hai schema request với giới hạn audit hoặc quyết định cách lưu đầy đủ lý do dài hơn.
- Dừng trước implementation của T-071. Chưa có kiểm chứng validation runtime, `IntegrationApiIT`, `IntegrationGatewayIT`, `KeycloakIT`, PostgreSQL/RabbitMQ Testcontainers hoặc root Batch 5A. Không ghi thêm AT PASS. Chưa đo performance trong lượt này. Giữ hiệu năng toàn hệ thống trong danh sách cần xác minh. Log tại `logs/s3-batch-5a/`.

## T-071 — BLOCKED · S3 Batch 5A · 2026-12-07

- HEAD `50aa85f`, working tree sạch khi bắt đầu. Hai bản Constitution 2.3.0 có cùng SHA-256. Baseline root 372/372 PASS dùng evidence Batch 4 bên dưới.
- Diff governance gồm `specs/002-s3-camel-esb/plan.md` và `tasks.md`. Batch 5A kết thúc bằng root gate của T-071. Batch 5B cần Batch 5A PASS, chỉ thị thực thi riêng và root gate của T-072. `git diff --check` exit 0.
- Blocker ở replay `POST /api/v1/integrations/tasks/{id}/replay`. [SDD §14.1](../sdd/SDD-v2.0.md#141-required-header) quy định `Idempotency-Key` gồm 1–128 ký tự ASCII thuộc tập cho phép. [Integration OpenAPI](../../contracts/openapi/integration-v1.yaml#L454) chỉ ràng buộc chuỗi có `minLength: 1`. Đối chiếu bằng PowerShell cho thấy `abc/def` và chuỗi 129 chữ `a` đều hợp lệ theo schema header nhưng vi phạm SDD. [Schema PostgreSQL hiện hành](../../integrations/camel-esb/src/main/resources/db/migration/V1__integration_schema.sql#L193) áp dụng giới hạn của SDD. Cần Project Owner duyệt đồng bộ schema header OpenAPI với SDD §14.1 trước khi viết oracle.
- Dừng trước test-first do xung đột quy phạm. Targeted, PostgreSQL/RabbitMQ Testcontainers, Keycloak và root Batch 5A chưa chạy. T-071 vẫn mở. AT của T-071 chưa có kết quả mới. Chi tiết tại `logs/s3-batch-5a/t071-blocked.md`.
- Tiền kiểm `docker ps` xác nhận Moodle web đang chạy, Moodle PostgreSQL đang chạy và healthy. Chưa đo performance trong Batch 5A. Giữ vấn đề hiệu năng toàn hệ thống trong danh sách cần xác minh.

## S3 Batch 4 — PASS · 2026-12-07

- Lượt root cuối `.\mvnw.cmd -B -ntp clean verify` từ bản sao nguồn cô lập, 11:59:57–13:24:07 (UTC+07:00), exit 0, reactor **10/10**. **372/372 PASS** từ 88 XML, gồm 53 unit và 319 IT, 0 failure/error/skip. S0GateTest, S1GateTest, S2GateTest và `require-smoke-test-results` đều đạt. Cả 15 file code/config thay đổi hoặc tạo mới trùng byte với bản đã chạy. Bằng chứng `logs/s3-batch-4/root-verify.*`.
- Sau root, hai container Moodle khởi động lại từ volumes hiện hữu, PostgreSQL healthy. `infra/moodle/verify.ps1` exit 0 trên Moodle 4.5.16, đủ năm REST functions, hai course, role fixture, cả ca hạn chế quyền và read-back. Bằng chứng `moodle-restored-runtime.*` và `moodle-restored-containers.log`.

- Lượt root đầu bị dừng sau bốn lỗi khởi động simulator. Maven tạo `AccountingLedger` và tài nguyên trong `target/classes`, nhưng JAR thiếu một số mục, gồm các lớp ledger, migration và WSDL/XSD. XML ghi 178 ca đã có report, 4 failure, 0 error/skip. Wrapper trả 0 khi tiến trình bị dừng, vì vậy đây là **FAIL, dừng sớm**. Bằng chứng `logs/s3-batch-4/root-first.*` cùng danh sách nội dung JAR và target.
- IDE Java language server đang chạy trong workspace. Dùng bản sao nguồn cô lập từ `f865b9e` cộng diff hiện hành để tránh ghi đồng thời vào target, giữ nguyên lệnh root và oracle. Lượt `t069-isolated-package` exit 0 và đối chiếu đủ 22 class/resources của simulator với nội dung JAR. Bản sao và hash thay đổi tại `logs/s3-batch-4/verify-src/` và `logs/s3-batch-4/verification-source.txt`.
- Root trên bản sao cô lập đã qua cả 3 `AccountingAdapterIT` và 2 `AccountingSimulatorIT`. K6 healthy 50 ghi round-trip p95 **3271 ms**, vượt ngưỡng **<2000 ms**, đủ 50 accepted, 0 lỗi ngoài dự kiến và 0 lỗi kết nối PostgreSQL. K6 exit 99. Ca 100 last-seat chấp nhận đúng một. Hai container Moodle đã dừng khi đo. Snapshot Moodle và các fixture PostgreSQL, RabbitMQ, Keycloak, Gateway, k6 nằm trong `root-perf-failed-containers.log`. Core runtime, workload và oracle trùng baseline.
- Dừng lượt root sau lỗi hiệu năng. XML của các suite đã ghi **262 ca, 1 failure, 0 error/skip**. Wrapper trả 0 do tiến trình bị dừng, vì vậy lượt này là **FAIL, dừng sớm**. `root-perf-failed.*` lưu log, exit code và XML, `root-environment.log` lưu trạng thái Moodle trước, trong và sau checkpoint.
- Lượt chẩn đoán `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=CoreAcceptanceIT#healthy50ConcurrentRegistrations clean integration-test failsafe:verify` exit 0, **31/31 PASS**. P95 **1780,9 ms**, đủ 50 accepted và 0 lỗi ngoài dự kiến. Hai container Moodle dừng khi đo và khởi động lại sau đó. Giữ nguyên mã nguồn core, fixture, workload và ngưỡng. Bằng chứng `root-perf-diagnostic.*`, `probe-environment.log` và `probe-performance-containers.log`. Chạy lại root với cùng bản sao nguồn và oracle.
- Lượt chạy lại đầu tiên exit 1 trong Maven clean do tiến trình fixture Student của lượt root bị dừng còn giữ JAR. Xác nhận và dừng đúng bốn JVM fixture của lượt đó trong bản sao nguồn, rồi khởi chạy lại root. Bằng chứng `root-clean-locked.*` và `root-locked-fixtures.log`.
- `CoreAcceptanceIT` trong lượt root cuối đạt **2/2**. Healthy p95 **1732,35 ms**, 50/50 accepted và 0 lỗi ngoài dự kiến. Last-seat đúng một accepted. Moodle dừng trong phép đo, snapshot tại `root-performance-containers.log`.

## T-070 — PASS · 2026-12-07

- Đã viết oracle `AccountingAdapterIT` cho luồng Billing → RabbitMQ → worker → simulator độc lập và các phản hồi lỗi bị giới hạn. Lượt red đầu exit 1 vì thư mục tạm của fixture chưa được tạo. Đã sửa fixture và chạy lại trên JAR ESB baseline. Log, exit code và XML summary tại `logs/s3-batch-4/t070-red.*`.
- `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=AccountingAdapterIT clean integration-test failsafe:verify` trên JAR ESB baseline exit 1, 30 unit đạt và hai IT timeout chờ worker xử lý Accounting. Ca Billing đã qua assertion ghi payment và invoice PAID trước điểm timeout. Bằng chứng `t070-red-baseline.*`. `.\mvnw.cmd -B -ntp -pl integrations/camel-esb verify` đóng gói adapter exit 0, bằng chứng `t070-build.*`.
- Lượt `t070-targeted` exit 1, 46/49 ca đạt. Ba ca Accounting dừng khi khởi tạo endpoint CXF vì map properties chưa được cấp. Starter CXF cũng chọn servlet thay cho WebFlux hiện hữu. Đã cấp properties tường minh và dùng trực tiếp Camel CXF SOAP component phiên bản khóa. `t070-build-component` và `t070-esb-startup` exit 0. JAR đã khởi động WebFlux/Netty và cả hai route Accounting.
- `t070-runtime` ghi ba lỗi Accounting với task PENDING, attempts 0. Bản ghi ingestion chưa có remote key và worker chỉ xét hàng đã có key. Đã lấy paymentId làm khóa remote trong transaction claim khi SOAP được cấu hình. Dừng lượt lỗi trước các ca tiếp theo trên JAR cũ. Wrapper trả 0 khi tiến trình Maven bị dừng, nhưng XML ghi 3 lỗi và lượt này được tính là **FAIL, dừng sớm**.
- `t070-build-payment-key` exit 0. `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=AccountingAdapterIT,FoundationSmokeIT clean integration-test failsafe:verify` exit 0, **35/35 PASS** gồm 30 unit, 3 `AccountingAdapterIT` và 2 `FoundationSmokeIT`, 0 failure/error/skip. Bằng chứng `t070-accounting-gate.*`.
- Trên simulator JAR độc lập, Billing trả 201 và giữ invoice PAID, payment, audit và outbox trong lúc tiến trình SOAP đã dừng. Sau restart cùng port và DB, ESB ghi SUCCESS sau hai logical attempts, cùng paymentId/invoiceId/amount/paidAt và reference từ ledger, đúng một posting sau redelivery. Ca response loss qua relay đã ghi đúng một SubmitPayment, hai GetPaymentStatus và hai logical attempts. Oracle lỗi chứng minh thiếu trường, DTD, sai paymentId/amount/paidAt và reference bất nhất không thành SUCCESS. Fault schema HTTP 200 là nonretryable và fault tạm thời HTTP 500 là retryable. Incident sai danh tính được ghi audit. Phạm vi batch gồm AT-18/19/20/95/96/151/152/158; phần hậu exhaustion của AT-93 và tổng hợp S3 vẫn ở T-072/T-074.
- `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=IntegrationWorkerIT,MoodleRuntimeAcceptance clean integration-test failsafe:verify` exit 0, **39/39 PASS** gồm 30 unit, 5 ca worker và 4 ca Moodle 4.5.16 thật, 0 failure/error/skip. Moodle xác nhận lại AT-14/15, AT-16/83, AT-17/114, AT-26/134, AT-85 và AT-135. Bằng chứng `t070-regression.*`.
- Diff gồm `integrations/camel-esb/pom.xml`, adapter `AccountingSoap*`, `IntegrationWorkerRoute`, `WorkerStore` và `AccountingAdapterIT`. Debit và fence trước mutation là transaction riêng, network chạy ngoài transaction. Completion kiểm tra lease, claimToken và desiredVersion trước khi commit task, trạng thái, status outbox và audit.
- Theo dõi ở gate hiệu năng áp dụng. Batch 3 từng đo p95 2998,25 ms khi Moodle cùng chạy. Root Batch 3 đạt 1573,8 ms khi Moodle dừng. Khả năng chạy đồng thời toàn hệ thống vẫn cần xác minh với tài nguyên và danh sách container được ghi lại.
- Hoàn tất sau [root verification của Batch 4](#s3-batch-4--pass--2026-12-07). Dừng sau T-070.

## T-069 — PASS · 2026-12-07

- Baseline `f865b9e`, working tree sạch. Hai bản Constitution 2.3.0 trùng SHA-256. Docker Desktop chạy hai container Moodle hiện hữu tại thời điểm bắt đầu. Không đổi baseline hợp đồng.
- Oracle `AccountingSimulatorIT` chạy trước khi kích hoạt module. `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=AccountingSimulatorIT clean integration-test failsafe:verify` exit 1, 32 ca gồm 30 unit đạt và hai IT dừng vì chưa có executable simulator. PostgreSQL Testcontainers đã khởi động. Bằng chứng `logs/s3-batch-4/t069-red.*`.
- `.\mvnw.cmd -B -ntp -pl external/legacy-accounting-soap clean verify` exit 0. CXF 4.2.3 đã xác thực WSDL/XSD và tạo Java bindings trong executable JAR. Oracle của module chạy từ suite hạ tầng. Bằng chứng `logs/s3-batch-4/t069-build.*`.
- Lượt `t069-targeted` exit 1 do trùng tên bean Spring khi khởi động simulator. Đã đổi tên bean xuất bản CXF. `t069-build-retry` exit 0, chạy lại cùng oracle và gate hạ tầng.
- Lượt `t069-targeted-retry` exit 1, PostgreSQL từ chối timezone `Asia/Saigon` do JVM tiến trình con gửi lúc mở kết nối. Simulator đặt JVM mặc định UTC trước khi khởi tạo datasource. `t069-build-utc` exit 0.
- `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=AccountingSimulatorIT,DatabaseIsolationIT,FoundationSmokeIT clean integration-test failsafe:verify` exit 0, **38/38 PASS**, gồm 30 unit (3 `SoapContractTest`), 2 `AccountingSimulatorIT`, 4 `DatabaseIsolationIT`, 2 `FoundationSmokeIT`. PostgreSQL 16.11, RabbitMQ 4.1.4, Java 21.0.9. Log, exit code và XML summary tại `logs/s3-batch-4/t069-runtime.*`.
- Diff gồm module `external/legacy-accounting-soap` và oracle/fixture `AccountingSimulator*`. Simulator chạy JAR trong JVM riêng, SOAP 1.1 qua loopback, xác thực bằng credential riêng, Flyway dùng migration role, và ledger chỉ cấp SELECT/INSERT cho runtime. Oracle giữ một posting cho sáu request đồng thời, so acceptance gốc với hàng đã commit sau khi client bỏ response, rồi dừng và khởi động tiến trình trên cùng database. Kiểm chứng AT-91–92, phần simulator của AT-93, AT-94–95, chặn DTD ở runtime và external entity trong contract test (AT-97), cùng paidAt thay đổi một microsecond (AT-152). T-070 xác minh AT-18/19/158 qua Billing/ESB và T-074 tổng hợp bằng chứng S3.
- Simulator đã đạt checkpoint runtime trước T-070 và hoàn tất sau [root verification của Batch 4](#s3-batch-4--pass--2026-12-07).

## S3 Batch 3 — PASS · 2026-12-07

Root `.\mvnw.cmd -B -ntp clean verify` lượt chạy lại từ 03:29:02 tới 04:45:45 (UTC+07:00) exit 0, reactor **10/10**. **367/367 PASS** từ 86 báo cáo XML, gồm 53 unit và 314 IT. Failure, error và skip đều bằng 0. S0GateTest, S1GateTest, S2GateTest và `require-smoke-test-results` đạt. Log, exit code và XML summary tại `logs/s3-batch-3/root-verify.*`.

Lượt root đầu dừng với exit 1 sau `CoreAcceptanceIT.healthy50ConcurrentRegistrations`. Báo cáo ghi 257 ca, 1 failure và 0 error/skip. K6 ghi 50/50 accepted, 0 unexpected failures và p95 2998,25 ms, vượt ngưỡng dưới 2000 ms. Last-seat đạt đúng một accepted trên 100. Baseline Batch 2 ghi healthy p95 1734,25 ms. Hai lượt giữ cùng oracle và cấu hình test. Bằng chứng lượt lỗi tại `logs/s3-batch-3/root-first-failed.*`.

Sau khi các ca Moodle thật đã đạt, tạm dừng riêng hai container Moodle để tái lập điều kiện chạy root của baseline. Chạy lại `CoreAcceptanceIT#healthy50ConcurrentRegistrations` bằng Maven với Testcontainers thật, exit 0, **31/31 PASS**, tại `logs/s3-batch-3/root-perf-recheck.*`. K6 đo p95 1574,25 ms, đủ 50 accepted và 0 unexpected failures. Code core, cấu hình test và ngưỡng giữ nguyên. Root chạy lại với hai container Moodle tạm dừng, giữ nguyên hai volumes.

`CoreAcceptanceIT` trong lượt root chạy lại đạt 2/2 với healthy p95 1573,8 ms và kết quả last-seat đúng một accepted. Sau root, hai container Moodle khởi động lại từ volumes hiện có. `t067-runtime-restored` exit 0, xác minh đủ năm REST functions, hai course, đúng role/student fixture và kết quả thiếu quyền. Dừng sau T-068.

## T-068 — PASS · 2026-12-07

- Đã viết oracle trước adapter. Lượt `t068-red` exit 1 vì worker baseline chưa đồng bộ Moodle. Lượt `t068-esb` đóng gói module exit 0. Lượt `t068-adapter-first` exit 0, **7/7 PASS** gồm 2 Moodle contract, 2 FoundationSmokeIT và 3 MoodleAdapterIT với PostgreSQL/RabbitMQ thật. Log, exit code và XML summary tại `logs/s3-batch-3/`.
- Targeted bước đầu đã kiểm chứng freeze trước form POST, một logical attempt cho cả lượt, read-back sau mutation, lỗi mapping thiếu có thể quan sát và từ chối xác nhận vắng mặt với kết quả lọc theo quyền. Mapping race, AT qua Moodle thật và root checkpoint đang chờ.
- `t068-real-core` quan sát AT-14/15 thành công trên Moodle thật với Enrollment và RabbitMQ. Lượt kết thúc exit 1 trong ca outage vì harness đọc sai endpoint Enrollment và client kiểm tra giữ kết nối từ trước restart. Đã chuyển assertion sang danh sách đăng ký của chủ sở hữu và xác minh Moodle sẵn sàng bằng read-back sau restart. Các lượt targeted bên dưới đã kiểm chứng lại cả hai luồng.
- `t068-targeted` exit 0, **50/50 PASS**, gồm 30 unit, 2 FoundationSmokeIT, 5 IntegrationWorkerIT, 7 MoodleAdapterIT, 2 MoodleMappingIT và 4 MoodleRuntimeAcceptance. Moodle thật xác nhận AT-14/15, AT-16/83, AT-17/114, AT-26/134, AT-85 và AT-135. Đã kiểm tra lỗi profile/course không tồn tại (AT-81), Retry-After (AT-80), JSON null và exception HTTP 200 (AT-77–79), uniqueness (AT-82) và race freeze (AT-153). Lượt này cũng giữ hồi quy lease, attempt budget và breaker của T-066.
- Bản ESB cuối build exit 0. `t068-targeted-final` exit 0, **17/17 PASS**, gồm 2 contract unit và 15 IT, 0 failure/error/skip. Chạy lại đủ bốn ca Moodle thật với adapter đòi hỏi `confirmed` và `suspended`. Remote mutation giữ lease/token/version đúng, mapping freeze commit trước request và tránh mutation lặp sau timeout/crash. AT-87 phần reconciliation/drift thuộc T-072. Bằng chứng tại `logs/s3-batch-3/t068-targeted-final.*`.
- Diff gồm `MoodleClient`, ba Camel routes Moodle, `MoodleMappingStore`, `MoodleMappingService`, tích hợp với `WorkerStore` và worker route hiện hữu, cùng các oracle trong `tests/infrastructure`. Cùng transaction chứa fence và freeze, network ở ngoài transaction. Hoàn tất sau [root verification của Batch 3](#s3-batch-3--pass--2026-12-07).

## T-067 — PASS · 2026-12-07

- HEAD `f7aaa43`, working tree sạch trước triển khai. Hai bản Constitution 2.3.0 có cùng SHA-256 `c679cb799b7d53171a6f7992d70286b53f5d318749cfa9e89b2e2d719c922572`. Batch 2 đã root-verified 358/358.
- Docker Desktop 4.100.1, Linux Engine 29.9.3, 16 CPU và 15,53 GiB RAM. Trước khi khởi tạo, ổ C còn 19,48 GB, ổ D còn 93,69 GB và không có container hiện hữu. Compose Moodle dùng project, network, database và volume riêng. Giữ nguyên các volumes hiện hữu.
- Oracle REST chạy trước bootstrap, exit 1 do chưa có fixture manifest. Maven `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=FoundationSmokeIT clean integration-test failsafe:verify` exit 0. **32/32 PASS** gồm 30 unit (2 Moodle contract) và 2 smoke IT trên PostgreSQL 16.11/RabbitMQ 4.1.4 thật. Failure/error/skip đều bằng 0. Log và XML tại `logs/s3-batch-3/t067-targeted.*`.
- Diff trong `infra/moodle/` cho Compose, nguồn pin, bootstrap quyền và fixture, oracle REST. PHP 8.3.37 có pgsql, intl, mbstring, curl, zip, sodium, gd, xml, soap cùng `max_input_vars=5000`. Compose config, kiểm tra cú pháp PHP và khởi tạo thành công. Bootstrap gặp lỗi bind-mount lồng trong thư mục read-only. Đã chuyển sang sao chép config vào checkout được bảo vệ và giữ database đã khởi tạo.
- REST lần đầu exit 1 với HTTP 200 và `accessexception` do cấu hình thời hạn membership của Moodle. Đã bỏ thời hạn ở membership dành riêng cho hai account, vẫn giữ token hết hạn sau bảy ngày. Lượt REST chạy lại exit 0. Vai trò student ID 5 đã được xác minh là assignable. Hai course ID 2/3 đều thấy user ID 5 đang enrolled và xác minh user ID 6 vắng mặt. Hai mutation cho user 6 trả JSON null, có read-back xác nhận và trả fixture về trạng thái ban đầu. Token giới hạn trả thiếu cả hai course cho user 5 đang enrolled. Hàm ngoài allowlist bị từ chối. Không có giá trị token hoặc thông tin hồ sơ trong evidence.
- Restart chỉ hai container Moodle rồi kiểm chứng lại từ `http://127.0.0.1:18880` exit 0. Moodle 4.5.16 build 20261112, hai volumes, fixture IDs và quyền được giữ nguyên. Evidence trong `logs/s3-batch-3/t067-environment.*`, `t067-runtime-retry.*` và `t067-persistence.*`. Lượt này đáp ứng điều kiện runtime trước khi bắt đầu T-068.
- Khi đối chiếu active account cho T-068, đã cấp quyền đọc trường `confirmed` ở hai user context fixture. Oracle runtime yêu cầu `confirmed=1` và `suspended=false`; lượt `t067-confirmed-profile` exit 0 với đủ năm REST functions, cả hai course và ca thiếu quyền.
- Hoàn tất sau [root verification của Batch 3](#s3-batch-3--pass--2026-12-07) và lượt REST sau khi khởi động lại Moodle, `t067-runtime-restored` exit 0.

## S3 Batch 2 — PASS · 2026-12-07

T-065 và T-066 đạt toàn bộ gate áp dụng. Lượt root `.mvnw.cmd -B -ntp clean verify` chạy từ 00:14:09 tới 01:26:28 (UTC+07:00), exit 0, reactor 10/10. **358/358 PASS** từ 84 báo cáo XML, gồm 53 unit và 305 IT. Failure/error/skip đều bằng 0. S0GateTest, S1GateTest, S2GateTest và `require-smoke-test-results` đều đạt. Báo cáo gốc nằm tại `logs/s3-batch-2/root-verify.*`.

Lượt root chạy lại xác nhận cả hai suite publisher, 5 ca worker, DatabaseIsolationIT, IntegrationInboxIT, IntegrationDlqIT và Compose smoke hồi quy. Hai bản Constitution 2.3.0 trùng từng byte. Không còn blocker trong phạm vi batch. Dừng sau T-066.

## T-066 — PASS · 2026-12-07

- Red `.mvnw.cmd -B -ntp -pl tests/infrastructure clean "-Dtest=IntegrationRetryTest" test` exit 1 vì chưa có `IntegrationRetry`. Red worker dùng `-Dit.test=IntegrationWorkerIT#rollsBackFailedAuditAndRecoversWithReadBackBeforeAnotherMutation -Dtest=EventContractTest integration-test failsafe:verify`, exit 1 vì bản ESB tại T-065 chưa dispatch. PostgreSQL và RabbitMQ thật đã chạy.
- `.mvnw.cmd -B -ntp -pl integrations/camel-esb clean verify` exit 0. Diff bổ sung route, kho lease và attempt, retry/circuit, tái sử dụng phần dựng status event và thêm kiểm thử với worker từ JAR. Không thay đổi Flyway hoặc binding.
- Lượt targeted đầu exit 1, 30 unit và 4 IT hồi quy/smoke PASS, 3 ca worker fail. Ca chẩn đoán tái hiện SQLSTATE 22023. Fixture dùng PropertiesLauncher gọi thẳng lớp cấu hình Spring Boot, bỏ qua khởi tạo UTC của main ESB. Sau khi fixture dùng cùng UTC, `.mvnw.cmd -B -ntp -pl tests/infrastructure clean "-Dtest=IntegrationRetryTest" "-Dit.test=IntegrationWorkerIT" integration-test failsafe:verify` exit 0, 1 unit và 5 IT PASS, 0 failure/error/skip.
- AT-26/85–86/89–90 trong phạm vi worker và fault fixture. Kiểm chứng hai logical key cùng remote key giữ một lease hợp lệ, tài nguyên độc lập tiếp tục, claim hết hạn được lấy lại, claim cũ bị chặn và desiredVersion được đọc lại trước mutation/completion. Audit lỗi rollback status và outbox. Crash trước debit không tiêu hao attempt, crash sau debit giữ nguyên attempt, và crash ở debit thứ sáu không sinh lượt thứ bảy. Retry giữ schedule khi restart, áp jitter và Retry-After floor, OPEN tiêu hao 0, HALF_OPEN chỉ cho một probe. AT-87 drift và acceptance adapter thật còn ở batch tương ứng.
- Windows, Java 21.0.9, Docker Engine 29.9.3, PostgreSQL 16.11 và RabbitMQ 4.1.4. Log, exit code và XML summary tại `logs/s3-batch-2/`.
- Root checkpoint dùng `.mvnw.cmd -B -ntp clean verify`, bắt đầu lúc 23:13:11 (UTC+07:00) ngày 2026-12-06. Lượt đầu ghi nhận `BeanDefinitionOverrideException` khi bật publisher. Bean repository và bean route cùng tên `integrationStatusOutbox`. Dừng lượt root sau lỗi, exit 1, XML đã ghi 302 test với 1 failure. Đổi tên bean route và chạy lại targeted publisher trước root. Bằng chứng lượt lỗi dùng tiền tố `root-first-failed`.
- Hoàn tất sau [root verification của Batch 2](#s3-batch-2--pass--2026-12-07).

## T-065 — PASS · 2026-12-07

Baseline `3d58ce1` sạch, T-062–T-064 PASS, hai bản Constitution 2.3.0 có cùng SHA-256. Phạm vi diff gồm route, publisher, kho outbox và cấu hình Rabbit observer của ESB, cùng các fixture và kiểm thử recovery RabbitMQ/PostgreSQL.

- Red `.mvnw.cmd -B -ntp -pl tests/infrastructure "-Dit.test=IntegrationOutboxIT#publishesLatestStatusWithCanonicalIdentityAndPersistentBody" clean integration-test failsafe:verify` exit 1. Nhà xuất bản chưa có trên baseline nên broker không nhận status event. 29 unit đạt, 1 IT fail đúng oracle, 0 error/skip. Lượt trước đó lấy nhầm event nguồn trên queue Analytics dùng chung. Oracle đã chọn đúng routing key trước khi chạy lại.
- `.mvnw.cmd -B -ntp -pl integrations/camel-esb clean verify` exit 0, đóng gói ESB thành công. Module chưa có suite riêng, các IT chạy từ `tests/infrastructure`. Lượt khởi chạy toàn reactor ngoài dự kiến đã được dừng tại Enrollment, không dùng làm bằng chứng gate.
- `.mvnw.cmd -B -ntp -pl tests/infrastructure clean "-Dit.test=IntegrationOutboxIT,IntegrationMessagingRecoveryIT,IntegrationInboxIT,IntegrationDlqIT,IntegrationSchemaIT,RabbitTopologyIT,FoundationSmokeIT,CoreRecoveryIT#expiredOutboxAfterRestart+repairsIntegrationBindingAndReplaysTheOriginalEnrollmentArchive" integration-test failsafe:verify` exit 0. 29 unit và 16 IT PASS, 0 failure/error/skip.
- Sau khi sửa tên bean route, module ESB build lại exit 0. `.mvnw.cmd -B -ntp -pl tests/infrastructure clean "-Dtest=EventContractTest" "-Dit.test=IntegrationMessagingRecoveryIT,IntegrationOutboxIT" integration-test failsafe:verify` exit 0, 4 unit và 3 IT PASS, 0 failure/error/skip. Giữ nguyên cấu hình Spring cấm ghi đè bean. Hoàn tất sau [root verification của Batch 2](#s3-batch-2--pass--2026-12-07).
- AT-13 Camel, AT-61–63/65/76/148–149/156 trong phạm vi publisher và consumer đã thực thi. Event status có causation và phiên bản đúng, state/outbox rollback cùng nhau và confirm có mandatory return giữ PENDING. Process bị dừng sau confirm, broker restart vẫn giữ bản gốc và claim hết hạn phát lại cùng event ID/bytes. Hai ca producer Enrollment xác nhận đúng một hiệu ứng Camel sau duplicate và sau sửa binding/replay. Ca confirm timeout AT-64 và các kiểm chứng Compose còn ở checkpoint triển khai sau.
- Môi trường Windows, Java 21.0.9, Docker Engine 29.9.3, PostgreSQL 16.11 và RabbitMQ 4.1.4. Log, exit code và XML summary dưới `logs/s3-batch-2/`.

## S3 Batch 1 — PASS · 2026-12-06

T-062–T-064 đạt toàn bộ gate áp dụng. Root `.\mvnw.cmd -B -ntp clean verify` exit 0, reactor 10/10, **348/348 PASS** từ 80 báo cáo XML, gồm 52 unit và 296 IT. Failure/error/skip đều bằng 0. S0GateTest, S1GateTest, S2GateTest và `require-smoke-test-results` đều đạt. Lượt root kết thúc 21:32:52 (UTC+07:00). Log, exit code và thống kê XML tại `logs/s3-batch-1/root-verify.*`.

JDK 21.0.9, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Maven đã chạy lại IntegrationSchemaIT 1/1, IntegrationInboxIT 2/2, IntegrationDlqIT 1/1 và Enrollment provider regression. Hai bản Constitution 2.3.0 trùng từng byte. Không có blocker mở trong batch. Dừng sau T-064.

## T-064 — PASS · 2026-12-06

Diff gồm hai Camel route, validation/canonical SHA-256, Inbox/desired-state/status outbox repository và integration tests. Rabbit bootstrap cấp read cho riêng Integration ingress và DLQ. Transaction local gồm inbox, khóa version, target state, task và status outbox. DLQ ghi metadata rồi ACK. Khóa PostgreSQL và tài khoản runtime đều thuộc Integration. Không thay đổi Enrollment/Billing write path, canonical contract hay migration đã áp dụng.

- `mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=IntegrationInboxIT#storesOnlyCurrentPairAndImmutablePaymentAndQuarantinesConflicts' clean test-compile failsafe:integration-test failsafe:verify` exit 1, 1 failure đúng vì ESB chưa ingest Cancel, 0 error/skip.
- `mvnw.cmd -B -ntp -pl integrations/camel-esb verify` exit 0. `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=IntegrationInboxIT,IntegrationDlqIT,IntegrationSchemaIT,RabbitTopologyIT,FoundationSmokeIT clean integration-test failsafe:verify` exit 0, 29 unit và 12 IT qua, 0 failure/error/skip.
- `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=IntegrationInboxIT clean test-compile failsafe:integration-test failsafe:verify` exit 0, 2/2 qua. Oracle bổ sung chứng minh PostgreSQL từ chối kết nối runtime thì delivery vẫn unacknowledged, và lỗi insert outbox rollback inbox/target/task. Sau phục hồi, commit mới cho phép ACK.
- AT-16 và AT-83 phần desired state, AT-68/70–74 với DB/RabbitMQ thật. Hồi quy topology, tombstone, duplicate/equal, stale known-version conflict, schema/version invalid và Accounting paymentId. Bằng chứng này không bao gồm publisher crash/confirm của T-065 hay acceptance Moodle/SOAP. Log, exit code và XML summary tại `logs/s3-batch-1/`.

## T-063 — PASS · 2026-12-06

Diff gồm `EnrollmentReadRepository` và `StudentApiIT`. Provider lấy updatedAt theo trạng thái từ registered_at/cancelled_at đã commit, giữ nguyên scope nội bộ và contract lịch sử. Ca đỏ `mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=StudentApiIT$RegistrationEndpointIT' clean test-compile failsafe:integration-test failsafe:verify` exit 1, 1 error đúng vì thiếu updatedAt. Lượt incremental trước đó gặp class test cũ và đã chạy lại từ clean.

- `mvnw.cmd -B -ntp -pl services/enrollment verify` exit 0, 102/102 qua, 0 failure/error/skip.
- `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=StudentApiIT,FoundationSmokeIT clean integration-test failsafe:verify` exit 0, 29 unit và 15 IT qua, 0 failure/error/skip. OpenAPI 12/12. PostgreSQL, RabbitMQ, Keycloak thật. Provider hồi quy hai timestamp UTC, pair version, 401 thiếu token, 403 sai scope/loại token và 404 khi không tồn tại. Đây là bằng chứng S3-D02 phần provider, với hồi quy access liên quan AT-23/99. Sync-status và AT-101 vẫn thuộc T-071. Log, exit code và XML dưới tiền tố `logs/s3-batch-1/t063-*`.

## T-062 — PASS · 2026-12-06

Baseline `8c3063a`, Constitution 2.3.0. Diff gồm POM, runtime Camel và migration mới trong `integrations/camel-esb/`, cùng `IntegrationSchemaIT`. Không đổi migration đã áp dụng. Kiểm chứng ADR-03/04, schema §10.9, quyền database độc lập, mapping bất biến và giữ nguyên topology RabbitMQ.

- `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=IntegrationSchemaIT test-compile failsafe:integration-test failsafe:verify` exit 1. Ca đỏ chạy trên PostgreSQL 16.11 và dừng đúng vì chưa có thư mục migration.
- `mvnw.cmd -B -ntp -pl integrations/camel-esb,tests/infrastructure verify` đã build JAR ESB và chạy 29 unit qua. Dừng lượt infrastructure rộng để dùng lại targeted invocation đã nghiệm thu ở S2 và tránh lặp toàn bộ suite trước root checkpoint.
- `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=IntegrationSchemaIT,DatabaseIsolationIT,FoundationSmokeIT clean integration-test failsafe:verify` exit 0. 29 unit và 7 IT qua, 0 failure/error/skip. Camel 4.22.2 khởi động từ JAR, Flyway validate và chạy lại không áp dụng migration, PostgreSQL từ chối truy cập chéo và DDL runtime, smoke dùng PostgreSQL 16.11/RabbitMQ 4.1.4. Các AT RabbitMQ/ESB end-to-end chờ T-064 trở đi. Log, exit code và XML summary dưới `logs/s3-batch-1/`.

## T-061 — PASS · 2026-12-06

T-044–T-060 đã verified sau root pre-gate 342/342. `S2GateTest.java` đối chiếu Constitution theo byte, trạng thái và bằng chứng mới nhất của từng task, danh sách AT có báo cáo thực thi, scope bàn giao và blocker P0/P1. `tests/infrastructure/pom.xml` chạy gate ở verify và giữ `require-smoke-test-results` bắt cả báo cáo S2. `s2-acceptance.md` ghi truy vết từng AT, integrity của Billing V1–V6, contracts, security, audit, recovery và phần S3/S4. `git diff` theo `df03214` trên migrations, reference migrations, contracts và Constitution không có thay đổi.

Ca đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dtest=S2GateTest test-compile surefire:test` exit 1, 1 failure vì chưa có hồ sơ bàn giao, 0 error/skip. Targeted `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dtest=S2GateTest surefire:test@s2-acceptance-gate` exit 0, 1/1 PASS với báo cáo từ pre-gate, 0 failure/error/skip. Log, exit code và XML dưới tiền tố `logs/s2-batch-5/T-061-red` và `T-061-targeted`. Root `mvnw.cmd -B -ntp clean verify` cuối chạy lại foundation trên PostgreSQL, RabbitMQ, Keycloak và Compose thật, rồi tạo báo cáo sạch cho cả hai gate. Lưu dưới tiền tố `logs/s2-batch-5/root-final`.

Root cuối kết thúc 14:51:54 UTC+07:00, exit 0. Reactor 10/10, 343/343 PASS từ 77 XML, gồm 51 unit và 292 IT, 0 failure/error/skip. `S1GateTest` và `S2GateTest` đều 1/1. `require-smoke-test-results` đạt. Hồ sơ S2 truy vết 57 AT có assertion áp dụng và AT-158 bàn giao toàn bộ. AT-08 toàn luồng và AT-10–13 phần Billing đạt. Còn 0 blocker P0/P1. **S2 GO**. Dừng sau T-061. [Hồ sơ nghiệm thu S2](s2-acceptance.md)

## S2 Batch 5 — Recheck recovery ACK và root trước T-061 · 2026-12-06

`mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=BillingMessagingRecoveryIT#replaysEnrollmentArchiveAfterBindingGapAndRedeliversAfterBillingCommitBeforeAck -Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS clean test-compile failsafe:integration-test failsafe:verify` exit 0, 1/1 PASS, 0 fail/error/skip trên PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. ACK giữ tại barrier, depth 1 và ready 0 trước khi dừng consumer. Redelivery và replay đều cho đúng một receipt, một line và không lặp local effect. Log, exit code và XML dưới tiền tố `logs/s2-batch-5/T-060-ack-recovery-recheck`.

Root `mvnw.cmd -B -ntp clean verify` exit 0. Reactor 10/10, 342/342 PASS, 0 failure/error/skip. `BillingMessagingRecoveryIT` 2/2, `S1GateTest` 1/1 và `require-smoke-test-results` đạt. Log, exit code và XML dưới tiền tố `logs/s2-batch-5/root-pre-gate-recheck`. T-059 và T-060 đã hoàn tất và T-061 đủ điều kiện bắt đầu.

## S2 Batch 5 — Root verification lần đầu trước T-061 FAIL · 2026-12-06

T-059 và T-060 đã đạt targeted gate. Lượt `mvnw.cmd -B -ntp clean verify` tại root kết thúc exit 1, XML ghi 342 bài, 340 pass, 1 failure, 1 error và 0 skip. `S1GateTest` từ chối báo cáo do lỗi recovery bên dưới. Log, exit code và XML dưới tiền tố `logs/s2-batch-5/root-pre-gate`.

`BillingMessagingRecoveryIT.replaysEnrollmentArchiveAfterBindingGapAndRedeliversAfterBillingCommitBeforeAck` thấy receipt và local effect sau commit trong PostgreSQL khi ACK đang bị chặn, nhưng lần đọc broker depth tức thời báo 0 thay vì 1. Bản sửa tại checkpoint giữ ACK ở barrier cho đến khi broker báo depth 1 và ready 0. Các assertion redelivery và deduplication giữ nguyên. Khi tiếp tục, HEAD vẫn `df03214`, hai bản Constitution cùng SHA-256, Docker 29.9.3 sẵn sàng và không còn Maven verification cũ chạy. Lượt targeted recheck lưu dưới tiền tố `logs/s2-batch-5/T-060-ack-recovery-recheck`.

## T-060 — PASS · 2026-12-06

T-059 đã đạt targeted gate. `BillingAcceptanceIT` dùng hai sinh viên và một term thật qua Gateway, Catalog, Enrollment, Billing và RabbitMQ. Oracle đối chiếu AT-08 với counter và một Cancel, AT-10 với closure/hash/row Enrollment và snapshot Billing, AT-11 với DRAFT/VOID/PAID, đồng thời đối chiếu audit và hai Billing outbox events. Oracle pending kiểm tra gauge ứng dụng và cảnh báo sử dụng DB clock. Tái sử dụng suite fault/recovery T-045–T-058 cho AT-12/13 phần Billing và các ca thành phần. Chạy `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=BillingAcceptanceIT#pendingDraftAlertRaisesAndClearsFromLiveApplicationMetrics -Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS test-compile failsafe:integration-test failsafe:verify` cho ca đỏ. Log dưới tiền tố `logs/s2-batch-5/T-060-alert-red`.

Ca đỏ exit 1, 1 error, 0 failure/skip. Fixture đã đọc được pending count và age từ ứng dụng, rồi gặp lỗi đúng vì thiếu `billing-draft-reconciliation-age.sql`. Đã thêm query vận hành và cập nhật `core-messaging-recovery.md`. Dùng lại fixture term thực từ `BillingGatewayIT`, JMX helper của `BillingMessagingRecoveryIT` và kiểm tra SQL qua đúng database mỗi owner. `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=BillingAcceptanceIT,BillingGatewayIT,DatabaseIsolationIT,FoundationSmokeIT -Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS clean integration-test failsafe:verify` exit 0, 28 unit và 9 IT pass, 0 fail/error/skip. Log, exit code và XML dưới tiền tố `logs/s2-batch-5/T-060-targeted`.

| AT và quyết định | Bằng chứng trong phạm vi S2 |
|---|---|
| AT-08, AT-69, AT-139, AT-140 | `BillingCancellationIT`, `BillingDraftIT`, `BillingInboxIT` và `BillingAcceptanceIT` đối chiếu một lần decrement, một Cancel, DRAFT chính xác, tombstone và lifecycle đơn điệu. |
| AT-10, AT-48, AT-53, AT-129–131 | `BillingAcceptanceIT`, `BillingFinalizationRequestIT`, `BillingSnapshotIT`, `BillingInputFreezeIT` đối chiếu closure thật, snapshot count/hash/rows, sự kiện đến muộn, cursor và recovery. |
| AT-49–52, AT-56–57, AT-60, AT-127–128, AT-133, AT-144, AT-155 | `FeePolicyIT`, `BillingIssuanceIT`, `BillingFinalizationRecoveryIT`, `BillingPaymentIT` và `BillingAcceptanceIT`. AT-144 phần Billing kiểm tra VOID vẫn rỗng và không thể thanh toán sau due date. |
| AT-11, AT-54–55, AT-58–59 và S2-B02 | `BillingPaymentIT`, `OpenApiContractTest`, `BillingAcceptanceIT` đối chiếu khóa, replay, một payment/event, các lỗi trạng thái và thanh toán qua due date. |
| AT-12–13, AT-61–68, AT-70–76, AT-148–149, AT-156–157, AT-159 | `BillingMessagingRecoveryIT`, `BillingOutboxIT`, `BillingInboxIT`, `BillingDraftIT`, `BillingPaymentIT`, `RabbitTopologyIT`. Bằng chứng T-055 gồm commit khi broker dừng, JMX pending/age/expired leases, phục hồi broker, payload canonical và ACK sau commit. |
| AT-22–23, AT-98–99, AT-102, AT-109–110, AT-145 và S2-B03 | `KeycloakIT`, `GatewayIT`, `BillingGatewayIT`, `BillingReadIT`, `BillingOwnershipIT`, `DatabaseIsolationIT` và `RestartPersistenceIT` kiểm tra access, authority, DB isolation, redaction, volumes và giới hạn đầu vào. |
| S2-B01 | `BillingDraftIT` kiểm tra 24 → 30 → 24 và restart. `BillingInputFreezeIT` và `BillingIssuanceIT` kiểm tra VERIFIED supersedes pending. `BillingAcceptanceIT` kiểm tra tuổi pending, alert và clear. |

Phần Camel của AT-13 và outage Accounting thật của AT-158 thuộc S3. Phần Analytics của AT-59 và AT-144 thuộc S4.

`BillingAcceptanceIT` 2/2 PASS. Hai test xác minh live closure và snapshot Billing, một hiệu ứng hủy, VOID qua due date, payment quá hạn và replay, audit, hai event được broker xác nhận, cùng alert/clear từ pending thật. `BillingGatewayIT` 1/1, `DatabaseIsolationIT` 4/4 và `FoundationSmokeIT` 2/2. Windows, Java 21.0.9, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0. Root pre-gate chạy lại đạt 342/342.

## T-059 — PASS · 2026-12-06

Baseline `df03214`, working tree ban đầu sạch. Root Batch 4 ghi 339/339 PASS. Spec Kit nhận đúng `specs/001-s2-billing` và `tasks.md`, exit 0. Hai bản Constitution cùng SHA-256 `236105075A8E690CF3B8489EBD3B542F71B9A4DFAE62F7FAFAEFF344349ABCF0`. Windows, Java 21.0.9, Docker Engine 29.9.3. Docker Engine truy cập được khi chạy lệnh ngoài sandbox.

`BillingGatewayIT` dùng Compose và Keycloak thật. `FoundationCompose` và `KeycloakTokens` trả body và headers để kiểm tra correlation. Ca đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=BillingGatewayIT -Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS test-compile failsafe:integration-test failsafe:verify` exit 1, 1 test fail vì GET `/api/v1/invoices/me` trả 403 thay cho 200, 0 error/skip. Log, exit code và XML lưu dưới tiền tố `logs/s2-batch-5/T-059-red`.

`S1GatewayRoutes.java` thêm năm tuyến Billing với role và method cụ thể. `GatewayIT.java` tiếp tục kiểm tra tuyến thuộc sprint sau bị từ chối. `compose.yaml` dùng mạng nội bộ, các secret mount hiện có, service identity Billing và bật inbox, issuance, outbox trên profile `s1`. `mvnw.cmd -B -ntp -o -pl apps/gateway clean verify` exit 0, 1/1 test, log và XML dưới tiền tố `T-059-gateway-module`.

`BillingGatewayIT` 1/1 PASS trên Compose. `FoundationCompose` chạy `docker compose -f infra/compose/compose.yaml config --quiet` với env của fixture trước khi khởi động, exit 0. Test kiểm tra AT-23, AT-98–99 và AT-145 phần Billing, tạo DRAFT qua inbox, đóng term theo thời gian chạy thật, tạo ISSUED từ snapshot Enrollment và xác nhận `InvoiceIssued.v1` ở trạng thái PUBLISHED.

`mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=BillingGatewayIT,GatewayIT,GatewaySecurityIT,ComposeSmokeIT,FoundationSmokeIT,RabbitTopologyIT -Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS clean integration-test failsafe:verify` exit 0, 28 unit và 23 IT PASS, 0 fail/error/skip. Log, exit code và XML dưới tiền tố `logs/s2-batch-5/T-059-targeted`. PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0. Root pre-gate chạy lại đạt 342/342.

## S2 Batch 4 — Root verification PASS · 2026-12-06

`mvnw.cmd -B -ntp clean verify` chạy lại từ root, exit 0. Reactor 10/10 module đạt. Đối chiếu 74 báo cáo XML ghi nhận 339/339 pass, gồm 50 unit và 289 IT, 0 fail/error/skip. DatabaseIsolationIT 4/4, BillingPaymentSchemaIT 1/1, BillingPaymentIT 7/7, BillingOwnershipIT 3/3, S1GateTest và require-smoke-test-results đều đạt. Maven báo 57 phút 22 giây và kết thúc 00:17:11 UTC+07:00. Log, exit code và XML ở `logs/s2-batch-4/root-verify.log`, `root-verify.exit.txt` và `root-verify.summary.xml`.

T-056, T-057 và T-058 đã đạt các gate riêng và root gate. AT-12 và AT-13 phần Billing được kiểm tra qua phục hồi broker và hồi quy messaging. AT-59 có bằng chứng cho việc thanh toán quá hạn. Analytics của AT-59 thuộc S4 và Accounting thật của AT-158 thuộc S3. Dừng tại T-058.

## S2 Batch 4 — Lần root verification đầu · 2026-12-05

`mvnw.cmd -B -ntp clean verify` chạy 57 phút 40 giây, exit 1. XML ghi 339 test, 337 pass, 1 failure, 1 error, 0 skip. `DatabaseIsolationIT.flywayMigratesAndValidatesReferenceSchemas` vẫn đếm 5 migration Billing sau khi V6 đã được áp dụng. `S1GateTest` từ chối report vì lỗi đó. Các log và XML của lần đầu được lưu dưới tiền tố `logs/s2-batch-4/root-verify-first`.

T-056 đồng bộ số đếm reference migrations Billing từ 5 lên 6. Test tiếp tục yêu cầu đúng số migration được áp dụng, Flyway validate, migrate lần hai áp dụng 0 migration và cách ly quyền runtime. Lượt recheck incremental gặp class test cũ có lỗi `LockedImages cannot be resolved` và dừng trước các assertion. `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=DatabaseIsolationIT" "-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS" clean test-compile failsafe:integration-test failsafe:verify` exit 0, 4/4 pass, 0 fail/error/skip trên PostgreSQL 16.11. Lưu log và XML dưới tiền tố `T-056-isolation-stale-build` và `T-056-isolation-rerun`. Root gate chạy lại đầy đủ từ đầu.


## T-058 — PASS · 2026-12-06

InvoiceReadController, InvoiceReadRepository và BillingSecurity thêm GET InvoiceOwnership với một query trên Billing DB và chỉ chấp nhận Integration client đã xác minh, đúng audience và scope billing.ownership.read. Cả paymentId và paidAt được trả về, null trước khi thanh toán. updatedAt lấy từ invoices.updated_at và mọi timestamp dùng UTC. BillingOwnershipIT kiểm tra DRAFT/ISSUED/VOID và PAID, giá trị từ DB, chữ ký giả, sai audience, sai scope, user token, sai client có scope hợp lệ, 400/404 và lỗi đọc local 503.

- Ca đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=BillingOwnershipIT#returnsAuthoritativeIdentityStateAndTimestampsBeforeAndAfterPayment" "-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS" test-compile failsafe:integration-test failsafe:verify` exit 1 với 403 thay cho 200.
- `mvnw.cmd -B -ntp -o -pl services/billing verify` exit 0. `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=BillingOwnershipIT,BillingReadIT,FeePolicyIT,FoundationSmokeIT" "-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS" clean integration-test failsafe:verify` exit 0. 28 unit và 16 IT pass, 0 fail/error/skip. Ownership 3/3.

Phần Billing của AT-23, AT-98 và AT-99 đạt. Read suite kiểm tra hồi quy cách ly dữ liệu invoice của Student. Windows, Java 21.0.9, Docker 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0. Log và XML tại `logs/s2-batch-4/`. Targeted gate đạt ngày 2026-12-05 với trạng thái IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING. Root verification chung của Batch 4 đã đạt.


## T-057 — PASS · 2026-12-06

Billing API, security, command, repository và outbox ghi payment mô phỏng bằng số tiền đã phát hành. Claim khóa trước invoice, có giới hạn chờ. Payment, PAID/version/paidAt, response gốc, audit và PaymentRecorded.v1 cùng transaction. Mỗi payment lưu định danh bất biến và phát event qua publisher hiện có. Contract test xác minh biên của S2-B02. BillingPaymentIT chạy hai Finance Admin thật, replay đúng status, byte body và Content-Type, rollback khi audit hoặc outbox lỗi, phục hồi event khi RabbitMQ hoạt động lại, chặn DRAFT/VOID và xác minh số tiền, lines bất biến. BillingFinalizationRecoveryIT giữ nguyên hóa đơn PAID khi worker restart và khi nhận Cancel muộn.

- Ca đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=BillingPaymentIT#paysOverdueInvoiceAndReplaysOriginalResponseWhileKeepingIssuedFieldsAndEvent" "-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS" test-compile failsafe:integration-test failsafe:verify` exit 1 với 403 thay cho 201. Lần biên dịch trước đó exit 1 do kiểu helper JSON và tham số tạo schema, đã sửa và chạy lại ca đỏ.
- `mvnw.cmd -B -ntp -o -pl services/billing verify` exit 0. `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=BillingPaymentIT,BillingPaymentSchemaIT,BillingFinalizationRecoveryIT,BillingIssuanceIT,BillingOutboxIT,FoundationSmokeIT" "-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS" clean integration-test failsafe:verify` exit 0. 28 unit và 23 IT pass, 0 fail/error/skip. Payment 7/7, OpenAPI 11/11, finalization recovery 5/5.

AT-11, 50, 54, 55, 58, 155, phần payment của AT-59 và phần publish phục hồi của AT-12 đạt targeted. Phần Analytics của AT-59 sang S4, Accounting thật của AT-158 sang S3. Windows, Java 21.0.9, Docker 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0. Log và XML tại `logs/s2-batch-4/`. Targeted gate đạt ngày 2026-12-05 với trạng thái IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING. Root verification chung của Batch 4 đã đạt.


## T-056 — PASS · 2026-12-06

Migration Billing V6 và bản SQL tham chiếu thêm payment bất biến, FK invoice unique, claim theo issuer/subject/method/concrete path/key phân biệt hoa thường, response gốc giữ suốt MVP và deferred check khi commit. Billing runtime chỉ được đọc/ghi theo quyền đã cấp, không sửa hoặc xóa payment. `BillingPaymentSchemaIT` xác minh nâng cấp V5 trên invoice ISSUED, deferred rollback/reclaim, identity và dữ liệu replay. Hai suite migration hiện có tiếp tục chạy qua toàn bộ migration và kiểm tra các invariant cũ.

- Ca đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=BillingPaymentSchemaIT" "-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS" test-compile failsafe:integration-test failsafe:verify` exit 1, một assertion fail đúng vì chưa có V6.
- `mvnw.cmd -B -ntp -o -pl services/billing verify` exit 0. `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=BillingPaymentSchemaIT,BillingDraftSchemaIT,BillingFinalizationSchemaIT,FeePolicyIT,FoundationSmokeIT" "-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS" clean integration-test failsafe:verify` exit 0, 27 unit + 14 IT pass, 0 fail/error/skip.

Storage được kiểm tra cho AT-11/54/55. T-057 xác minh HTTP và cạnh tranh thực. Migration/schema và isolation được kiểm tra trong suite liên quan. Windows, Java 21.0.9, Docker 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0. Log và XML tại `logs/s2-batch-4/`. Targeted gate đạt ngày 2026-12-05 với trạng thái IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING. Root verification chung của Batch 4 đã đạt.

## S2 Batch 3B — Root verification PASS · 2026-12-05

`mvnw.cmd -B -ntp clean verify` chạy một lần tại root, exit 0. Reactor 10/10 module đạt. Đối chiếu 71 báo cáo XML ghi nhận 327/327 PASS, gồm 49 unit và 278 IT, 0 fail/error/skip. `BillingFinalizationRecoveryIT` 5/5, `BillingMessagingRecoveryIT` 2/2, `S1GateTest` và `require-smoke-test-results` đều đạt. Maven báo 53 phút 18 giây, kết thúc 21:41:26 UTC+07:00. Log, exit code và tổng hợp XML lần lượt ở `logs/s2-batch-3b/root-verify.log`, `root-verify.exit.txt` và `root-verify.summary.xml`.

T-054 và T-055 đạt targeted trước root với trạng thái `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Root gate này hoàn tất cả hai task. AT-10 completion và AT-12/13 phần Billing đạt trong Batch 3B. AT-50/155 có PAID thuộc T-057, wiring Compose thuộc T-059, và các assertion toàn luồng của S2 thuộc T-060/T-061. Phần Camel của AT-13 thuộc S3 và alert của AT-144 thuộc S4. Dừng tại T-055.

## T-055 — PASS · 2026-12-05

`BillingMessagingRecoveryIT` xác minh issuance commit khi RabbitMQ dừng và readiness vẫn HTTP 200. Chặn cập nhật PUBLISHED trong test tại PostgreSQL sau confirm dương, dừng publisher, khởi động lại cùng broker volume và thu hồi claim đã được fixture đặt tới hạn. Hai delivery có cùng event ID, correlation ID và byte payload canonical theo archive hash. PostgreSQL chỉ có một invoice, một line theo snapshot, một issuance audit và một outbox row.

Ca thứ hai dùng Enrollment, Student, Catalog, Keycloak, Billing, PostgreSQL và RabbitMQ thật. Gỡ binding Billing sau khi Enrollment đã kiểm tra topology, giữ các đích còn lại, sửa binding rồi replay từ Enrollment archive. Ngắt tiến trình Billing khi ACK đã được tạo sau commit nhưng chưa chuyển tới broker. Broker redeliver sau restart của consumer. Replay thêm một lần giữ nguyên receipt, projection, DRAFT và line. Metrics JMX của ứng dụng xác nhận pending/tuổi outbox, thu hồi lease, hai duplicate và không có lỗi xử lý trong consumer phục hồi. Runbook ghi cách bật hai Billing worker và bàn giao Compose cho T-059.

`mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=BillingMessagingRecoveryIT,BillingOutboxIT,BillingInboxIT,RabbitTopologyIT,FoundationSmokeIT" "-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS" clean integration-test failsafe:verify` exit 0. 27 unit và 18 IT đạt, 0 fail/error/skip. Log, exit code và tổng hợp XML tại `logs/s2-batch-3b/`. Môi trường Windows, Java 21.0.9, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0.

AT-12/13 phần Billing, AT-67/76, AT-148–149 và AT-156–157 đạt targeted. AT-61–65/66/68–73/75/159 đạt qua hồi quy liên quan. AT-74 có bằng chứng chung từ topology suite. Root verification chung của Batch 3B đã đạt.

## T-054 — PASS · 2026-12-05

Batch 3B được duyệt từ HEAD `4ae15b7`, working tree sạch, Batch 3A đã PASS root 320/320. Hai bản Constitution cùng SHA-256. Môi trường Windows, Java 21.0.9, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0.

`InvoiceFinalizer` và `FinalizationRepository` ghi claim/lease, outcome, lỗi, backoff và hoàn tất run vào Billing DB. Thứ tự khóa term → run → student → invoice → lines được giữ. Resume dùng work set, snapshot VERIFIED và policy FROZEN đã lưu. Invoice, event và audit outcome vẫn cùng transaction. Hoàn tất có kiểm tra outcome và audit atomically. `BillingFinalizationRecoveryIT` kiểm tra process kill sau commit một phần, claim hết hạn và token cũ, rollback khi audit lỗi, retry trên cùng run, chặn thiếu outcome, audited remediation và SUCCESS rỗng. Quy trình remediation ở `core-messaging-recovery.md`.

- Ca đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=BillingFinalizationRecoveryIT#completesEmptyRunAndLateCancelBeforeCreateCannotCreatePayableInvoice" "-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS" test-compile failsafe:integration-test failsafe:verify` exit 1. Một IT fail vì run rỗng không đạt SUCCESS.
- `mvnw.cmd -B -ntp -o -pl services/billing clean verify` exit 0. Module Billing đóng gói thành công.
- `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=BillingFinalizationRecoveryIT,BillingIssuanceIT,BillingFinalizationRequestIT,BillingSnapshotIT,BillingInputFreezeIT,BillingFinalizationSchemaIT,FoundationSmokeIT" "-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS" clean integration-test failsafe:verify` exit 0. 27 unit và 23 IT đạt, 0 fail/error/skip. Log, exit code và tổng hợp XML tại `logs/s2-batch-3b/`.

AT-10 phần completion, AT-52, AT-127–128 đạt targeted. AT-49/51/57/60 và S2-B01 vẫn đạt trong suite hồi quy, gồm immutable ISSUED, exact lines/amount, VOID không phát event và rollback audit/outbox. Root verification chung của Batch 3B đã đạt.

## S2 Batch 3A — Root verification PASS · 2026-12-05

`mvnw.cmd -B -ntp clean verify` chạy tại root, exit 0. Reactor 10/10 module đạt. Đối chiếu 69 báo cáo XML ghi nhận 320/320 PASS, gồm 49 unit và 271 IT, 0 fail/error/skip. `BillingOutboxIT` 3/3, `BillingIssuanceIT` 5/5, `S1GateTest` và `require-smoke-test-results` đều đạt. Maven báo 46 phút 59 giây, kết thúc 14:25:03 UTC+07:00. Log, exit code và tổng hợp XML lưu tại `logs/s2-batch-3a/root-verify.log`, `root-verify.exit.txt` và `root-verify.summary.xml`.

T-052 và T-053 PASS. AT-10 và AT-12/13 có bằng chứng cho phần issuance/outbox trong Batch 3A. Phần hoàn tất run, phục hồi messaging và redelivery đã phân bổ cho Batch 3B. Payment và các assertion tích hợp hoặc Analytics vẫn theo các gate đã phân bổ. Dừng tại T-053.

## T-053 — PASS · 2026-12-05

`InvoiceFinalizer` dùng snapshot VERIFIED và phí FROZEN để đối chiếu đúng ID, section, course, code, credits và tiền từng dòng. Transaction READ COMMITTED khóa term → run → student → invoice → lines. Invoice, outcome/counter, InvoiceIssued và audit cùng commit. VOID có số tiền 0 và không có sự kiện. NO_INVOICE không tạo invoice. V5 bảo vệ trạng thái, dữ liệu invoice đã phát hành và các dòng liên quan. Worker phát hành và publisher được bật qua `SDU_BILLING_ISSUANCE_ENABLED` và `SDU_BILLING_OUTBOX_ENABLED` tương ứng.

- Lượt đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingIssuanceIT#issuesExactVerifiedRowsAtTheCreditCapEvenWhenDraftHasEqualTotalsAndProjectionIsPending' '-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS' test-compile failsafe:integration-test failsafe:verify` exit 1. Một IT fail vì outcome vẫn chưa ISSUED sau VERIFIED. Hai lần compile lỗi kiểu dữ liệu trong fixture đã được sửa và lưu log riêng.
- `mvnw.cmd -B -ntp -o -pl services/billing clean verify` exit 0. Module build và đóng gói thành công.
- `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingIssuanceIT,BillingDraftSchemaIT,BillingFinalizationSchemaIT,BillingInputFreezeIT,BillingDraftIT,BillingCancellationIT,DatabaseIsolationIT' '-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS' clean integration-test failsafe:verify` exit 0. 27 unit và 18 IT, gồm 5 IT issuance, 0 fail/error/skip. Log và XML tại `logs/s2-batch-3a/`.

AT-08 đạt qua Enrollment, RabbitMQ và Billing thật. AT-49/51/57/60 và S2-B01 được kiểm tra với late Create, tập registration khác có tổng bằng nhau, VOID sau last-cancel, race theo term lock và snapshot VERIFIED thay pending projection. Kiểm tra thêm invoice mới từ snapshot, canonical event hash, sự bất biến của invoice đã phát hành và rollback khi ghi audit hoặc outbox lỗi. Ca snapshot rỗng kiểm tra phần invoice của AT-127/128. Completion SUCCESS và recovery của cả run thuộc Batch 3B. Môi trường Windows, Java 21.0.9, Docker 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0.

Targeted gate đạt trước root với trạng thái `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Root verification chung của S2 Batch 3A đã đạt.

## T-052 — PASS · 2026-12-05

Phạm vi được duyệt là S2 Batch 3A (T-052–T-053) trên HEAD `2bd6aaf`. ADR Fast-track, ADR S2, plan và tasks ghi riêng Batch 3A/3B. Hai bản Constitution trùng từng byte.

Billing dùng migration V4 và DDL tham chiếu tương ứng. Publisher dùng lease, claim token và `SKIP LOCKED`, gửi bên ngoài transaction và chỉ lưu PUBLISHED khi confirm dương không kèm mandatory return. Archive giữ nguyên event ID/body. Billing đọc topology do RabbitMQ quản lý và báo messaging DEGRADED khi mất binding. Readiness vẫn trả 200 khi messaging suy giảm. Các suite schema giữ nguyên assertion nghiệp vụ và tính thêm V4 trong số migration chính xác.

- Lượt đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingOutboxIT#blocksDriftAndArchivesTheOriginalEventAfterRepair' '-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS' test-compile failsafe:integration-test failsafe:verify` exit 1. Một IT gặp đúng lỗi thiếu `outbox_events` trên baseline.
- `mvnw.cmd -B -ntp -o -pl services/billing clean verify` exit 0. Module build và đóng gói thành công. Các IT Billing nằm trong module hạ tầng.
- `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingOutboxIT,BillingDraftSchemaIT,BillingFinalizationSchemaIT,DatabaseIsolationIT,RabbitTopologyIT' '-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS' clean integration-test failsafe:verify` exit 0. 27 unit, 16 IT, 0 fail/error/skip. Log và XML tại `logs/s2-batch-3a/`.

Windows, Java 21.0.9, Docker 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. AT-61–65 được kiểm tra qua mất binding sau khi validate, mandatory return, binding repair, confirm timeout, lease hết hạn và confirm cũ bị từ chối. Targeted gate đạt với trạng thái `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`, cho phép bắt đầu T-053 trong cùng batch. Root verification chung của S2 Batch 3A đã đạt.

## S2 Batch 2 — Root verification PASS · 2026-12-05

`mvnw.cmd -B -ntp clean verify` chạy tại root, exit 0. Reactor 10/10 module đạt. Đối chiếu 67 báo cáo XML ghi nhận 312/312 PASS, gồm 49 unit và 263 IT, 0 fail/error/skip. Bốn suite mới bao phủ 11 IT, gồm `BillingFinalizationSchemaIT` 1/1, `BillingFinalizationRequestIT` 3/3, `BillingSnapshotIT` 5/5 và `BillingInputFreezeIT` 2/2. `S1GateTest` và `require-smoke-test-results` đạt. Maven báo thời gian 46 phút 12 giây, kết thúc 03:09:16 UTC+07:00. Log, exit code và tổng hợp XML lưu tại `logs/s2-batch-2/root-verify.log`, `root-verify.exit.txt` và `root-verify.summary.xml`.

AT-48/53/129–131 đạt theo các oracle Batch 2. AT-10 và AT-60 được xác minh đến barrier, bao gồm closure, count/hash, work set, rollback và race với inbox. AT-08 vẫn đạt qua `BillingCancellationIT`. `CoreAcceptanceIT` đạt 50/50 lượt healthy với p95 round trip 1.868,65 ms và ca tranh ghế cuối có đúng 1 thành công, 99 từ chối nghiệp vụ. Đã xác minh S2-B01 qua các lượt pending, rollback, VERIFIED, late Create/Cancel và bằng chứng discrepancy. Các assertion về issuance, VOID, payment và hoàn tất sprint theo các task đã phân bổ sau Batch 2. T-048–T-051 PASS. Dừng tại T-051.

## T-051 — PASS · 2026-12-05

Trong `SnapshotLoader` và `FinalizationRepository`, freeze giữ khóa term rồi current run. Cùng transaction ghi page cuối, xác minh hash/count, materialize hợp snapshot students và DRAFT students, lưu lịch sử pending đã supersede, ghi audit và đặt VERIFIED. `InboxProcessor` và `BillingInboxRepository` tiếp tục nhận projection sau VERIFIED và ghi discrepancy theo registration, closure, event và correlation. Đã kiểm tra mọi dòng, tổng, số tiền và version của DRAFT giữ nguyên qua race và qua late Create/Cancel.

- Lượt đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingInputFreezeIT#rollsBackVerifiedSnapshotAndWorkSetTogetherOnAFailedFreezeWrite' test-compile failsafe:integration-test failsafe:verify` exit 1. 1 IT fail đúng oracle vì bản T-050 chưa ghi work set trong freeze, 0 error/skip.
- `mvnw.cmd -B -ntp -o -pl services/billing package` ban đầu exit 0 nhưng dùng bytecode cũ trong target. Lượt integration-test/failsafe:verify sau đó exit 1 với 3 lỗi startup từ BeforeAll. Log ứng dụng xác nhận `Unresolved compilation problems` từ bytecode đã đóng gói dù Maven báo class up-to-date. Giữ `T-051-package-1.log`, `T-051-targeted-1.log` và `T-051-targeted-billing-startup.log`.
- `mvnw.cmd -B -ntp -o -pl services/billing clean package` exit 0, biên dịch lại 30 nguồn Java bằng javac.
- `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingInputFreezeIT,BillingSnapshotIT,BillingDraftIT' '-Djunit.jupiter.tempdir.cleanup.mode.default=ON_SUCCESS' clean integration-test failsafe:verify` exit 0. 27 unit và 10 IT đạt, 0 fail/error/skip, thời gian 6 phút 25 giây. PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0, Enrollment thật, Java 21.0.9 và Windows. Log và exit code trong `logs/s2-batch-2/`.

Các ca xác minh rollback cả snapshot và work set khi ghi work set lỗi, retry trên cùng run, audit giữ timestamp pending gốc, ACK sau commit, late event có discrepancy và không sửa DRAFT, và khóa term được chia sẻ giữa inbox và freeze. S2-B01 vẫn đạt. AT-60 đã kiểm tra race đến barrier, AT-10/49–52/127–128/155 còn các assertion downstream tại các task được phân bổ. Root verify chung của S2 Batch 2 đã đạt.

## T-050 — PASS · 2026-12-05

Thêm `SnapshotLoader`, `FinalSnapshotPage`, `SnapshotRepository` và truy vấn claim, checkpoint, trạng thái trong `FinalizationRepository`. Sử dụng lease theo clock PostgreSQL và claim token. Gọi Enrollment bên ngoài transaction, sau đó kiểm tra claim/cursor dưới khóa term rồi ghi rows và checkpoint cùng transaction. Hash SHA-256 từ JSON canonical theo thứ tự registrationId. Kiểm tra count, term/closure, row identity, credits, frozen fee math và invariants theo student/section trước VERIFIED. Lỗi snapshot không commit page lỗi hoặc authorize issuance.

- Lượt đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingSnapshotIT#deduplicatesIdenticalRowsAndCountsEachRegistrationOnce' test-compile failsafe:integration-test failsafe:verify` exit 1 vì run chưa thể tiến tới SNAPSHOT_VERIFIED, 1 IT fail, 0 error/skip.
- Lượt đầu `mvnw.cmd -B -ntp -o -pl services/billing package` exit 1 do overload JdbcTemplate.query chưa xác định kiểu. Khai báo ResultSetExtractor<Digest>, build lại exit 0. Log lượt đầu `T-050-package-1.log`.
- `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingSnapshotIT,BillingFinalizationRequestIT' integration-test failsafe:verify` exit 0. 27 unit và 8 IT đạt, 0 fail/error/skip. PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0, Enrollment thật, Java 21.0.9 và Windows. Log và exit code trong `logs/s2-batch-2/`.

AT-129–131 được xác minh qua cursor bị authority từ chối, registrationId xung đột và phục hồi cursor đã commit sau 503 rồi kill/restart. Kiểm tra thêm claim stale, hash và thứ tự, credits vượt 24, row lặp giống hệt, digest rỗng từ Enrollment tự đóng kỳ, và chưa phát sinh invoice. AT-10/127 mới xác minh prerequisite/snapshot. T-051 đủ điều kiện bắt đầu theo Fast-track.

## T-049 — PASS · 2026-12-05

Thêm `FinalizationController`, `FinalizationRequests` và `FinalizationRepository`, nối với role FINANCE_ADMIN và Enrollment client dùng chung với inbox. Đọc lifecycle trước khi mở transaction. Kiểm tra CLOSED, closure, count/hash, FROZEN policy và due date, rồi khóa term khi tìm hoặc tạo run. Request dùng business idempotency theo term và closure. Run và audit thành công commit cùng nhau trước khi trả 202. GET đọc các trường tiến độ theo Billing OpenAPI. Audit lỗi làm rollback run và term state mới.

- Lượt đỏ `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingFinalizationRequestIT#validatesAuthoritativeClosureConfigurationBeforeCreatingAnything' test-compile failsafe:integration-test failsafe:verify` exit 1. Baseline trả 403 khi oracle yêu cầu 409, 1 IT fail, 0 error/skip.
- Lượt đầu `mvnw.cmd -B -ntp -o -pl services/billing package` exit 1 vì thiếu khai báo IOException trong bean inbox. Sửa khai báo, build lại exit 0. Log lượt đầu `T-049-package-1.log`.
- `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingFinalizationRequestIT,BillingInboxIT' integration-test failsafe:verify` exit 0. 27 unit và 8 IT đạt, 0 fail/error/skip. PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0, Java 21.0.9 và Windows. Log và exit code trong `logs/s2-batch-2/`.

Xác minh AT-48 và AT-53, điều kiện đầu vào AT-10, kiểm soát quyền, lỗi authority, xung đột closure, shape status và rollback audit. Không phát sinh invoice trong các ca submit. T-050 đủ điều kiện bắt đầu theo Fast-track.

## T-048 — PASS · 2026-12-05

Thêm `V3__billing_finalization.sql` và bản reference trùng byte. `BillingFinalizationSchemaIT` kiểm tra nâng cấp V2 → V3, một run mỗi term và closure, snapshot khóa theo closure và registration, FK theo term và closure, cursor và count, uniqueness của work set, quyền runtime tối thiểu và snapshot bất biến sau VERIFIED. Cập nhật số migration phải đạt trong `BillingDraftSchemaIT` và `DatabaseIsolationIT` để bao phủ V3. V1 và V2 giữ nguyên.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingFinalizationSchemaIT' test-compile failsafe:integration-test failsafe:verify` | 1 | Lượt đỏ có 1 IT fail vì chưa có V3, 0 error/skip. |
| `mvnw.cmd -B -ntp -o -pl services/billing,tests/infrastructure '-Dit.test=BillingFinalizationSchemaIT,BillingDraftSchemaIT,DatabaseIsolationIT,FeePolicyIT,FoundationSmokeIT' integration-test failsafe:verify` | 0 | 27 unit và 17 IT đạt, 0 fail/error/skip. |
| `git diff --check` | 0 | Không có lỗi whitespace. |

Windows, Java 21.0.9, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Hồi quy AT-56/133 và AT-102 đạt. Các AT finalization ở T-048 mới có bằng chứng schema, chờ các task runtime. Log và exit code nằm trong `logs/s2-batch-2/`. T-049 đủ điều kiện bắt đầu theo Fast-track.

## S2 Batch 1 — Root verification PASS · 2026-12-05

`mvnw.cmd -B -ntp clean verify` chạy tại root, exit 0. Reactor 10/10 module đạt. Đối chiếu 63 XML ghi nhận 301/301 PASS, gồm 49 unit và 252 IT, 0 fail/error/skip. `S1GateTest` và `require-smoke-test-results` đạt. Lượt root mất 38 phút 03 giây, kết thúc 01:35:31 UTC+07:00. Kiểm tra lại SHA-256 của 34 file đầu vào cho thấy chúng khớp manifest của lượt chạy trước khi cập nhật trạng thái nghiệm thu.

Root bao phủ T-044–T-047 và hồi quy S0/S1. `CoreAcceptanceIT` xác nhận 50/50 lượt healthy, p95 1.765,70 ms, và ca tranh ghế cuối đúng 1 thành công, 99 từ chối nghiệp vụ. AT-08 đạt các assertion hủy trong Batch 1. Sprint S2 vẫn có gate riêng T-060/T-061. Log, exit, manifest và thống kê XML lưu tại `logs/s2-batch-1/root-verify.log`, `root-verify.exit.txt`, `root-verify.files.txt` và `root-verify.summary.json`. Dừng sau T-047.

## T-047 — PASS · 2026-12-05

`mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingReadIT#authoritativeIdentityAbsenceIsDistinctFromAnEmptyInvoicePage' test-compile failsafe:integration-test failsafe:verify` trả exit 1 ở lượt đỏ. JAR T-046 trả 403 cho Student đã ánh xạ vì đường đọc chưa được cung cấp. Một IT fail đúng oracle, 0 error/skip. Log `logs/s2-batch-1/T-047-red.log` và exit sidecar.

Lượt build đầu `mvnw.cmd -B -ntp -o -pl services/billing package` trả exit 1 do overload `NamedParameterJdbcTemplate.query` không suy luận được kiểu lambda. Đã khai báo kiểu `ResultSetExtractor<Page>` rõ ràng trước khi chạy lại. Log `logs/s2-batch-1/T-047-package-1.log`.

Thêm `InvoiceReadController`, `InvoiceReadRepository`, `StudentIdentity`, phân quyền trong `BillingSecurity` và các bộ `BillingReadIT`, `BillingCancellationIT`. Billing tra danh tính theo issuer/subject của JWT đã xác minh bằng service token, rồi chỉ tra invoice từ Billing DB. Query PostgreSQL dùng một snapshot cho count, page và lines. Kiểm thử thật xác minh 200 trang rỗng, 404 thiếu ánh xạ, 503 khi authority lỗi/timeout hoặc DB từ chối đọc, 401/403, ownership, filters, pagination, DRAFT và giới hạn dữ liệu trả về.

Build Billing chạy lại exit 0. `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingReadIT,BillingCancellationIT,FeePolicyIT' integration-test failsafe:verify` exit 0, 27 unit và 12 IT đạt, 0 fail/error/skip. Log `logs/s2-batch-1/T-047-targeted.log` và exit sidecar. PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0 và Java 21.0.9.

AT-08 xác minh hai lần DELETE đều 204, seats và credits giảm đúng một lần, Enrollment phát một Cancel và Billing áp dụng đúng một lần để giữ DRAFT rỗng. Luồng thực tế đi qua Catalog, Student, Enrollment, RabbitMQ và Billing. Các nhánh phân quyền, wrong audience, ownership và kiểm tra token trong log cung cấp bằng chứng Billing cho AT-22/23/98/109. Root gate Batch 1 đã đạt và bao phủ các kết quả này.

## T-046 — PASS · 2026-12-05

`mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingDraftIT#outOfOrderDeliveryPreservesWholeDraftAndReconcilesAfterRestart' test-compile failsafe:integration-test failsafe:verify` trả exit 1 trên JAR T-045. Receipt từ bốn Create đã commit nhưng DRAFT còn thiếu. Một IT fail đúng oracle, 0 error/skip. Log `logs/s2-batch-1/T-046-red.log` và exit sidecar.

Thêm `DraftReconciliation`, `DraftRepository` và `BillingDraftIT`. Receipt, projection, pending và DRAFT đi qua cùng transaction. Với lifecycle seed, term row được tạo dưới advisory lock trước khi khóa registration. Nếu seed cùng một event xung đột, rollback transaction trước khi commit quarantine. Bộ test T-045 chạy lại để xác minh thay đổi này.

`mvnw.cmd -B -ntp -o -pl services/billing package` exit 0. `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingDraftIT,BillingInboxIT' integration-test failsafe:verify` exit 0, 27 unit và 8 IT đạt, 0 fail/error/skip. Log `logs/s2-batch-1/T-046-targeted.log` và exit sidecar. PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0 và Java 21.0.9.

S2-B01 đã xác minh 24 → 30 → 24 với hai registration ID khác nhau, pending giữ nguyên timestamp qua restart và qua event không làm giảm credits, DRAFT giữ nguyên từng line và totals trong lúc pending, tập line đầy đủ và chính xác sau recovery. Invoice vẫn có cap 24. Các ca bổ sung xác minh giá FROZEN, số nguyên ở giới hạn cấu hình, last-cancel giữ DRAFT rỗng, AT-69 không tạo invoice và rollback cả receipt/projection khi ghi line lỗi. Gauge đọc count và oldest age từ database. Kiểm thử alert, verified freeze và full AT-08 theo các task đã phân bổ. T-047 đủ điều kiện bắt đầu.

## T-045 — PASS · 2026-12-05

Thêm listener cho bốn Enrollment events, validator lấy JSON Schema canonical, Billing inbox repository, client lifecycle và `BillingInboxIT`. Khóa event → term → registration bằng PostgreSQL. REST dùng Billing service credentials và chạy ngoài transaction. Receipt và projection commit trước manual ACK. Closed head, tombstone, trùng envelope, xung đột phiên bản hiện tại hoặc lịch sử, quarantine, rollback, redelivery và phục hồi khi authority/DB không khả dụng đã được kiểm thử. AT-69, AT-139, AT-140 đạt targeted. Lỗi authority dùng HTTP fixture, vòng message qua PostgreSQL và RabbitMQ thật, lấy token từ Keycloak thật.

`mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingInboxIT#cancelBeforeCreateAndHistoricalConflictLeaveTombstone' test-compile failsafe:integration-test failsafe:verify` trả exit 1 ở lượt đỏ. PostgreSQL, RabbitMQ và Keycloak khởi động, nhưng Billing chưa có consumer để lưu receipt CLOSED. Một IT fail đúng oracle, 0 error/skip. Log `logs/s2-batch-1/T-045-red.log`.

Lượt targeted đầu sau implementation dùng `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingInboxIT,FoundationSmokeIT' integration-test failsafe:verify`, exit 1. 27 unit đạt, 5/7 IT đạt. Oracle kiểm tra số message của broker quá sớm khi authority trả 503. Lỗi làm ca fail trước khi khôi phục authority, để lại message cũ và làm ca tiếp theo timeout khi đợi queue rỗng sau redelivery. Đã chuyển assertion sang chờ broker báo chính xác message đang unacked, rồi chờ ACK sau khi authority phục hồi. Giữ nguyên các assertion receipt, projection và ACK. Log `logs/s2-batch-1/T-045-targeted-1.log`.

`mvnw.cmd -B -ntp -o -pl services/billing package` exit 0. Lượt rerun cùng targeted command exit 0, 27 unit và 7 IT đạt, 0 fail/error/skip. PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0, Java 21.0.9. Log `logs/s2-batch-1/T-045-targeted-2.log` và exit sidecar. T-046 đủ điều kiện bắt đầu.

## T-044 — PASS · 2026-12-05

Thêm `V2__billing_draft.sql` cho Billing và bản reference trùng byte. V2 tạo inbox và chỉ mục fingerprint, quarantine, term state, projection/tombstone, DRAFT invoice/line và pending reconciliation. `BillingDraftSchemaIT` xác minh migration mới và nâng cấp V1, dữ liệu fee/audit V1, unique student-term và registration trên mỗi invoice, phép tính line, cap 0–24 độc lập với projection và quyền runtime. `DatabaseIsolationIT` yêu cầu thêm đúng một migration reference cho Billing và xác minh AT-102. `FeePolicyIT` chạy hồi quy AT-56/133. Migration V1 giữ nguyên.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingDraftSchemaIT' integration-test failsafe:verify` trước V2 | 1 | 27 unit đạt, 2 IT fail vì thiếu V2 trên fresh và upgrade, 0 error/skip. |
| `mvnw.cmd -B -ntp -o -pl services/billing package` | 0 | Build JAR Billing. Suite Billing được chạy qua Failsafe trong infrastructure. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=BillingDraftSchemaIT,DatabaseIsolationIT,FeePolicyIT,FoundationSmokeIT' integration-test failsafe:verify` | 0 | 27 unit và 16 IT đạt, 0 fail/error/skip. Log `logs/s2-batch-1/T-044-targeted.log` và exit sidecar. |

Windows, Java 21.0.9, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. T-044 xác minh schema và quyền runtime. T-045–T-047 xác minh hành vi inbox, DRAFT và AT-08. Root gate Batch 1 đã đạt và bao phủ các kết quả này.

## S2 Batch 1 · Phê duyệt S2-B03 · 2026-12-05

Project Owner đã phê duyệt phản hồi `404 RESOURCE_NOT_FOUND` khi Student xác nhận không có ánh xạ, `200` với trang rỗng cho Student đã ánh xạ, và `503 DEPENDENCY_UNAVAILABLE` khi dependency lỗi hoặc timeout. Đã đồng bộ SDD §16.9, Billing OpenAPI, spec và plan S2. [S2-B03](../adr/sdd-v2.0-s2-billing-decisions.md#s2-b03--student-invoice-list-identity-outcomes)

`mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dtest=OpenApiContractTest#studentInvoiceListDistinguishesEmptyPageMissingIdentityAndDependencyFailure' test` trả exit 1 trước khi đồng bộ OpenAPI, một ca fail ở mô tả lỗi, 0 skip. `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dtest=OpenApiContractTest,EventContractTest' test` sau khi đồng bộ trả exit 0, 14/14, 0 fail/error/skip. `git diff --check` trả exit 0. Gate runtime của T-047 sẽ kiểm tra các phản hồi từ ứng dụng thực tế.

## S2 Batch 1 · T-047 — BLOCKED · 2026-12-05

Baseline `78b8f5c`, working tree sạch trước khi sửa. T-043 đã PASS với root S1 286/286. Hai bản Constitution cùng SHA-256 `236105075a8e690cf3b8489ebd3b542f71b9a4dfae62f7fafaeff344349abcf0`.

T-047 yêu cầu `BillingReadIT` kiểm tra trường hợp Student xác nhận không có ánh xạ danh tính và phân biệt với lỗi không truy cập được dịch vụ. Plan mục **API outcomes and state rules** quy định `404 RESOURCE_NOT_FOUND` khi không tìm thấy chủ thể. Student OpenAPI và SDD §17.1 quy định Student trả `404` cho danh tính không tồn tại. Billing OpenAPI `GET /api/v1/invoices/me` chỉ khai báo `200`, `400`, `401`, `403`, `429`, `500` và `503`. Các nguồn chưa thống nhất về phản hồi Billing tương ứng. [T-047](../../specs/001-s2-billing/tasks.md#batch-1--inbox-projection-and-draft-us1-us4) · [Plan](../../specs/001-s2-billing/plan.md#api-outcomes-and-state-rules) · [Student OpenAPI](../../contracts/openapi/student-v1.yaml) · [Billing OpenAPI](../../contracts/openapi/billing-v1.yaml)

Quyết định cần Project Owner phê duyệt là xác nhận phản hồi public khi không có ánh xạ Student và đồng bộ nguồn quy phạm. Cách khớp plan hiện tại là bổ sung `404 RESOURCE_NOT_FOUND` vào Billing OpenAPI cho `GET /api/v1/invoices/me`, giữ `503` cho lỗi dependency. Dừng batch ở bước đối chiếu nguồn theo chỉ thị thực thi. T-044–T-047 giữ ô mở. Diff chỉ ghi bằng chứng và dọn trailing whitespace, dòng trống cuối file ở ba tài liệu S2 cùng ADR S2.

| Kiểm tra | Exit | Kết quả |
|---|---:|---|
| `git diff-tree --check 78b8f5c^ 78b8f5c` | 1 | Baseline có bốn dòng trailing whitespace và bốn file có dòng trống cuối file. |
| `git diff --check 78b8f5c^` sau dọn whitespace | 0 | Không còn lỗi whitespace trong phạm vi commit S2 và các thay đổi hiện tại. |
| `docker info --format '{{.ServerVersion}}'` | 1 → 0 | Sandbox từ chối truy cập named pipe. Lượt kiểm tra được cấp quyền xác nhận Docker Engine 29.9.3. Java 21.0.9. |

Chưa khởi chạy targeted verification, PostgreSQL/RabbitMQ Testcontainers hoặc root `clean verify`. Chưa có log root S2 hay assertion AT mới, gồm AT-08 phần Billing và AT-69/139/140. Bằng chứng AT-08 phần Enrollment vẫn thuộc S1.

## T-043 — PASS · 2026-12-04

T-001–T-042 có đủ 42 mục PASS mới nhất và ô hoàn tất. Root tiên quyết T-042 đạt 284/284. T-043 đối chiếu 160 AT, ADR, lifecycle, security, DB/migration, contracts, durable audit, metrics và alert. [Traceability và điều kiện bàn giao](s1-acceptance.md)

Phát hiện một thiếu sót hạ tầng S1. Plan §3 yêu cầu profile `s1` có Student, Catalog, Enrollment và Billing fee-policy. Cấu hình gốc chỉ render PostgreSQL, RabbitMQ, Keycloak và Gateway cùng hai bước bootstrap Keycloak. Đã thêm bốn JAR hiện có vào profile nội bộ, mount riêng runtime password/client secret và CA, định tuyến issuer qua Gateway, và dùng Flyway đã khóa với riêng credential migration cho từng DB trước khi seed. Phạm vi Billing là fee policy. [Bootstrap S1](bootstrap.md)

Diff T-043 gồm `infra/compose/compose.yaml`, `ComposeSmokeIT`, `FoundationCompose`, `S1Flyway`, `S1GateTest`, cấu hình Surefire phase verify, helper report guard và các runbook. `S1GateTest.requiredEvidenceAndNoSkippedTests` đọc prerequisite, mirror, báo cáo cần thiết, k6 metrics và trạng thái AT-08/13. Guard báo cáo hiện có kiểm tra mọi XML, gồm báo cáo của gate.

| Kiểm tra | Exit | Kết quả |
|---|---:|---|
| `docker compose --env-file infra/images.lock.env --profile s1 -f infra/compose/compose.yaml config --quiet` và `config --services` trước sửa | 0 | YAML hợp lệ với env fixture. Danh sách render thiếu cả bốn domain app S1. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=ComposeSmokeIT#s1ProfileStartsPrivateCoreServices' integration-test failsafe:verify` trước sửa | 1 | 26 unit đạt, một IT fail đúng oracle vì profile thiếu bốn app. 0 error/skip. |
| Cùng targeted command sau thêm cấu hình | 0 | 26/26 unit, Compose S1 1/1. Apply và validate Flyway bằng từng migration role, seed Student, khởi động bốn JAR với DB/broker/IAM thật, gọi bốn route qua Gateway HTTPS. Rà soát tiếp thu hẹp mount của runner Flyway xuống riêng credential migration đang dùng. |
| `npm.cmd ci` và `npm.cmd run build` tại `apps/web` | 0 / 0 | TypeScript và Vite build đạt. |
| Gitleaks 8.24.3 khóa bởi CI với `git --log-opts=--all` và `dir` | 0 / 0 | Quét 16 commit và bản sao diff Batch 4B, 0 finding. |
| Đối chiếu AT, `fc.exe /b`, `git diff --check` và kiểm kê diff contract/migration | 0 | 160/160 AT có đúng một dòng nhóm. Hai bản Constitution trùng byte. Contract và applied migrations trùng baseline `2ee2a34`. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=ComposeSmokeIT,FoundationSmokeIT,RestartPersistenceIT' verify` | 1 | 26/26 unit, 5/5 IT, 0 skip. Cả hai ca Compose, PostgreSQL/RabbitMQ smoke và restart đạt. `S1GateTest` dừng vì yêu cầu nhầm Surefire report từ module Student, nơi toàn bộ suite hiện hành thuộc Failsafe. Đã chỉnh inventory kiểm tra đúng các suite Student hiện có. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure test-compile surefire:test@s1-acceptance-gate antrun:run@require-smoke-test-results` | 0 | `S1GateTest.requiredEvidenceAndNoSkippedTests` 1/1 và full report guard đạt trên các report đã kiểm chứng. 0 failure/error/skip. |
| `mvnw.cmd -B -ntp clean verify` | 0 | Reactor 10/10, 286/286 PASS từ 58 XML, gồm 48 unit và 238 IT. 0 failure/error/skip. Failsafe verify, S1GateTest 1/1 và `require-smoke-test-results` đạt. Kết thúc lúc 16:31:12 UTC+07:00 sau 28 phút 49 giây. Exit code được xác nhận từ phiên lệnh đã hoàn tất. |

Sau targeted gate, trạng thái là `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Lượt root đã hoàn tất được dùng lại sau khi đối chiếu exit code, log và XML. S1 **GO**, 0 blocker P0/P1 còn mở. Profile Compose S1 có đủ bốn ứng dụng và đã qua smoke HTTPS. AT-08 và AT-13 giữ PARTIAL với các phần Billing/Camel deferred. [Kết quả và bàn giao S2](s1-acceptance.md)

## T-042 — PASS · 2026-12-04

Baseline `2ee2a34`, working tree sạch trước khi sửa. T-001–T-041 đã PASS, root Batch 4A 280/280. Hai bản Constitution trùng byte, SHA-256 `236105075a8e690cf3b8489ebd3b542f71b9a4dfae62f7fafaeff344349abcf0`. Fast-track Batch 4B yêu cầu root PASS riêng cho T-042 trước khi bắt đầu T-043.

Diff gồm `CoreAcceptanceIT`, `S1Applications`, workload `tests/performance/registrations.js`, oracle `EnrollmentInboxIT.RegistrationIT` và `StudentApiIT.RegistrationEndpointIT`, cùng [báo cáo hiệu năng](performance-s1.md). Thay đổi phục hồi p95 ở `StudentClient` có test riêng `StudentClientTokenReuseTest`. PostgreSQL/RabbitMQ chạy qua Testcontainers, Keycloak qua Compose, Gateway và bốn service qua executable JAR. k6 OSS dùng image khóa theo digest.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `powershell -NoProfile -ExecutionPolicy Bypass -File .specify/scripts/powershell/check-prerequisites.ps1 -Json -RequireTasks -IncludeTasks` | 0 | Lượt gọi script trực tiếp bị PowerShell Execution Policy chặn. Lượt chạy với policy riêng cho tiến trình trả feature `specs/s0-s1` và `tasks.md`. |
| `docker compose -f infra/compose/compose.yaml config --quiet` khi thiếu fixture env | 1 | Thiếu biến cấu hình và đường dẫn secret. `FoundationCompose.up()` nạp file khóa image và env riêng của fixture, chạy config quiet trước smoke. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=CoreAcceptanceIT,FoundationSmokeIT,ComposeSmokeIT,RestartPersistenceIT' integration-test failsafe:verify` | 1 | 26/26 unit, 4/4 smoke và restart đạt, CoreAcceptanceIT 0/2 với 2 error, 0 skip. Kỳ mở và warm-up 201. Hai lượt dừng trước k6 vì fixture xin token cho username `sdu-test-student-001`, trong khi manifest đặt tên tài khoản đầu là `sdu-test-student`. Đã sửa fixture lấy danh sách ACTIVE trực tiếp từ manifest. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=CoreAcceptanceIT integration-test failsafe:verify` | 1 | 26/26 unit và CoreAcceptanceIT 1/2, 1 failure, 0 skip. k6 Healthy 50 exit 0, 50/50 phản hồi 201, p95 1.946,8 ms. k6 Last seat 100 exit 99, một 201, 94 `SECTION_FULL` và 5 `503 DEPENDENCY_UNAVAILABLE`. Enrollment HTTP metrics ghi đủ 50 và 100 request. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=CoreAcceptanceIT#lastSeat100RequestsExactlyOneCommit,StudentApiIT,FoundationSmokeIT' integration-test failsafe:verify` | 1 | 26/26 unit và 9/10 IT đạt, 0 skip. Ca 100 giữ đúng một hiệu ứng commit và ghi 98 `SECTION_FULL`, một `503 STUDENT_SERVICE_UNAVAILABLE`, 0 lỗi persistence có SQLSTATE tại Enrollment. Bộ lọc `StudentApiIT` chạy 7 ca ở lớp ngoài. Fixture nghiệm thu tăng ngân sách kết nối lên 160 để cô lập sức ép từ số client và tác vụ nền, bật `fsync` và `synchronous_commit`. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=CoreAcceptanceIT,StudentApiIT$RegistrationEndpointIT,StudentApiIT$StudentClientIT,FoundationSmokeIT' integration-test failsafe:verify` | 1 | 26/26 unit, CoreAcceptanceIT 2/2, FoundationSmokeIT 2/2, StudentClientIT 5/5, 0 skip. Hai workload k6 đạt và oracle hiệu ứng PostgreSQL đạt. RegistrationEndpointIT nhận đúng 503 sau khi proxy trì hoãn eligibility, sau đó dừng vì cột `credits` không định danh trong câu SQL oracle. Đã chỉ định cột `s.credits` và giữ kiểm tra credit bằng 0. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=StudentApiIT$RegistrationEndpointIT' integration-test failsafe:verify` | 0 | 26/26 unit và RegistrationEndpointIT 1/1. POST mới với Student eligibility bị giữ ở proxy trả 503 trong giới hạn 2–5 giây. Ghế, credit, registration, pair, idempotency và outbox vẫn theo trạng thái trước lệnh. Replay, kiểm thử commit failure và cancel owner INACTIVE cũng đạt, 0 skip. |
| `mvnw.cmd -B -ntp -o -pl services/enrollment clean verify` | 0 | 15/15 unit và 85/85 IT, 0 failure/error/skip. `RegistrationIT` 14/14, `ConcurrencyFailureIT` 6/6, `IdempotencyIT` 8/8, `CancellationIT` 7/7, `TermCloseIT` 9/9. PostgreSQL và RabbitMQ thật. |
| `javac` và JUnit Platform Launcher 1.11.4 trong thư mục build biệt lập | 0 | Biên dịch client và fixture mới. `StudentClientTokenReuseTest` 2/2, 0 skip. Kiểm tra thời lượng buffer, giới hạn 30 giây và phản hồi không có lifetime hợp lệ. Các JAR đang dùng trong lượt root đầu thuộc bản build trước sửa p95. |
| `mvnw.cmd -B -ntp clean verify` lần 1 | 1 | 281/282 đạt, có một failure, 0 error/skip, sau 28 phút 03 giây. Đã chạy 45 unit và 237 IT. `CoreAcceptanceIT.healthy50ConcurrentRegistrations` không đạt p95. Ca tranh ghế, CoreRecoveryIT 6/6, GatewayIT 11/11, chứng thực Keycloak, smoke, migration và restart đạt. |
| `mvnw.cmd -B -ntp -o -pl services/enrollment clean verify` sau tối ưu | 0 | 17/17 unit và 85/85 IT, 0 failure/error/skip. Hai unit mới xác minh buffer và thời lượng reuse token. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=CoreAcceptanceIT,StudentApiIT$RegistrationEndpointIT,FoundationSmokeIT' integration-test failsafe:verify` sau tối ưu | 0 | 26/26 unit, 5/5 IT, 0 failure/error/skip. CoreAcceptanceIT 2/2, FoundationSmokeIT 2/2, RegistrationEndpointIT 1/1. Healthy p95 1.533,25 ms, 50/50 201. Last seat 100 trả một 201 và 99 `SECTION_FULL`. 0 lỗi bất ngờ ở cả hai. Endpoint quan sát các lần kiểm tra eligibility dùng cùng credential đã ký và vẫn trả 503 khi Student timeout. |
| `mvnw.cmd -B -ntp clean verify` lần 2 | 0 | 284/284 PASS từ 57 report, gồm 47 unit và 237 IT. Reactor 10/10, guard `require-smoke-test-results` đạt, 0 failure/error/skip. Kết thúc 15:45:08 UTC+07:00 sau 27 phút 03 giây. `CoreAcceptanceIT` 2/2, p95 healthy 1.527,10 ms, trong ca last-seat có một 201 và 99 `SECTION_FULL`. |

| AT | Oracle core và báo cáo kiểm thử |
|---|---|
| AT-01, AT-02 | `CoreAcceptanceIT`, `RegistrationIT.success` và `lastSeat100`. Đối chiếu 201 với row ACTIVE, seat, 3 credits, pair/version, outbox, response idempotency và audit. Fixture PostgreSQL giữ khóa ghế đến khi quan sát được hai waiter. Luồng HTTP/k6 quan sát đủ 100 request đồng thời, một 201 và 99 `SECTION_FULL`. |
| AT-03, AT-04 | `RegistrationIT.creditRace`, `duplicateSection`, `duplicateCourse`, `scheduleConflict`. Từ 21 credit, hai lệnh tranh nhau và chỉ một đạt 201. Oracle cộng credit trực tiếp từ ACTIVE rows, đối chiếu counter 24, outbox và claim theo từng lệnh. |
| AT-05, AT-06, AT-07 | `IdempotencyIT.concurrentSameKey`, `lostResponseOriginal`, `differentBody409`, `studentUnavailableRetryOldResult`; `StudentClientIT.timeout503NoWrite` và `RegistrationEndpointIT`. |
| AT-08, AT-09 | `CancellationIT.successCore`, `doubleDelete`, `cancelledRetryAfterClose`, `TermCloseIT.activeCancelAfterClose`. AT-08 vẫn **PARTIAL**, phần Billing draft reconciliation **DEFERRED TO S2**. |
| AT-25, AT-112 | Gate targeted sau tối ưu ghi 50/50 phản hồi 201, 0 business rejection, 0 lỗi bất ngờ và p95 toàn hành trình 1.533,25 ms. Hai AT dùng cùng lượt tải. Tải hệ thống đầy đủ thuộc S5. |

Sau mỗi targeted gate đạt và trước root, trạng thái là `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Lượt root đầu ghi 50/50 201 ở ca healthy và p95 2.093,25 ms. Sau tối ưu credential theo scope, cả targeted và root đều đạt ngưỡng. T-042 hoàn tất sau root lần 2. `git diff --check` và `fc.exe /b .specify\memory\constitution.md specs\constitution.md` trả exit 0. [Các số đo và thông số](performance-s1.md)

## Fast-track Batch 4A — root verification PASS · 2026-12-04

Root `.\mvnw.cmd -B -ntp clean verify` trả exit 0 sau 24 phút 57 giây. Reactor 10/10 module SUCCESS và guard `require-smoke-test-results` đạt. Đối chiếu 55 báo cáo Surefire/Failsafe xác nhận **280/280 PASS** gồm 45 unit và 235 IT, trong đó 113 IT hạ tầng. Có 0 failure, 0 error và 0 skip.

`GatewayIT` 11/11, `CoreRecoveryIT` 6/6, `GatewaySecurityIT` 1/1, `FoundationSmokeIT` 2/2, `ComposeSmokeIT` 1/1 và `RestartPersistenceIT` 1/1. Root lặp lại phép đo `ALERT` với một event ở tuổi 60,220 giây, queue depth `0 → 1 → 0`, messaging `DEGRADED` với readiness `UP`, replay sau repair và khôi phục claim ở lần thử thứ hai. Các suite hồi quy T-039 `CatalogReadIT` 4/4 và `EnrollmentTermClientTest` 3/3 đạt. Hai bản Constitution trùng từng byte. Batch 4A kết thúc tại T-041.

## T-041 — PASS · 2026-12-04

`CoreRecoveryIT` khởi động Student, Catalog, Enrollment và Billing fee-policy cùng PostgreSQL, RabbitMQ và Keycloak thật. Fixture dùng Flyway theo từng DB, topology và quyền RabbitMQ từ bootstrap hiện hành. Bài kiểm thử gửi lệnh tạo, publish, prepare, open và registration qua API thật. Runbook recovery và phép đo tuổi backlog đọc từ dữ liệu outbox thuộc từng service. [Runbook core recovery](core-messaging-recovery.md)

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=CoreRecoveryIT#brokerOutageRegistration' integration-test failsafe:verify` | 1 | 26/26 unit đạt. Fixture đọc DB clock qua JDBC không chỉ định kiểu và cast `Timestamp` thành `OffsetDateTime`. Sửa fixture đọc epoch từ cùng đồng hồ PostgreSQL. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=CoreRecoveryIT#brokerOutageRegistration+readinessIndependent' integration-test failsafe:verify` trước phép đo | 1 | 26/26 unit và readiness đạt. Ca outage xác nhận đăng ký, seat, credit, idempotency và outbox đã commit trong thời gian broker dừng. Ca dừng tại `NoSuchFileException` của phép đo cảnh báo chưa có. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=CoreRecoveryIT,FoundationSmokeIT,ComposeSmokeIT,RestartPersistenceIT' verify` | 1 | 26/26 unit và 7/10 IT đạt, 0 error/skip. CoreRecoveryIT 3/6, smoke và restart Compose 4/4. Backlog báo `ALERT` ở 60,149 giây. AMQP đã báo một message sẵn sàng nhưng lần lấy mẫu tổng depth đầu tiên còn trả 0. Hai ca sau gặp lại message chưa ACK của ca đó. Fixture chờ tổng depth cập nhật với giới hạn thời gian và so byte AMQP với JSON canonical từ archive. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=CoreRecoveryIT' verify` | 1 | 26/26 unit và CoreRecoveryIT 2/6 đạt, 0 skip. Outage và archive replay đạt, depth `0 → 1 → 0` và `ALERT` ở 60,130 giây. Lệnh `await_startup` trả exit 69 ngay sau restart container. Ba ca còn lại gặp broker chưa sẵn sàng qua endpoint trước restart. Fixture chuyển sang chờ xác nhận node và queue durable sẵn sàng rồi đọc mapping cổng hiện tại. |
| Cùng lệnh sau sửa fixture restart | 0 | 26/26 unit và CoreRecoveryIT 6/6 đạt, 0 failure/error/skip. Guard `require-smoke-test-results` đạt trong 5 phút 45 giây. Docker thực tế cấp lại cổng RabbitMQ, fixture dùng mapping mới và giữ dữ liệu trong chính container đã restart. |

| AT | Hành vi quan sát được |
|---|---|
| AT-12, AT-114 phần core | HTTP 201 trong lúc RabbitMQ dừng. Registration ACTIVE, một seat, ba credit, kết quả idempotency và outbox tồn tại trong PostgreSQL. Replay cùng key trả body gốc. Sau phục hồi broker, publisher ghi PUBLISHED cho cùng ID và payload. |
| AT-13 phần core, AT-156 | Publisher chết sau khi broker nhận message và trước khi ghi PUBLISHED. Lượt khởi động mới thu hồi lease hết hạn, ghi PUBLISHED sau tổng cộng hai lần claim, và RabbitMQ giao hai bản có cùng ID, payload canonical và hash. Một registration và một seat vẫn tồn tại. |
| AT-76, AT-110 | Broker restart thực tế giữ message durable, kể cả khi Docker cấp lại host port. `RestartPersistenceIT` 1/1 kiểm tra Compose stop/up giữ dòng PostgreSQL và message RabbitMQ trên cùng volume. |
| AT-148, AT-149 | Fixture chặn claim sau lần validate topology rồi gỡ binding Enrollment. Outbox ghi PUBLISHED vì đích còn lại nhận được. Sau repair và replay, Enrollment ghi inbox và snapshot đúng version/hash. Hai lượt replay lặp giữ đúng một receipt APPLIED và cùng phiên bản vật lý của hàng projection. |
| AT-157 | Khi broker dừng, outbox health `DEGRADED`, Enrollment readiness `UP` và API availability trả 200. Outbox health trở về `UP` sau khi broker phục hồi. |

Phép đo theo SDD §§28.3–28.4 quan sát một event chưa publish ở tuổi 60,097 giây với `ALERT`, rồi trở về `OK` sau khi publish. Tổng depth `sdu.integration.events.v1` là 0 trước publish, 1 sau enqueue và 0 sau manual ACK từ RabbitMQ thật. Billing fee-policy được configure và freeze qua API trong luồng prepare. Các assertion Billing invoice và ESB downstream thuộc sprint sau. Môi trường Windows, Java 21.0.9, Maven 3.9.11, Docker 29.9.3, Compose 5.7.1, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0.

Sau targeted gate, T-041 có trạng thái `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Root verification của Batch 4A ở trên hoàn tất gate còn lại.

## T-040 — PASS · 2026-12-04

Batch 4A bắt đầu tại `8bd0814` với working tree sạch, T-001–T-039 đã tick và root Batch 3B gần nhất 263/263 PASS. Hai bản Constitution trùng từng byte. Đối chiếu header progress T-039 trên GET nội bộ với SDD §17.6, ADR phê duyệt và hai Enrollment OpenAPI xác nhận cùng tên header, scope `enrollment.term.read`, JSON `Lifecycle` và cách đếm projection khớp manifest. ADR, plan và tasks ghi phạm vi Batch 4A/4B theo phê duyệt ngày 2026-12-04. Cả 43 dòng task và acceptance criteria trùng baseline ở thời điểm đồng bộ.

Diff T-040 gồm Gateway allowlist dùng chung cho routing và phân quyền, cấu hình upstream Compose, `GatewayIT` và fixture chạy bốn service với DB sở hữu riêng. Đối chiếu 19 bộ method, path và owner với OpenAPI S1. Route fee-policy thuộc Billing và availability thuộc Enrollment được đăng ký trước route Catalog. JWT gốc đi tới owner để kiểm tra audience và phân quyền tại service. Gateway loại `X-Student-Id` trước khi chuyển tiếp. Lệnh mutation có response timeout 7 giây và Reactor Netty tắt tự động retry.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=GatewayIT' integration-test failsafe:verify` trước sửa | 1 | 26 unit đạt. GatewayIT 3/9 đạt, 5 failure và 1 error do request S1 nhận 404 từ Gateway thay vì phản hồi có hợp đồng của owner. |
| `mvnw.cmd -B -ntp -o -pl apps/gateway clean verify` | 0 | 1/1 unit đạt, báo cáo bắt buộc của module đạt. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=GatewayIT,GatewaySecurityIT,FoundationSmokeIT,ComposeSmokeIT' integration-test failsafe:verify` sau sửa | 0 | 26/26 unit và 13/13 IT đạt, gồm GatewayIT 9/9, GatewaySecurityIT 1/1, FoundationSmokeIT 2/2 và ComposeSmokeIT 1/1. `docker compose -f infra/compose/compose.yaml config --quiet` chạy trong fixture trước khi khởi động. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure clean verify` | 1 | 26/26 unit và 96/97 IT đạt. GatewayIT lỗi ở setup do lớp kiểm thử và fixture lệch phiên bản sau khi fixture được sửa trong lúc lượt chạy còn mở. Không có skip. |
| JUnit Launcher chạy GatewayIT từ thư mục biên dịch riêng | 1 | Lần đầu dừng trước test vì chọn Launcher 1.12.1 thay vì 1.11.4 theo Engine của Maven. |
| Chẩn đoán lại với Launcher 1.11.4 | 1 | 10/11 IT đạt, không skip. Ca expiry nhận 403 trước hạn vì `azp` của client kiểm thử khác `sdu-web`. |
| Chẩn đoán lại với client `sdu-web` và TTL 30 giây trong realm kiểm thử | 0 | 11/11 IT đạt, không skip. Cùng token nhận 200 trước hạn và 401 sau hạn. Ba ngưỡng rate limit và actor audit Billing đều đạt. |
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure '-Dit.test=GatewayIT' verify` | 0 | 26/26 unit và GatewayIT 11/11 đạt. Guard `require-smoke-test-results` xác nhận đủ báo cáo đã chạy trong Batch 4A. Không có failure, error hoặc skip trong các report hiệu lực. |
| `docker compose --env-file infra/images.lock.env --env-file <fixture-env> --profile s1 -f infra/compose/compose.yaml config --quiet` | 0 | Xác thực cấu hình với `SDU_GATEWAY_PROFILES=foundation,s1` và bốn origin nội bộ. |

Để bật route S1 qua Compose, cấu hình `SDU_GATEWAY_PROFILES=foundation,s1` và truyền bốn origin nội bộ qua `SDU_GATEWAY_STUDENT_BASE_URL`, `SDU_GATEWAY_CATALOG_BASE_URL`, `SDU_GATEWAY_ENROLLMENT_BASE_URL` và `SDU_GATEWAY_BILLING_BASE_URL`. Các lượt smoke dùng profile foundation. GatewayIT nạp route S1 và chuyển request đến bốn tiến trình service thật.

AT-23 bao gồm sai role 403 và token hết hạn 401. AT-98 dùng JWT ký thật sai audience. AT-99 kiểm tra Gateway từ chối `/internal` và Enrollment kiểm tra scope của service token độc lập. AT-100 kiểm tra body chứa `studentId` trả 400, header giả không đổi Student profile hoặc actor audit. AT-109 kiểm tra log không chứa bearer token, cookie, password hoặc Moodle token của fixture. AT-145 kiểm tra 65.537 byte trả 413, 65.536 byte đi đến validation của owner và request chunked bị chặn theo GatewaySecurityIT. CORS và ba hạn mức 10/30/120 theo principal đều đạt.

Sau targeted gate, T-040 có trạng thái `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Root verification của Batch 4A ở trên hoàn tất gate còn lại.

Môi trường Windows, Java 21.0.9, Maven Wrapper 3.9.11, Docker 29.9.3, Compose 5.7.1, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Kiểm thử dùng hạ tầng thật với cấu hình khóa phiên bản trong repo.

## Batch 3B — focused pre-commit review · 2026-12-04

- **T-039 manifest progress.** SDD, quyết định của Project Owner, plan và cả hai Enrollment OpenAPI cùng giới hạn phần mở rộng vào header của GET nội bộ hiện có. JSON Lifecycle, scope đọc, POST open/close và event consumer giữ nguyên. Enrollment đọc lifecycle, `expected_section_count` và số mục khớp term/section/version/hash trong một câu SELECT. Khóa chính của manifest và projection ngăn nhân đôi kết quả. Ingest kiểm tra hash chuẩn hóa và ghi snapshot, slots, ledger trong cùng giao dịch. Đọc progress không ghi dữ liệu. Version chỉ tăng khi có chuyển lifecycle, kể cả snapshot cuối làm kỳ chuyển sang READY.
- **Lỗi timestamp.** Parser GET cũ chấp nhận `2026-12-04T24:00:00Z` và chuẩn hóa sang ngày kế tiếp. Parser riêng của header kiểm tra thời gian hợp lệ và ánh xạ lỗi sang 503 DEPENDENCY_UNAVAILABLE. Parser JSON dùng bởi POST được giữ nguyên. Kiểm tra header đơn lẻ, giới hạn số đếm, header lỗi tùy chọn và timeout dependency đã được đối chiếu với contract.
- **PrepareWorkerIT.** Log root cũ chứng minh tiến trình Catalog lỗi bind cổng 56834 trước khi chạy assertion nghiệp vụ. Fixture lấy port động bằng socket tạm, đóng socket rồi mới chạy tiến trình con. Không xác định được bên chiếm cổng và không có bằng chứng về tiến trình mồ côi gây lỗi này. Launcher mới cho hệ điều hành cấp cổng khi Netty của tiến trình con bind `server.port=0`, đọc cổng đã bind từ log riêng và giữ kiểm tra liveness. Failed startup cũng đi qua cleanup tiến trình. Luồng teardown worker, Catalog, Billing, PostgreSQL và Compose giữ nguyên. Việc chọn cổng cho HTTPS của FoundationCompose là đường chạy riêng và không phải lần bind lỗi trên.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -o -pl services/catalog '-Dtest=EnrollmentTermClientTest' test` trước sửa parser | 1 | 2/3 đạt. Ca giờ 24 tái hiện lỗi. |
| Cùng lệnh sau sửa parser | 0 | 3/3 đạt. Bao phủ timestamp hợp lệ, giờ 24, thiếu và lặp header. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=PrepareWorkerIT,FoundationSmokeIT' clean verify` | 1 | PrepareWorkerIT 6/6, FoundationSmokeIT 2/2 và 26 unit đạt, không failure/error/skip. Guard thiếu báo cáo các suite ngoài bộ lọc sau clean. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 263/263 PASS gồm 45 unit và 218 IT, đối chiếu 53 báo cáo. Reactor 10/10 và required smoke report gate PASS. Có 0 failure, 0 error và 0 skip. Kết thúc lúc 01:12:57 UTC+07:00 sau 18 phút 12 giây. |

**Commit readiness GO cho cả hai vấn đề.** Root gồm EnrollmentTermClientTest 3/3, CatalogReadIT 4/4 và PrepareWorkerIT 6/6. `git diff --check` đạt. Hai sửa đổi của review không đổi contract hoặc assertion nghiệp vụ.

## Fast-track Batch 3B — root verification PASS · 2026-12-04

Lượt `mvnw.cmd -B -ntp clean verify` đầu tiên trả exit 1 sau 18 phút 23 giây. `PrepareWorkerIT.explicitFailedRetryRetainsOrigin` gặp `PortInUseException` và `BindException` trên cổng 56834 khi fixture khởi động Catalog. Fixture trả cổng lại cho hệ điều hành trước khi tiến trình Java bind. Khi kiểm tra sau lỗi, cổng không còn bị chiếm. Lượt này ghi nhận 259/260 PASS, một failure và không có error/skip.

Lượt chạy lại nguyên lệnh với cùng source, test oracle và quality gate trả exit 0, reactor 10/10 SUCCESS, required smoke report gate PASS. Kết thúc lúc 00:42:42 UTC+07:00 sau 17 phút 52 giây. Đối chiếu 52 báo cáo Surefire/Failsafe xác nhận **260/260 PASS** gồm 42 unit và 218 IT, trong đó 96 IT hạ tầng. Có 0 failure, 0 error và 0 skip. `ConcurrencyFailureIT` 6/6, `CatalogReadIT` 4/4, `FoundationSmokeIT` 2/2 và `PrepareWorkerIT` 6/6. Hai bản Constitution trùng từng byte. `git diff --check` exit 0.

## T-039 — PASS · 2026-12-04

Diff gồm Catalog read controller, query phân trang, quyền đọc và client Enrollment scope `enrollment.term.read`. GET lifecycle Enrollment trả số mục manifest dự kiến và số snapshot khớp từ cùng một ảnh chụp SQL. [Quyết định T-039](../adr/sdd-v2.0-corrections.md#enrollment-registration-progress-for-catalog-t-039) ghi phần mở rộng header trong cả hai OpenAPI Enrollment. Layout JSON Lifecycle vẫn dùng chung với open/close. Fixture `TermOpenIT.CatalogReadIT` chạy qua HTTP với Catalog, Enrollment, Keycloak, PostgreSQL và RabbitMQ thật.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=TermOpenIT$CatalogReadIT' verify` trước triển khai | 1 | Output incremental thiếu lớp fixture FoundationCompose. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=TermOpenIT$CatalogReadIT' clean verify` trước triển khai | 1 | 26 unit đạt. Cả 4 ca mới trả 403 ở baseline chưa có read routes. |
| `mvnw.cmd -B -ntp -pl services/catalog,services/enrollment clean verify` | 0 | Catalog 25/25 IT. Enrollment 100/100 gồm 15 unit và 85 IT. Không failure/error/skip. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=TermOpenIT,FoundationSmokeIT' clean verify` | 1 | 26 unit và 19/19 IT đạt, gồm CatalogReadIT 4/4 và FoundationSmokeIT 2/2. Gate hạ tầng sau clean yêu cầu toàn bộ báo cáo IT. Root verification cuối batch chạy gate đầy đủ. |

`studentCannotSeeDraft` kiểm tra đúng role, 404 cho term draft từ Student, section DRAFT cho Academic Admin và chỉ section đã publish trong kỳ PREPARED cho Student. `paginationStable` kiểm tra UUID ASC, tổng số qua các trang kể cả ngoài khoảng và biên page/size. `statusReflectsEnrollment` kiểm tra scope đọc, số nhận 0 → 1 với cùng version PREPARING, TERM_NOT_READY khi quá hạn, trạng thái OPEN/CLOSED cùng closureId phía Enrollment trước khi chiếu sự kiện, và trạng thái section sau chiếu. `dependencyFailure503` giữ khóa trên DB Enrollment để tạo timeout thật và xác nhận 503 DEPENDENCY_UNAVAILABLE, sau đó đọc lại READY khi dependency phục hồi. T-039 dùng bốn acceptance criteria trong tasks.md, không có AT ID riêng.

Root verification của Batch 3B ở trên bao phủ T-039 và hoàn tất quality gate hạ tầng. Môi trường Windows, Java 21.0.9, Maven 3.9.11, Docker 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0.

## T-038 — PASS · 2026-12-04

Diff gồm executor POST đăng ký, cấu hình JDBC Enrollment, repository idempotency, kiểm tra freshness và `EnrollmentInboxIT.RegistrationIT.ConcurrencyFailureIT`. JDBC cập nhật lock timeout tối đa 1 giây và statement timeout tối đa 3 giây theo ngân sách đơn điệu 5 giây trước mỗi statement và trước commit. Chỉ SQLSTATE 55P03, 40P01 và 40001 được thử lại tối đa một lần sau khi giao dịch lỗi đã kết thúc và bằng chứng eligibility còn hiệu lực. Claim timeout trả 409 REQUEST_IN_PROGRESS. Statement timeout và xung đột hết lượt trả 503 CONCURRENT_UPDATE_RETRY. Giữ thứ tự khóa hiện có. Student chỉ được gọi trong preflight ngoài write transaction.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -o -pl services/enrollment '-Dit.test=EnrollmentInboxIT$RegistrationIT$ConcurrencyFailureIT' clean verify` trước triển khai | 1 | 15 unit đạt. 1/5 IT đạt, 3 failure và 1 error xác nhận thiếu retry, TTL trước retry và metrics. |
| Cùng lệnh sau triển khai | 0 | 15 unit và 5/5 IT đạt, 0 failure/error/skip. |
| `mvnw.cmd -B -ntp -pl services/enrollment clean verify` | 0 | 15 unit và 85 IT đạt, gồm 6/6 ConcurrencyFailureIT. Không failure/error/skip. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=FoundationSmokeIT clean verify` | 1 | 26 unit và 2/2 smoke đạt. Quality gate yêu cầu báo cáo mọi suite IT, bắt đầu từ CatalogAdminIT. Chạy lại toàn bộ module hạ tầng. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure clean verify` | 0 | 118/118 gồm 26 unit và 92 IT, 0 failure/error/skip. Gate đầy đủ báo cáo đạt trong 15 phút 07 giây. |

AT-46 dùng PostgreSQL 16.11 và RabbitMQ 4.1.4 thật qua Testcontainers trên Windows, Java 21.0.9, Maven 3.9.11, Docker 29.9.3. Deadlock xảy ra khi ghi outbox sau các thay đổi domain. Lần đầu rollback registration, counters và claim. Lần sau commit đúng một registration, outbox, response idempotency và audit. Metric `sdu.enrollment.database.deadlocks` tăng 1. Khóa seat ledger gây hai lần timeout trong ngân sách, metric `sdu.enrollment.database.lock.timeouts` tăng 2. Eligibility hết hạn và claim wait timeout chỉ ghi nhận một lock timeout mỗi ca. Ca statement timeout kiểm tra giới hạn 3 giây và giới hạn thấp hơn khi hai câu SQL dùng chung phần còn lại của deadline.

AT-124 dùng nguồn eligibility điều khiển từ fixture, chuyển sang INACTIVE sau quyết định và trước commit trên PostgreSQL. Lệnh giữ nguyên snapshot đã nhận, gọi nguồn đúng một lần ngoài giao dịch và commit 201.

T-038 đạt targeted gate ngày 2026-12-03 với trạng thái `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Root verification chung của Batch 3B ở trên bao phủ T-038 và hoàn tất gate còn lại.

## Fast-track Batch 3A — root verification PASS · 2026-12-03

Project Owner chạy `.\mvnw.cmd -B -ntp clean verify` từ root. Maven exit 0, reactor 10/10 SUCCESS và required smoke report gate PASS. Lượt chạy mất 17 phút 44 giây và kết thúc lúc 18:33:02 UTC+07:00.

Đối chiếu 50 báo cáo Surefire/Failsafe mới nhất xác nhận **250/250 PASS** gồm 42 unit và 208 IT, trong đó 92 IT thuộc module hạ tầng. Có 0 failure, 0 error và 0 skip. `EnrollmentReadIT` 6/6, `IntegrityIT` 8/8, `StudentApiIT.RegistrationEndpointIT` 1/1, `TermOpenIT.TermCloseEndpointIT` 3/3 và `FoundationSmokeIT` 2/2. File source/test thay đổi gần nhất có thời điểm ghi 17:47:52 UTC+07:00, trước lượt root. Constitution mirror trùng từng byte và `git diff --check` exit 0.

## T-037 — PASS · 2026-12-03

`CounterIntegrityChecker` dùng scheduler mặc định 30 giây và actor cấu hình cục bộ. Với mỗi kỳ READY/OPEN, transaction READ COMMITTED lấy khóa kỳ FOR UPDATE trước khi `EnrollmentIntegrityRepository` so sánh ledger và credits với các đăng ký ACTIVE. Block và audit commit cùng nhau. Evidence đầu tiên được giữ khi quét lại. Metric `sdu.enrollment.integrity.discrepancies` tăng sau commit theo số block mới. Cảnh báo vận hành dùng term ID và correlation ID. Guard POST, DELETE và đóng kỳ sử dụng các block theo scope đã có. Diff cho T-037 gồm hai lớp này, hàm audit dùng lại từ `TermOpenRepository` và `EnrollmentInboxIT.IntegrityIT`.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp -o -pl services/enrollment clean test-compile` | 1 | Ca đỏ thiếu `CounterIntegrityChecker` và `EnrollmentIntegrityRepository`. |
| `.\mvnw.cmd -B -ntp -pl services/enrollment clean verify` | 0 | 94/94 gồm 15 unit và 79 IT. `IntegrityIT` 8/8, không failure/error/skip. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=FoundationSmokeIT verify` | 0 | 26/26 unit và 2/2 Foundation smoke, gate báo cáo hạ tầng đạt. |

AT-150 trên Windows, Java 21, PostgreSQL 16.11 và RabbitMQ 4.1.4 thật qua Testcontainers. Fixture chỉ tiêm lỗi qua kết nối migration bảo trì. Kiểm tra phạm vi block theo section và student-term, POST/DELETE bị ảnh hưởng trả 503, yêu cầu ngoài scope và replay hợp lệ vẫn thành công, đóng kỳ bị chặn, giám sát đợi giao dịch giữ khóa chia sẻ, không tự sửa số đếm và không ghi đè evidence. Kiểm thử scheduler thực sự chạy, nhận đúng actor và reason, và lỗi audit rollback cả block, giữ metric không đổi. Root verification của Batch 3A đã PASS theo báo cáo ở trên.

## T-036 — PASS · 2026-12-03

`EnrollmentReadController`, `EnrollmentReads`, `EnrollmentReadRepository`, `TermOpenRepository` và `EnrollmentSecurity` phục vụ các GET đã có trong OpenAPI. SQL lọc student đã xác thực trước khi đếm và phân trang. Snapshot dùng các hàng ACTIVE bất biến theo NV-14/24, sắp theo UUID và tiếp tục sau registrationId trong cursor gắn closureId. Availability chỉ đọc ledger. ADR Fast-track, plan và tasks ghi ranh giới Batch 3A/3B theo chỉ thị của Project Owner.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp -o -pl services/enrollment clean test-compile` | 1 | Ca đỏ thiếu `EnrollmentReads` và `EnrollmentReadRepository`. |
| `.\mvnw.cmd -B -ntp -pl services/enrollment clean verify` | 0 | 86/86, gồm 15 unit và 71 IT. `EnrollmentReadIT` 6/6, không failure/error/skip. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure clean verify` | 1 | 26 unit đạt, 91/92 IT đạt. Ca HTTP dùng nhầm fixture cố ý thiếu ánh xạ Student, nhận 404 đúng hợp đồng. Đổi sang tài khoản có ánh xạ để kiểm tra owner filter và giữ một assertion 404 riêng cho fixture thiếu ánh xạ. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=StudentApiIT,FoundationSmokeIT verify` | 1 | Target cũ làm `StudentApiIT` lỗi nạp lớp `FoundationCompose`. Chạy lại clean để Maven biên dịch toàn bộ test classes. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dfailsafe.runOrder=reversealphabetical clean verify` | 0 | 118/118 gồm 26 unit và 92 IT, không failure/error/skip. Gate báo cáo đạt. `StudentApiIT.RegistrationEndpointIT` 1/1, `TermOpenIT.TermCloseEndpointIT` 3/3 và `FoundationSmokeIT` 2/2. |
| `.\mvnw.cmd -B -ntp -pl services/enrollment '-Dit.test=EnrollmentInboxIT$EnrollmentReadIT' clean verify` | 1 | Ca đỏ xác nhận cursor cũ chưa mã hóa đối tượng JSON canonical trong plan. |
| `.\mvnw.cmd -B -ntp -pl services/enrollment clean verify` sau sửa cursor | 0 | 86/86, `EnrollmentReadIT` 6/6, kiểm tra cả cấu trúc canonical `{closureId,lastRegistrationId}`. Không failure/error/skip. |

Windows, Java 21, Maven Wrapper, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0 thật. AT-22 kiểm tra owner filter trước pagination và tổng số bản ghi riêng của chủ sở hữu. AT-129 kiểm tra cursor khác closure, malformed cursor, closure mismatch, giới hạn 100, count và canonical digest qua các trang kể cả snapshot rỗng. Hai nhóm HTTP xác minh JWT/scope và phản hồi theo hợp đồng. Root verification của Batch 3A đã PASS theo báo cáo ở trên.

## Fast-track Batch 2 — root verification PASS · 2026-12-03

`.\mvnw.cmd -B -ntp clean verify` tại root trả exit 0, reactor 10/10 thành công trong 17 phút 22 giây. Đối chiếu 48 báo cáo Surefire/Failsafe xác nhận **236/236 PASS** gồm 42 unit và 194 IT, 0 failure, 0 error, 0 skip. Gate báo cáo hạ tầng, kiểm tra hợp đồng, Constitution mirror, Compose config/smoke và Foundation smoke trên PostgreSQL/RabbitMQ thật đều đạt.

Root xác minh đồng thời T-034 và T-035. `CancellationIT` 7/7 và `StudentApiIT.RegistrationEndpointIT` 1/1. `TermCloseIT` 9/9 và `TermOpenIT.TermCloseEndpointIT` 3/3. Fixture của nhóm mở kỳ giữ clock/lock test độc lập với scheduler, còn ca recovery dừng và khởi động lại tiến trình Enrollment có scheduler trên cùng DB. Hai task chuyển từ `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING` sang PASS sau lượt root này. AT-08 phần Billing thuộc S2.

## T-035 — PASS · 2026-12-03

Enrollment cập nhật `TermCloseService`, `TermClosingScheduler`, `TermOpenService`, `TermOpenRepository`, `TermOpenedOutbox`, `TermOpenController` và `EnrollmentSecurity`. Catalog cập nhật `EnrollmentTermClient`, `CatalogOpenTerm`, `CatalogFailure`, `CatalogTermOpenController` và `CatalogSecurity`. Test nằm trong `EnrollmentInboxIT.TermCloseIT`, `TermOpenWindowTest` và `TermOpenIT.TermCloseEndpointIT`.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp -o -pl services/enrollment clean test-compile` trước implementation | 1 | Ca đỏ thiếu `TermCloseService`. |
| `.\mvnw.cmd -B -ntp -pl services/enrollment,services/catalog clean verify` | 0 | Enrollment 80/80 PASS, gồm 15 unit và 65 IT, `TermCloseIT` 9/9. Catalog 25/25 IT PASS. |
| `.\mvnw.cmd -B -ntp -o -pl tests/infrastructure clean test-compile` | 0 | Fixture endpoint và restart biên dịch. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=TermOpenIT integration-test failsafe:verify` | 0 | 26/26 unit và 13/13 IT PASS. `TermCloseEndpointIT` 3/3, gồm proxy/audit/correlation, audit fault rollback và restart scheduler thật. Gate báo cáo hạ tầng toàn phần thuộc root verification. |

AT-09, AT-34–37, AT-40 và AT-121–123 đạt targeted gate. Close khóa term độc quyền, đọc DB clock sau khóa, chờ các giao dịch đã admitted, lọc ACTIVE và tính hash canonical theo registrationId. Closure ID, version, count, hash, event và mandatory audit commit cùng transaction. Concurrent close trả lại cùng closure. Catalog và Enrollment dùng hai actor đã xác minh với cùng correlationId, scheduler dùng cấu hình tin cậy và quét lại kỳ đến hạn khi restart.

Windows, Java 21.0.9, Maven Wrapper 3.9.11, Docker Desktop Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Lượt build đầu bắt lỗi tham chiếu thư viện JCS vốn chỉ có trong module test hạ tầng. Lượt xanh dùng Jackson hiện có để ghi các trường snapshot theo thứ tự RFC 8785 và băm UTF-8 tuần tự, giữ nguyên dependency. Không có lỗi hoặc skip trong các lượt xanh.

## T-034 — PASS · 2026-12-03

Baseline `78c5c96`, working tree sạch. Enrollment cập nhật `RegistrationController`, `EnrollmentSecurity`, `StudentClient`, `RegistrationCancellation`, `RegistrationCommand`, `RegistrationRepository` và `EnrollmentCreatedOutbox`. Test nằm trong `EnrollmentInboxIT.CancellationIT` và `StudentApiIT.RegistrationEndpointIT`.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp -o -pl services/enrollment clean test-compile` trước implementation | 1 | Ca đỏ thiếu `RegistrationCancellation`. |
| `.\mvnw.cmd -B -ntp -pl services/enrollment clean verify` | 0 | 70/70 PASS, gồm 14 unit và 56 IT. `CancellationIT` 7/7, 0 fail, error hoặc skip. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure clean verify` | 0 | 115/115 PASS, gồm 26 unit và 89 IT. Gate báo cáo bắt buộc đạt. DELETE qua HTTP xác minh Student và Keycloak thật. |
| `fc.exe /b .specify\memory\constitution.md specs\constitution.md` và `git -c core.safecrlf=false diff --check` | 0 | Hai Constitution giống từng byte, diff đạt. |

AT-08 phần core, AT-31/32, AT-44 và AT-125/126 đạt targeted gate. AT-08 phần Billing thuộc S2. Test xác minh ownership trước khóa, thứ tự khóa và đọc lại state, CANCELLED version 2, giảm counters một lần, pair tombstone UNENROLLED, re-enrollment mới version 1 và pairVersion 3, audit success/rejection và rollback registration/counters/pair/outbox khi audit lỗi. DELETE lặp 204 giữ một audit mutation và một event, kể cả khi term đã CLOSED.

Windows, Java 21.0.9, Maven Wrapper 3.9.11, Docker Desktop Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Lượt đầu gặp lỗi suy luận kiểu trả về HTTP và so sánh kiểu node số của JSON đọc từ `jsonb`. Lượt xanh kiểm tra ID, status, headers và hash toàn bộ body canonical, không còn lỗi tại targeted gate.

## Fast-track Batch 1 — root verification PASS · 2026-12-03

`.\mvnw.cmd -B -ntp clean verify` tại root trả exit 0. Đối chiếu 45 báo cáo Surefire/Failsafe xác nhận **216/216 PASS**, 0 failure, 0 error, 0 skip. Gate báo cáo hạ tầng, Foundation smoke trên PostgreSQL/RabbitMQ thật và Constitution mirror đều đạt. `StudentApiIT.RegistrationEndpointIT` đạt 1/1 với Student và Keycloak thật, gồm commit thành công trả 201, audit success và rejection, rollback tại commit trả 503, replay sau khi dữ liệu hiện hành đổi trạng thái và Student không khả dụng, cùng metrics accepted/rejected từ endpoint. `git diff --check` đạt. Root run này xác minh T-032 và T-033. T-034 giữ ô mở.

## T-033 — PASS · 2026-12-03

Project Owner duyệt tách thứ tự lấy khóa tại SDD §13.2 khỏi thứ tự ghi tại §13.4 và §13.6. Quyết định đã đồng bộ vào SDD, Plan và ADR. Đối chiếu V1 xác nhận `fk_pair_latest` deferred cho phép first pair được ghi trước registration, trong khi FK từ registration đến pair được kiểm tra ngay. Giữ nguyên migration và contracts.

`RegistrationController.java`, `EnrollmentSecurity.java` và `EnrollmentHttp.java` nối endpoint với T-031/T-032. `RegistrationCommand.java`, `RegistrationRepository.java`, `RegistrationDecision.java`, `RegistrationValidation.java` và `EnrollmentCreatedOutbox.java` thực thi validation sau khóa và ghi local effects theo thứ tự đã duyệt. `EnrollmentInboxIT.RegistrationIT` dùng PostgreSQL/RabbitMQ thật cho AT-01–04, 27, 45, 47, 115 ở cấp command. Ca tranh chỗ bắt đầu 100 yêu cầu cùng barrier, giới hạn kết nối fixture, xác minh 1 success và 99 SECTION_FULL. Oracle rollback xác nhận INSERT registration hoặc tăng ghế đã xảy ra trước lỗi tương ứng. Kiểm tra HTTP với Student và Keycloak thật trong `StudentApiIT.RegistrationEndpointIT` dùng `RegistrationProbeApplication.java` để đọc metrics trên loopback của fixture.

`mvnw.cmd -B -ntp -pl services/enrollment clean test-compile` red exit 1 do thiếu command/repository/outbox. `mvnw.cmd -B -ntp -pl services/enrollment clean verify` exit 0, lượt cuối **63/63** (14 unit, 49 IT, trong đó 14 ca RegistrationIT), 0 failure/error/skip. `mvnw.cmd -B -ntp -pl tests/infrastructure clean test-compile` exit 0. Gate báo cáo hạ tầng yêu cầu mọi suite nên kiểm thử HTTP thực thi trong [root verification của Batch 1](#fast-track-batch-1--root-verification-pass--2026-12-03).

## T-032 — PASS · 2026-12-03

Baseline `2851c6e`. `RegistrationIdempotency.java` và `RegistrationIdempotencyRepository.java` dùng identity năm thành phần, SHA-256 của method/path/body canonical, lookup committed trước preflight, claim READ COMMITTED có giới hạn chờ, và lưu kết quả gốc cùng local effect. Hạn lưu lấy mốc muộn hơn giữa thành công +24h và closeAt +7 ngày. Deferred completion và policy DELETE hết hạn dùng migration hiện có. `EnrollmentInboxIT.IdempotencyIT` kiểm tra AT-05, 06, 28–30 bằng transaction harness, gồm khôi phục nguyên resource, status, body và headers sau khi đổi trạng thái registration hoặc Student không khả dụng.

Windows, Java 21, Maven Wrapper, PostgreSQL 16.11 và RabbitMQ 4.1.4 qua Testcontainers. `mvnw.cmd -B -ntp -pl services/enrollment clean test-compile` red exit 1 do thiếu implementation. Lượt `clean verify` đầu exit 1 vì cột `created_at` trong SELECT của fixture chưa định danh bảng. Lượt `mvnw.cmd -B -ntp -pl services/enrollment clean verify` sau sửa đạt exit 0, **49/49** (14 unit, 35 IT, trong đó 8 ca IdempotencyIT), 0 failure/error/skip. Trạng thái lúc chuyển sang T-033 là `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Hoàn tất sau [root verification của Batch 1](#fast-track-batch-1--root-verification-pass--2026-12-03).

## Fast-track Batch 1 — dừng khi rà soát baseline · 2026-12-03

Xác minh HEAD `2851c6e`, working tree sạch trước khi ghi evidence, T-001–T-031 đã hoàn tất và hai bản Constitution giống từng byte (`fc.exe /b`, exit 0). Lượt root gần nhất 193/193 thuộc baseline. Prerequisite script xác định `specs/s0-s1` và trả exit 0.

- **T-032 — chưa bắt đầu.** Tạm dừng Batch 1 theo chỉ thị dừng khi phát hiện mâu thuẫn quy phạm. Chưa chạy `IdempotencyIT` và chưa xác minh AT-05, 06, 28–30 cho T-032.
- **T-033 — BLOCKED.** [SDD §13.2 bước 7–8](../sdd/SDD-v2.0.md#132-global-lock-order) áp dụng cho mọi registration mutation và đặt ghi counters trước ghi registration. [SDD §13.4 bước 21–23](../sdd/SDD-v2.0.md#134-registration-algorithm) đặt INSERT registration ACTIVE trước khi tăng `usedSeats` và credits. [Plan](../../specs/s0-s1/plan.md#registration-locking) mô tả thứ tự registration rồi counters. C-05 quy định first pair và deferred FK, chưa chốt thứ tự giữa registration INSERT và counter updates. Cần Project Owner duyệt thứ tự ghi cho POST registration sau khi đã lấy đủ khóa. Chưa chạy `RegistrationIT` hoặc xác minh AT-01–04, 27, 45, 47, 115 cho T-033.

Diff chỉ thêm evidence. Hai task giữ ô mở. Chưa chạy targeted gate hoặc root clean verify cho Batch 1.

## Fast-track Development — governance amendment · 2026-12-03

Project Owner phê duyệt ngày 2026-12-03 trên baseline `18f633d` với working tree sạch và T-001–T-031 đã PASS. Constitution tăng từ 2.0.0 lên 2.1.0. Amendment cập nhật `AGENTS.md` §1 và §5, hai bản Constitution, `specs/s0-s1/plan.md`, `specs/s0-s1/tasks.md` và thêm [ADR Fast-track Development](../adr/adr-fast-track-development.md).

Re-review xác nhận bốn batch đúng phạm vi đã duyệt và mỗi batch cần chỉ thị riêng. Targeted gate cho phép chuyển tiếp trong cùng batch với evidence `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. Root gate và các gate riêng vẫn bắt buộc trước khi đánh dấu hoàn tất. Điều kiện verified completion của T-043 yêu cầu root kiểm chứng T-040–T-042 trước khi bắt đầu T-043. Root riêng của T-043 kết thúc Batch 4. SDD §33 và runbook CI phù hợp với quy trình mới. Cả 43 dòng task, gồm acceptance criteria và 31 ô đã hoàn thành, giống baseline. T-032 vẫn mở. ADR-01–10, NV-01–24, AT-01–160, production code, business contracts và test oracle giữ nguyên.

| Kiểm tra | Exit | Kết quả |
|---|---:|---|
| `resolve-template.ps1 constitution-template -Json` qua PowerShell | 0 | Resolve được scaffold Constitution. Không thay đổi template. |
| Đối chiếu PowerShell với HEAD | 0 | Xác nhận 43 dòng task, 4 batch, trạng thái evidence, Constitution I–V và phạm vi chỉ gồm governance. |
| `fc.exe /b .specify\memory\constitution.md specs\constitution.md` | 0 | Hai bản Constitution giống từng byte. `ConstitutionMirrorTest` cũng PASS trong root. |
| `.\mvnw.cmd -B -ntp clean verify` | 0 | 193/193 PASS từ 42 báo cáo Surefire/Failsafe, 0 failure, 0 error, 0 skip. Foundation smoke chạy 2/2 trên PostgreSQL/RabbitMQ thật. Gate báo cáo hạ tầng đạt. |
| `git -c core.safecrlf=false diff --check` | 0 | Diff đạt kiểm tra khoảng trắng. |

Môi trường Windows, Java 21, Maven Wrapper, Docker Desktop, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Root gate này xác minh amendment. Mỗi batch S1 chờ chỉ thị thực thi riêng.

## T-031 — PASS · 2026-12-03

Baseline `cc117fd`. Chủ dự án duyệt mã lỗi và thời điểm đọc DB clock khi thiếu hàng. Quyết định được đồng bộ vào [SDD §13.4–13.5](../sdd/SDD-v2.0.md#134-registration-algorithm), [Spec](../../specs/s0-s1/spec.md#4-business-policies--edge-case-oracle), [Plan](../../specs/s0-s1/plan.md#1-constitution-check-and-correction-gate) và [ADR](../adr/sdd-v2.0-corrections.md#registration-error-precedence-t-031). Hai bản OpenAPI Enrollment hiện hành đã chứa tất cả mã lỗi được duyệt.

- DTO `RegistrationCreate.java` dùng bộ đọc JSON nghiêm ngặt của `EnrollmentHttp.java`. Payload chỉ nhận `sectionId` và key được kiểm tra cú pháp. `StudentClient.java`, `StudentClientConfiguration.java` và `RegistrationDeadline.java` lấy issuer/subject từ JWT đã xác minh, xác thực role STUDENT và dùng credential Enrollment yêu cầu hai scope Student. Các call dùng chung hạn 5 giây và eligibility tối đa 2 giây trước write transaction. Client dùng `SDU_ENROLLMENT_STUDENT_BASE_URL` và `SDU_ENROLLMENT_CLIENT_SECRET_FILE`.
- `RegistrationValidation.java` và `RegistrationDecision.java` kiểm tra TTL 5 giây bằng `clock_timestamp()` và đồng hồ đơn điệu. Nhánh thiếu hàng kiểm tra TTL trước `409 SECTION_NOT_READY` cho projection đến trước manifest hoặc `404 RESOURCE_NOT_FOUND` cho tài nguyên không xác định hay sai kỳ. Lỗi truy cập DB được truyền lên. Luồng đủ hàng sử dụng giá trị đọc sau khóa để kiểm tra TTL, OPEN, `[openAt, closeAt)`, snapshot, trùng section/course, lịch, tối đa 24 tín chỉ và sức chứa.
- `EnrollmentValidationTest.java` bao phủ AT-04, AT-41–43 và AT-100 ở cấp validator. `EnrollmentInboxIT.RegistrationValidationIT` chạy trên PostgreSQL/RabbitMQ thật, bao phủ projection đến trước manifest, kỳ không xác định, sai kỳ và TTL còn hạn hoặc hết hạn khi thiếu hàng và khi chờ khóa kỳ. `StudentApiIT.StudentClientIT` gọi Student thật với token Keycloak qua `StudentClientProbe.java`, xác minh ACTIVE, INACTIVE, role, identity không ánh xạ, body có studentId và AT-07 với bảng nghiệp vụ Enrollment không phát sinh hàng. `OpenApiContractTest.java` xác minh mã lỗi ở cả hai OpenAPI Enrollment. Kiểm thử ở cấp thành phần T-031. Khẳng định acceptance qua endpoint ghi danh và đầy đủ chuỗi khóa thuộc T-033.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl services/enrollment -Dtest=EnrollmentValidationTest test` | 1 → 0 | Red thiếu lớp triển khai; lượt green đầu đạt 10/10. |
| `mvnw.cmd -B -ntp -pl services/enrollment -Dtest=EnrollmentValidationTest '-Dit.test=EnrollmentInboxIT$RegistrationValidationIT' verify` | 1 | 10 unit đạt, một trong hai ca tích hợp thất bại do fixture gửi manifest qua handler section. Đã sửa fixture dùng route/handler readiness. |
| `mvnw.cmd -B -ntp -pl services/enrollment clean verify` | 0 | 41/41 PASS, gồm 14 unit và 27 IT. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dtest=OpenApiContractTest -Dit.test=StudentApiIT clean verify` | 1 | Lượt sau khi sửa truyền JSON cho probe trên Windows đạt 9 unit và 12 IT. Gate báo cáo dừng vì bộ lọc không chạy `ConstitutionMirrorTest`. Root chạy đầy đủ gate. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 193/193 PASS, 0 failure, 0 error, 0 skip từ 42 báo cáo XML. Gate báo cáo hạ tầng đạt. |
| `fc.exe /b .specify\memory\constitution.md specs\constitution.md` và `git -c core.safecrlf=false diff --check` | 0 | Hai bản Constitution giống từng byte. Diff đạt kiểm tra khoảng trắng. |

Môi trường Windows, Microsoft OpenJDK 21.0.9+10, Maven Wrapper với Maven 3.9.11, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0. T-032 và T-033 vẫn chờ thực thi. Không còn blocker T-031.

## T-031 — BLOCKED · 2026-12-03

Baseline `cc117fd`, working tree clean trước khi ghi evidence. Prerequisite script xác định `specs/s0-s1`, exit 0. Hai bản Constitution cùng SHA-256. T-017 và T-030 đã được đánh dấu PASS trong baseline.

- **Mã lỗi khi snapshot đến trước manifest.** [Spec §4](../../specs/s0-s1/spec.md#4-business-policies--edge-case-oracle) quy định kỳ không xác định trả `404 RESOURCE_NOT_FOUND`, đồng thời quy định section đã biết đang chờ manifest trả `409 SECTION_NOT_READY` cho registration. [SDD §13.5](../sdd/SDD-v2.0.md#135-error-priority) xếp missing resource trước lỗi snapshot. Trong [`EnrollmentInboxIT.ReadinessIT.snapshotFirst`](../../services/enrollment/src/test/java/vn/sdu/enrollment/adapters/messaging/EnrollmentInboxIT.java#L330), section được áp dụng trước manifest và `termStatus(term)` vẫn null. `TermPreparedHandler.insertManifest` chỉ tạo `enrollment_terms` khi nhận manifest. C-08 trong ADR phê duyệt mã 409 cho availability, chưa chỉ rõ ưu tiên của POST registration khi section đã biết và chưa có hàng term.
- **TTL khi thiếu hàng để khóa.** SDD §13.5 đặt eligibility failure trước missing resource. SDD §13.4 bước 3–10 và C-07 yêu cầu kiểm tra `checkedAt` với `clock_timestamp()` sau các khóa nghiệp vụ. Khi section hoặc term chưa có, không thể lấy đủ các khóa đó. Với Student trả ACTIVE nhưng `checkedAt` đã cũ, baseline chưa quy định cách lấy thời điểm quyết định để chọn giữa `503 ELIGIBILITY_EXPIRED` và lỗi resource/manifest.

Quyết định cần chủ dự án phê duyệt cho POST registration: xác định mã lỗi khi có section projection nhưng chưa có hàng term, và xác định thứ tự cùng nguồn timestamp kiểm tra TTL khi hàng bắt buộc để khóa chưa tồn tại. Giữ T-031 mở theo AGENTS.md §1. Diff chỉ thêm evidence. Chưa triển khai và chưa chạy targeted tests hoặc root `clean verify`. Chưa xác nhận AT-04, AT-07, AT-41–43 và AT-100 cho T-031.

## T-030 — PASS · 2026-12-03

Baseline `7f67af7`, giữ thay đổi T-028/T-029 trong working tree và xác minh hai bản Constitution cùng SHA-256. Enrollment thêm `EnrollmentApplication.java`, `application.yaml` và cấu hình đóng gói trong POM. `EnrollmentHttp.java`, `EnrollmentSecurity.java` và `TermOpenController.java` thực thi contract nội bộ. `TermOpenService.java`, `TermOpenRepository.java` và `TermOpenedOutbox.java` khóa term, cập nhật lifecycle, ghi audit và outbox. `ReadinessConditions.java` dùng chung điều kiện với `TermReadiness.java`.

Catalog thêm `CatalogTermOpenController.java`, `CatalogOpenTerm.java`, `TermOpenConfiguration.java` và `EnrollmentTermClient.java` để proxy qua REST bằng service credential ngoài giao dịch DB. `CatalogSecurity.java` và `CatalogFailure.java` nối role và mã lỗi. `InboxConfiguration.java`, `TermLifecycleProjection.java` và `CatalogRepository.java` xử lý projection READY/OPEN/CLOSED theo version. Bổ sung `TermOpenWindowTest.java` và `TermOpenIT.java`. Sử dụng các bảng và contract hiện có.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=TermOpenIT' clean test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` (red) | 1 | Baseline thiếu executable Enrollment cho endpoint lifecycle. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure '-Dit.test=TermOpenIT' clean test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 10/10 PASS với PostgreSQL, RabbitMQ và Keycloak thật. Cả hai ứng dụng chạy qua HTTP. |
| `.\mvnw.cmd -B -ntp -pl services/catalog,services/enrollment clean verify` | 0 | 51/51 PASS, gồm 2 ca biên thời gian và 49 integration test module. |
| `.\mvnw.cmd -B -ntp clean verify` | 0 | 172/172 PASS, 0 failure, 0 error, 0 skip, đối chiếu 39 báo cáo Surefire/Failsafe. |
| `git -c core.safecrlf=false diff --check` | 0 | Kiểm tra khoảng trắng của diff đạt. |

Kiểm tra đúng `[openAt, closeAt)` đến microsecond và xác minh `clock_timestamp()` sau khi request chờ khóa term qua mốc mở. AT-38 bao phủ PREPARING, thiếu ledger khi kiểm tra lại READY và integrity block `503`. AT-40 bao phủ nhánh open đồng thời và retry, luôn một transition và một `TermRegistrationOpened.v1`. AT-140 xác minh Catalog giữ CLOSED khi broker giao OPEN version cũ. Assertion đăng ký học phần của AT-33 thuộc T-033. Token Keycloak thật xác minh Catalog scope, role quản trị và việc bỏ qua actor header. Hai audit có actor khác nhau từ JWT và cùng correlation ID. PostgreSQL khóa bảng audit để gây lỗi insert, xác minh lifecycle và outbox rollback cùng nhau trước lần mở lại thành công.

Lượt tích hợp đầu trả `503` với SQLSTATE `22023`. Enrollment khởi tạo JVM ở UTC theo cấu hình các service hiện có và lượt sau đạt. Proxy Catalog dùng `SDU_CATALOG_ENROLLMENT_BASE_URL` và `SDU_CATALOG_CLIENT_SECRET_FILE`. Listener Catalog dùng `SDU_CATALOG_INBOX_ENABLED=true` cùng cấu hình RabbitMQ hiện có. Môi trường Windows, OpenJDK 21.0.9 và Maven Wrapper 3.9.11 trên ổ D, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Không còn blocker T-030.

## T-029 — PASS · 2026-12-03

Baseline `7f67af7` với thay đổi T-028 còn trong working tree và hai bản Constitution cùng SHA-256. Thêm `TermPreparedHandler.java` và `TermReadiness.java`. Mở rộng `SectionPublishedHandler.java`, `InboxConfiguration.java`, `InboxHandler.java` và `InboxProcessor.java` để cả hai handler dùng khóa term C-03 và cùng đánh giá READY. Giữ cấu hình `SDU_ENROLLMENT_INBOX_ENABLED=true` và kiểm tra đủ handler khi khởi động listener manual ACK. Thêm `EnrollmentInboxIT.ReadinessIT` dùng PostgreSQL và RabbitMQ Testcontainers. Mọi đọc/ghi nghiệp vụ của Enrollment dùng `enrollment_db` với migration hiện có.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp -pl services/enrollment '-Dit.test=EnrollmentInboxIT' clean verify` (red) | 1 | Oracle chưa biên dịch vì baseline thiếu `termPreparedHandler`. |
| `.\mvnw.cmd -B -ntp -pl services/enrollment '-Dit.test=EnrollmentInboxIT' clean verify` | 0 | 24/24 PASS, 0 failure, 0 error, 0 skip. Gồm 14 ca T-029 và 10 ca Enrollment Inbox hiện có. |
| `.\mvnw.cmd -B -ntp clean verify` | 0 | 160/160 PASS, 0 failure, 0 error, 0 skip, đối chiếu 37 báo cáo Surefire/Failsafe. Ca thiếu ledger đã được cô lập với lịch học đầy đủ trong lượt root. |
| `git -c core.safecrlf=false diff --check` | 0 | Kiểm tra khoảng trắng của diff đạt. |

AT-117/118 xác minh cả hai thứ tự nhận manifest và snapshot, gồm ca đồng thời chờ advisory lock trước khi term có row. Các ca AT-38 của T-029 xác minh thiếu snapshot hoặc ledger giữ PREPARING và đánh giá lại khi snapshot cuối đến. Kiểm tra HTTP open thuộc T-030. AT-132 xác minh event thiếu bằng chứng phí FROZEN bị quarantine và term chỉ sẵn sàng sau khi nhận manifest hợp lệ. Ngoài ra xác minh sai hash/window, ID section lặp, version/hash lệch, snapshot ngoài manifest ở cả hai thứ tự, tham chiếu lỗi từ receipt gốc và integrity block chặn snapshot hợp lệ đang chờ khóa. Duplicate và stale giữ nguyên manifest. READY tăng lifecycle version một lần và tạo đúng một `TermRegistrationReady.v1` trong cùng giao dịch với Inbox. Kiểm tra schema, hash, correlation/causation của event hoàn tất READY, và rollback cả Inbox, manifest, lifecycle khi outbox insert thất bại trước broker redelivery.

Môi trường Windows, OpenJDK 21.0.9 và Maven Wrapper 3.9.11 trên ổ D, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Không còn blocker T-029.

## T-028 — PASS · 2026-12-03

Baseline `7f67af7`, working tree sạch, hai bản Constitution cùng SHA-256. Thêm `SectionPublishedHandler.java` trong Enrollment và đăng ký bean qua `InboxConfiguration.java`. `InboxProcessor.java`, `InboxHandler.java` và `InboxEventValidator.java` dùng lại khóa và fingerprint T-027 để xác thực snapshot, chặn xử lý khi thiếu handler và lưu quarantine cùng integrity block sau rollback. `EnrollmentInboxIT.java` kiểm thử qua queue thật với cấu hình image lock từ `services/enrollment/pom.xml`. Handler chỉ dùng `enrollment_db` và các bảng hiện có.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp -pl services/enrollment -Dit.test=EnrollmentInboxIT clean verify` (red) | 1 | Baseline thiếu bean handler, nên oracle mới chưa biên dịch. |
| `.\mvnw.cmd -B -ntp -pl services/enrollment -Dit.test=EnrollmentInboxIT clean verify` | 0 | 10/10 PASS, 0 failure, 0 error, 0 skip. Gồm 8 ca T-028 và 2 ca Enrollment Inbox hiện có. |
| `.\mvnw.cmd -B -ntp clean verify` | 0 | 146/146 PASS, 0 failure, 0 error, 0 skip, đối chiếu 36 báo cáo Surefire/Failsafe. |
| `git -c core.safecrlf=false diff --check` | 0 | Kiểm tra khoảng trắng của diff đạt. |

`EnrollmentInboxIT.beforeManifest`, `duplicateDoesNotResetSeats`, `wrongHashQuarantine` và `immutableConflict` thực thi các oracle SnapshotIT của T-028. AT-118 xác minh snapshot đến trước manifest, đúng JCS/SHA-256, đủ lịch đã sắp xếp và ledger khởi tạo bằng 0. AT-119 xác minh dữ liệu xung đột cùng version bị quarantine và tạo block cấp SECTION. Việc đánh giá READY thuộc T-029. Ca bổ sung kiểm tra schema sai, delivery đồng thời chờ khóa term, rollback Inbox cùng projection/lịch/ledger khi chèn lỗi và broker gửi lại, cũng như việc giữ delivery khi thiếu handler. Event trùng hoặc cũ giữ nguyên số ghế đã dùng. Xung đột event ID và version mới hơn giữ nguyên snapshot đã lưu. Phát lại xung đột chỉ giữ một bản quarantine và một block chưa giải quyết.

Lượt red ban đầu phát hiện fixture dùng sai exchange. Lượt green đầu tiên phát hiện fixture manifest dùng chung event ID với ca T-027, khiến các ca sau nhận lại delivery đó. Đã dùng exchange trong topology, cấp event ID riêng và cô lập queue của từng ca trước lượt chạy đạt. Listener yêu cầu `SDU_ENROLLMENT_INBOX_ENABLED=true` và đủ handler cho cả `SectionPublished.v1` lẫn `TermRegistrationPrepared.v1` trước khi khởi động. Môi trường Windows, OpenJDK 21.0.9 và Maven Wrapper 3.9.11 trên ổ D, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0. Không còn blocker T-028.

## T-027 — PASS · 2026-12-02

Chủ dự án phê duyệt thứ tự khóa/giao dịch và migration additive. Đồng bộ SDD §20.3 và phần ordering §18.16, ADR corrections, Plan §5/Appendix A và data dictionary. Catalog và Enrollment thêm `V2__inbox_ordering_metadata.sql` trong runtime và reference, khớp từng byte. V1 giữ nguyên. V2 giữ receipt legacy và yêu cầu metadata trên mọi insert mới. Runtime vẫn chỉ SELECT/INSERT inbox.

Thêm `InboxConfiguration.java`, `InboxListener.java`, `InboxProcessor.java`, `InboxEventValidator.java`, `InboxJsonContract.java`, `InboxEvent.java` và `InboxHandler.java` trong messaging adapter của từng service. POM đóng gói schema hiện hành. Runtime dùng Jackson và kiểm tra các keyword của năm schema tiêu thụ hiện hành, không thêm dependency runtime. `OutboxConfiguration.java` chỉ định đúng connection factory khi cả hai adapter được bật. Kiểm thử trong `InboxIT.java` và `EnrollmentInboxIT.java`. Các fixture `CatalogPostgresFixture.java`, `DatabaseIsolationIT.java` và `EnrollmentMigrationIT.java` cập nhật số migration để kiểm tra cả V2.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl services/catalog -Dit.test=InboxIT verify` (red) | 1 | Chưa có lớp inbox và oracle JCS trong module test. |
| `mvnw.cmd -B -ntp -pl services/catalog,services/enrollment verify` | 0 | 27/27 PASS, gồm 11 InboxIT và 2 EnrollmentInboxIT. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=FoundationSmokeIT,DatabaseIsolationIT,EnrollmentMigrationIT,ReferenceIdempotencyIT clean test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 16/16 PASS. Lượt incremental trước trả exit 1 do lỗi nạp lớp trong 2 fixture. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 138/138 PASS, 0 failure, 0 error, 0 skip. |

PostgreSQL xác nhận khóa transaction theo consumer/eventId, khóa term C-03 và aggregate scope, kể cả chưa có row term. Cạnh tranh cùng ID chỉ có một local effect. Cạnh tranh 2 version giữ version đã apply cao hơn. So khớp fingerprint chuẩn JCS độc lập với thứ tự object keys và số nguyên viết dạng thập phân. Hai lần nhận cùng version và khác data vẫn quarantine sau khi head tiến lên. Xác minh quarantine xung đột envelope/payload và schema/version không hỗ trợ, inbox gốc giữ nguyên. PostgreSQL rollback cả receipt, local effect và local outbox khi lỗi SQL. RabbitMQ thật redeliver khi channel đóng trước commit hoặc trước ACK sau commit. DB từ chối kết nối thì consumer giữ delivery chưa ACK và retry với backoff 1–60 giây. Các metric duplicate, quarantine và processing failure được đối chiếu với delivery và row thực tế.

Bao phủ các assertion T-027 của AT-66–68, AT-70–73, AT-75 và AT-159. AT-74 xác minh bằng suite RabbitTopologyIT hiện có. Adapter cấu hình prefetch 10, manual ACK và chỉ kích hoạt khi `SDU_<SERVICE>_INBOX_ENABLED=true` và đầy đủ handler theo event type. Kiểm thử dùng local effect SQL trong TX để xác minh adapter. Business handler SectionPublished, chuẩn bị manifest và lifecycle được nối ở T-028 đến T-030. Windows, Microsoft OpenJDK 21.0.9, Maven Wrapper 3.9.11, PostgreSQL 16.11, RabbitMQ 4.1.4. Không còn blocker T-027.

## T-026 — PASS · 2026-12-02

Student, Catalog và Enrollment thêm các adapter thuộc DB sở hữu trong `adapters/messaging`: `OutboxStore.java`, `OutboxSender.java`, `OutboxPublisher.java`, `OutboxTopology.java` và `OutboxConfiguration.java`. POM của ba module dùng Spring Rabbit đã khóa bởi BOM và đóng gói `infra/rabbitmq/definitions.json`. `StudentApplication.java` cấp DataSource hiện có cho repository và publisher. `OutboxIT.java` kiểm thử trực tiếp adapter Catalog với outbox từ lệnh publish section thật. Các SQL migration và thay đổi T-025 được giữ lại.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl services/catalog -Dit.test=OutboxIT verify` (red) | 1 | Thiếu các lớp publisher và wiring AMQP. |
| `mvnw.cmd -B -ntp -pl services/student,services/catalog,services/enrollment verify` | 0 | 26/26 ca module đạt, gồm 8 ca OutboxIT. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=FoundationSmokeIT,RabbitTopologyIT,EnrollmentMigrationIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 16/16 PASS, 0 failure, 0 error, 0 skip. |
| `mvnw.cmd -B -ntp -pl services/catalog -Dit.test=OutboxIT verify` (bản cuối) | 0 | 8/8 PASS, gồm kiểm tra không giữ khóa DB trong lúc chờ confirm. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 125/125 PASS, 0 failure, 0 error, 0 skip. |

Claim dùng SKIP LOCKED, tối đa 50 row, lease 60 giây và token theo event. Sau khi SQL claim commit, sender dùng Spring AMQP correlated confirm timeout 5 giây, mandatory và persistent. Chỉ ACK dương cùng absence of return mới cho phép CAS sang PUBLISHED. Lỗi trả PENDING với backoff 1–60 giây có jitter. Test đọc row PUBLISHING từ kết nối PostgreSQL riêng bằng FOR UPDATE NOWAIT khi publish đang chờ confirm. Thử từ chối kết nối AMQP, mandatory return với zero route, mất kết quả confirm sau real send, lease hết hạn, retry giữ event ID và byte SHA-256, claim token cũ, thiếu một binding và khôi phục cùng event từ archive sau race giữa topology check và publish. PUBLISHED được giữ trong DB sở hữu. Các assertion tương ứng giai đoạn adapter của AT-12/13, AT-61–65, AT-148 và AT-156. Kịch bản vận hành toàn hệ thống, audit replay, broker restart và các consumer downstream thuộc task/sprint tương ứng.

Đã quan sát metric pending, oldest unpublished age, confirm failure, mandatory return và expired lease với SQL và RabbitMQ thật. Lease chưa hết hạn không tăng counter. Thiếu binding chặn route bị ảnh hưởng và báo DEGRADED. Publisher được bật qua `SDU_<SERVICE>_OUTBOX_ENABLED=true`, dùng vhost `sdu`, tài khoản `sdu_<service>` và observer chỉ đọc để validate topology. Cấu hình dùng `SDU_RABBIT_HOST`, `SDU_RABBIT_PORT` mặc định 5672, `SDU_<SERVICE>_RABBIT_PASSWORD_FILE`, `SDU_RABBIT_MANAGEMENT_URI` và `SDU_RABBIT_OBSERVER_PASSWORD_FILE`. Windows, Microsoft OpenJDK 21.0.9, Maven Wrapper 3.9.11, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4. Không còn blocker T-026.

## T-027 — BLOCKED · 2026-12-02

SDD §20.3 đặt bước insert/verify inbox trước khóa projection và kiểm tra version. Với eventId mới, outcome chỉ xác định được sau khi so sánh trạng thái dưới khóa. SDD §10.12, C-04 và C-15 yêu cầu outcome cuối là APPLIED, IGNORED_STALE hoặc IGNORED_EQUAL, đồng thời bảo toàn row gốc khi có conflict. V1 Catalog và Enrollment đặt outcome NOT NULL với đúng ba giá trị. Callback đã duyệt chỉ cấp SELECT/INSERT trên inbox cho runtime. Do đó quy trình ghi inbox trước khóa thiếu cách chốt outcome stale/equal trong cùng TX nếu outcome thay đổi so với lúc ghi ban đầu. [SDD §20.3](../sdd/SDD-v2.0.md#203-atomic-consumer-processing) · [Catalog grants](../../services/catalog/src/main/resources/db/migration/afterMigrate__runtime_grants.sql#L3) · [Enrollment grants](../../services/enrollment/src/main/resources/db/migration/afterMigrate__runtime_grants.sql#L3)

C-15 yêu cầu hai dấu vân tay độc lập. DDL inbox chỉ lưu hash canonical của cả envelope. Catalog `terms` lưu registration status/version và closure ID, thiếu `readyAt`, `registrationCount`, `snapshotHash` và dấu vân tay toàn bộ data. Ví dụ hai TermRegistrationReady cùng version nhưng khác `readyAt` cho kết quả projection hiện tại giống nhau, trong khi C-15 yêu cầu quarantine. [ADR C-15](../adr/sdd-v2.0-corrections.md#sdd-v20--project-owner-decisions-for-t-002) · [Catalog V1](../../services/catalog/src/main/resources/db/migration/V1__initial_schema.sql#L5) · [Ready event schema](../../contracts/json-schema/term-registration-ready-v1.json#L92)

Cần chủ dự án chọn cách xử lý. Đề xuất serialize theo consumer/eventId để verify inbox trước, sau đó khóa aggregate, quyết định và INSERT outcome cuối trước local effect trong cùng TX. Giữ inbox insert-only. Cần phê duyệt migration additive để lưu version/hash canonical của data theo aggregate scope tại DB sở hữu. Phương án giữ thứ tự insert trước khóa cần cơ chế reservation và finalize riêng với quyền chỉ cho chính TX tạo claim. Cả hai phương án giữ ACK sau commit và bảo toàn các migration V1.

Đối chiếu bằng `rg` và kiểm tra diff. Chưa sửa adapter inbox, grants hoặc migration cho T-027. `InboxIT` và các assertion T-027 còn mở. T-028 chưa triển khai.

## T-025 — PASS · 2026-12-02

Chủ dự án duyệt chuẩn hóa đúng hai index theo SDD §10.6. Plan Appendix A và `reference-migrations/enrollment/V1__initial_schema.sql` chỉ đổi `ix_reg_term_cursor` và `ix_catalog_projection_term`. Quyết định ghi tại `docs/adr/sdd-v2.0-corrections.md`. Đối chiếu lịch sử Git trên các ref, môi trường Docker cục bộ và dịch vụ PostgreSQL trên host trước khi sửa. Không có Enrollment V1 runtime trong lịch sử repo, container PostgreSQL hiện diện hay volume SDU/PostgreSQL cục bộ. S0 từng chạy bản reference qua Flyway trong PostgreSQL Testcontainer dùng một lần của `DatabaseIsolationIT`. `ReferenceIdempotencyIT` cũng từng chạy SQL đó trực tiếp trên Testcontainer riêng. Các fixture này không phải schema bền vững. Việc xác nhận giới hạn ở repo và môi trường cục bộ hiện diện.

Enrollment thêm `src/main/resources/db/migration/V1__initial_schema.sql` trùng byte với reference và callback `afterMigrate__runtime_grants.sql`. `services/enrollment/pom.xml` đóng gói các SQL resource vào JAR. `EnrollmentMigrationIT.java` dùng image lock và bootstrap phân quyền hiện có. Các khóa chính, khóa ngoại, unique constraints, hai partial unique index ACTIVE và các CHECK trong V1 reference giữ nguyên. Runtime có DML trên DB sở hữu, quyền chỉ ghi thêm trên projection, manifest và inbox, cập nhật trường xử lý cho quarantine/integrity, và DELETE idempotency giới hạn bằng RLS theo C-13.

Truy vấn final snapshot theo SDD §§12.6, 17.7 và Plan §6 giữ `term_id`, bộ lọc ACTIVE, cursor và thứ tự `registration_id`. Test truy vấn trên dữ liệu ACTIVE và CANCELLED xác nhận kết quả. Truy vấn projection vẫn lọc theo `term_id` và dùng PK `section_id` để đối chiếu manifest. Index một cột hỗ trợ lọc theo term, thứ tự trả về do `ORDER BY` của truy vấn quyết định.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=EnrollmentMigrationIT clean test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 1 | Red tại fixture vì thiếu Enrollment V1 runtime. |
| `mvnw.cmd -B -ntp -pl services/enrollment package` | 0 | Đóng gói migration Enrollment. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=EnrollmentMigrationIT,DatabaseIsolationIT,ReferenceIdempotencyIT,FoundationSmokeIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 16/16 PASS, gồm 8 ca migration Enrollment, 4 isolation, 2 reference idempotency, 2 smoke. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 117/117 PASS, 0 failure, 0 error, 0 skip. |
| Đối chiếu Plan Appendix A/reference/V1 runtime và `git diff --check` | 0 | Appendix A trùng SQL reference sau chuẩn hóa xuống dòng. Runtime V1 trùng từng byte với reference. |

Xác minh Flyway migrate/validate/re-run, 14 bảng nghiệp vụ, định nghĩa index, giới hạn sức chứa và tín chỉ, hai unique index ACTIVE, FK pair deferred, ràng buộc idempotency tại commit với từng trường thiếu và kiểm tra body/headers. Xác minh projection đến trước manifest, quyền DDL bị từ chối, DB isolation (AT-102) và chỉ xóa được idempotency đã hết hạn. Windows, Microsoft OpenJDK 21.0.9, Maven Wrapper 3.9.11, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4. Không còn blocker T-025.

## T-025 — BLOCKED · 2026-12-02

Checkpoint khớp HEAD `561675f`, working tree sạch tại thời điểm bắt đầu, T-024 đã PASS và hai bản Constitution khớp từng byte.

SDD §10.6, mục **Additional indexes**, liệt kê `registrations(term_id, registration_id)` và `catalog_projection(term_id)`. Plan §3 yêu cầu sao chép V1 từ reference. Plan Appendix A và Enrollment reference V1 lại khai báo index `registrations(term_id, registration_id) WHERE status='ACTIVE'` và index ghép `catalog_projection(term_id, section_id)`. Index partial không chứa hàng CANCELLED. Index ghép có `term_id` làm cột đầu và hỗ trợ lọc theo term, nhưng định nghĩa vật lý khác index một cột. Các quyết định hiện hành chưa chốt hai khác biệt này. [SDD §10.6](../sdd/SDD-v2.0.md#106-enrollment_db) · [Plan §3 và Appendix A](../../specs/s0-s1/plan.md#3-infrastructure) · [Enrollment reference V1](../../reference-migrations/enrollment/V1__initial_schema.sql#L28) · [ADR corrections](../adr/sdd-v2.0-corrections.md)

Cần chủ dự án xác nhận hai định nghĩa index cho V1. Có thể chuẩn hóa theo SDD hoặc phê duyệt cặp index hiện tại trong Plan và reference. Final snapshot chỉ đọc ACTIVE theo SDD §12.6 và Plan §6, nên index partial phục vụ truy vấn đó. Quyết định cần được ghi vào ADR và đồng bộ tài liệu trước triển khai.

`git status --short`, `git rev-parse --short HEAD`, đối chiếu bằng `rg` và `git diff --check` trả exit 0. Diff chỉ thêm mục evidence. Chưa tạo migration, grants hoặc chạy `EnrollmentMigrationIT` và root regression cho T-025. Toàn bộ AC T-025 còn mở. Root gate gần nhất là T-024 với 109/109 PASS.

## T-024 — PASS · 2026-12-02

Catalog thêm `PreparationWorkerConfiguration.java`, `PreparationWorker.java`, `BillingFeePolicyClient.java` và `TermPreparedEvent.java`. Cập nhật `CatalogApplication.java`, `CatalogRepository.java`, `CatalogDraftCommands.java`, `CatalogRecords.java` và `PreparationManifest.java`. Kiểm thử trong `PrepareWorkerIT.java` chạy Catalog và Billing thật, với hai DB riêng trên PostgreSQL.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=PrepareWorkerIT clean test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 1 | 5 ca red vì chưa có worker xử lý job. |
| `mvnw.cmd -B -ntp -pl services/catalog verify` | 0 | 6/6 `CatalogMigrationIT` PASS. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=PrepareWorkerIT,FoundationSmokeIT clean test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 6 ca worker và 2 ca smoke PASS. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 109/109 PASS, 0 failure, 0 error, 0 skip. |

AT-116 xác minh crash sau khi Billing commit và trước khi Catalog nhận phản hồi. Worker reclaim lease hết hạn và dùng đúng policy đã freeze. Test lấy khóa term và job trong khi worker đang chờ HTTP, rồi xác minh token cũ bị từ chối. PREPARED, fee evidence, outbox, job SUCCESS và audit cùng commit. Test ép lỗi outbox và audit để xác minh rollback, đồng thời kiểm tra event thực tế theo JSON Schema và hash RFC 8785. Lỗi 503 tự retry cùng job. Retry FAILED qua prepare giữ origin audit và correlation, ghi actor của yêu cầu retry và để worker audit theo identity tin cậy. Backoff 1–60 giây, lease 60 giây.

Kích hoạt worker bằng `SDU_CATALOG_PREPARATION_WORKER_ENABLED=true`, `SDU_CATALOG_BILLING_BASE_URL` và `SDU_CATALOG_CLIENT_SECRET_FILE`. Worker dùng issuer và CA đã cấu hình cho Catalog. Actor mặc định của worker là `urn:sdu:catalog` / `catalog-preparation-worker`. Đã kiểm thử với Windows, Microsoft OpenJDK 21.0.9, Maven Wrapper 3.9.11, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Không còn blocker trong T-024.

## T-023 — PASS · 2026-12-02

Catalog thêm `PreparationManifest.java` và cập nhật `CatalogAdminController.java`, `CatalogDraftCommands.java`, `CatalogFailure.java`, `CatalogRepository.java`, `CatalogRecords.java`, `CatalogSecurity.java`. Năm ca `PrepareIT` trong `CatalogAdminIT.java`.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=CatalogAdminIT$PrepareIT clean test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 1 | 5 ca red vì chưa có route prepare. Lượt trước `clean` lỗi lớp test incremental. |
| `mvnw.cmd -B -ntp -pl services/catalog verify` | 0 | 6/6 `CatalogMigrationIT` PASS. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=CatalogAdminIT,FoundationSmokeIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 26 ca Catalog gồm 5 ca prepare và 2 ca smoke PASS. |
| `mvnw.cmd -B -ntp clean verify` ở cuối nhóm | 0 | 109/109 PASS, 0 failure, 0 error, 0 skip. |

AT-120 và NV-07 xác minh khóa term khi chuẩn bị manifest, từ chối term rỗng hoặc còn section DRAFT, thứ tự section ổn định và hash độc lập. PREPARING, manifest, một job và audit actor/correlation cùng commit. Retry trả cùng job. Test race xác nhận lệnh thêm section chờ khóa term rồi bị từ chối, PATCH bị từ chối sau khi khóa và lỗi audit rollback cả job lẫn manifest. Cùng môi trường với T-024. Không còn blocker trong T-023.

## T-022 — PASS · 2026-12-02

Billing thêm `BillingApplication.java`, `BillingSecurity.java`, `BillingHttp.java`, `BillingFailure.java`, `FeePolicyController.java`, `FeePolicy.java`, `FeePolicyInputs.java`, `FeePolicyCommands.java` và `FeePolicyRepository.java`. Cập nhật `services/billing/pom.xml`, thêm `application.yaml`, `V1__initial_schema.sql` khớp byte với reference và `afterMigrate__runtime_grants.sql`. Kiểm thử trong `FeePolicyIT.java` dùng token do `FoundationCompose.java` lấy từ Keycloak thật.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=FeePolicyIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 1 | Red tại fixture vì chưa có Billing JAR. |
| `mvnw.cmd -B -ntp -pl services/billing package` | 0 | Build Billing JAR. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=FeePolicyIT,FoundationSmokeIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 8 ca fee policy và 2 ca smoke PASS. Lượt trước sửa tên biến cấu hình issuer thất bại khi khởi động Billing. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 98/98 PASS, 0 failure, 0 error, 0 skip. |

AT-56 và AT-133 xác minh default 450000 VND, freeze lặp trả cùng chính sách, hàng duy nhất theo term UUID, PUT có ETag khi DRAFT và từ chối sửa FROZEN ở HTTP lẫn DB. Verified actor, scope, correlation, audit rejection và rollback cả PUT/freeze khi audit insert lỗi. DB unavailable trả 503 và log đã che dữ liệu. Flyway migrate và validate trên PostgreSQL 16.11. Windows, Microsoft OpenJDK 21.0.9, Maven Wrapper 3.9.11, Docker Engine 29.9.3, RabbitMQ 4.1.4, Keycloak 26.7.0. Không còn blocker trong T-022.

## T-021 — PASS · 2026-12-02

Chủ dự án phê duyệt HTTP 200 với representation và ETag đã lưu cho PUBLISHED trước hoặc sau khi khóa manifest. DRAFT chỉ publish trong term mở khóa và trả 409 IMMUTABLE_RESOURCE trong term đã khóa. Diff đồng bộ SDD §12.1/16.10, ADR corrections, Spec US-03, Plan §4/6 và hai OpenAPI Catalog. Module Catalog cập nhật `CatalogRepository.java`, `CatalogAdminController.java`, `CatalogDraftCommands.java`, `CatalogDraftInputs.java`, `CatalogSecurity.java` và thêm `SectionPublishedEvent.java`. Sáu ca `SectionPublishIT` nằm trong `CatalogAdminIT.java`.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=CatalogAdminIT clean verify` (red) | 1 | Sau khi khắc phục lớp test incremental lỗi bằng clean, 15 ca cũ đạt, cả 6 ca publication thất bại vì endpoint chưa có. 0 skip. |
| `mvnw.cmd -B -ntp -pl services/catalog clean verify` | 0 | 6/6 `CatalogMigrationIT` PASS. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=CatalogAdminIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` | 0 | 21/21 Catalog HTTP PASS, gồm 6/6 `SectionPublishIT`. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 90/90 PASS, 0 fail/error/skip. `SectionPublishIT` xác minh thêm event thực tế theo JSON Schema. |

Kiểm thử bao phủ đủ bốn tổ hợp DRAFT/PUBLISHED và manifest khóa/chưa khóa. Ca DRAFT/khóa dùng fixture DB để xác minh guard vì quy trình chuẩn bị term yêu cầu mọi section đã PUBLISHED. Publish lặp giữ nguyên toàn bộ row, representation, ETag và event đã lưu, không ghi audit mutation. Validation, authentication và authorization vẫn áp dụng. PostgreSQL xác nhận publish chờ khóa course và dùng mã mới nếu giao dịch đổi mã thắng trước. Test tính lại hash snapshot và hash envelope bằng RFC 8785 độc lập, kiểm tra audit với actor Keycloak và correlation ID, và xác minh cả lỗi outbox lẫn lỗi audit rollback publication. AT-39, NV-07 và NV-18 được xác minh tại Catalog. Windows, OpenJDK 21.0.9, Maven Wrapper 3.9.11, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Không còn lỗi mở trong T-021.

## T-021 — BLOCKED · 2026-12-02

Trường hợp cần chốt là gửi lại `POST /api/v1/admin/sections/{id}/publish` cho section đã PUBLISHED sau khi term chuyển sang PREPARING. Đây là trạng thái hợp lệ vì SDD §12.2 yêu cầu mọi section đã PUBLISHED trước khi khóa manifest. SDD §12.1 và §16.10 yêu cầu lần publish lặp trả representation đã lưu và không phát sinh event, và Spec US-03 cùng AC T-021 yêu cầu giữ nguyên version. Plan §4 ghi `409 locked term` cho chính endpoint publish và không nêu ngoại lệ cho lần gọi lặp. SDD §12.1 cũng đặt bước kiểm tra term DRAFT trước bước kiểm tra section. Hai thứ tự kiểm tra cho ra 200 hoặc 409 với cùng request và trạng thái. [SDD §12.1–12.2](../sdd/SDD-v2.0.md#121-section-publication) · [Plan §4](../../specs/s0-s1/plan.md#4-rest-contracts) · [Spec US-03](../../specs/s0-s1/spec.md#us-03-p1-manage-and-publish-catalog)

Cần chủ dự án phê duyệt thứ tự xử lý. Đề xuất trả 200 với snapshot và ETag đã lưu khi section đã PUBLISHED, kể cả sau khi khóa term. Giữ 409 cho yêu cầu thực sự chuyển DRAFT sang PUBLISHED trong term đã khóa. Cả hai trường hợp đều giữ nguyên dữ liệu immutable và không tạo thêm event.

`git status --short`, đối chiếu bằng `rg -n` và `git diff --check` trả exit 0. Diff T-021 chỉ ghi evidence. Chưa triển khai publish hoặc chạy `SectionPublishIT`. AT-39 và bằng chứng atomicity của publication còn mở. T-021 giữ ô chưa hoàn thành. Root gate gần nhất là T-020 với 84/84 PASS.

## T-020 — PASS · 2026-12-02

Diff Catalog trong `CatalogDraftInputs.java`, `CatalogDraftCommands.java`, `CatalogRepository.java`, `CatalogAdminController.java` và `CatalogSecurity.java`. Sáu ca `SectionIT` chạy trong `CatalogAdminIT.java` với PostgreSQL và Keycloak thật.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=CatalogAdminIT verify` (red) | 1 | 9 ca cũ đạt, 6 ca section thất bại vì endpoint chưa có, 0 skip. |
| `mvnw.cmd -B -ntp -pl services/catalog verify` | 0 | 6/6 `CatalogMigrationIT` PASS. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=CatalogAdminIT verify` (green) | 0 | 15/15 PASS, gồm 6/6 `SectionIT`. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 84/84 PASS, 0 fail/error/skip. |

Create và PATCH khóa term trước section, kiểm tra DRAFT và manifest mở khóa, giữ nguyên termId và cập nhật ETag trên PATCH. Lịch thay nguyên tử trong giao dịch READ COMMITTED. Test xác minh slot liền kề, chồng lấn, trùng, qua đêm, giới hạn capacity/credits, từ chối term khóa và rollback metadata cùng lịch khi audit lỗi. Audit thành công ghi actor Keycloak, correlation và resource ID. Từ chối nghiệp vụ lưu lý do ở giao dịch riêng. Bao phủ quy tắc lịch NV-04 tại Catalog và guard term của AT-120. AT-120 đầy đủ còn cần luồng chuẩn bị term. Windows, OpenJDK 21.0.9, Maven Wrapper 3.9.11, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Không còn lỗi mở trong T-020.

## T-019 — PASS · 2026-12-02

Diff T-019 trong `services/catalog`: `pom.xml`, `CatalogApplication.java`, `CatalogRepository.java`, `CatalogAdminController.java`, `CatalogHttp.java`, `CatalogDraftCommands.java`, `CatalogDraftInputs.java`, `CatalogFailure.java`, `CatalogSecurity.java` và `application.yaml`. Test HTTP thật nằm tại `tests/infrastructure/src/test/java/vn/sdu/infrastructure/CatalogAdminIT.java`.

| Acceptance | Bằng chứng |
|---|---|
| POST/PATCH draft term và course | `createTerm`, `rejectInvalidDates`, `courseCreditsBound`, `duplicateCode409` xác minh 201/200, ETag tăng theo version, thứ tự ngày, credits 1–6 và mã trùng 409. |
| Optimistic locking | `staleETag412` và `missingETag428` xác minh AT-146/147. Code đối chiếu version sau khóa hàng PostgreSQL trong giao dịch READ COMMITTED. |
| Xác thực, phân quyền, input | `CatalogAdminIT` kiểm tra 401 khi thiếu token, 403 với role STUDENT và DELETE, 400 với JSON có khóa trùng hoặc trường lạ. Actor audit lấy từ JWT Keycloak đã xác thực dù request gửi header giả mạo. Cấu hình Catalog kiểm tra chữ ký qua JWKS HTTPS, issuer, audience và thời hạn JWT. |
| Audit và log | Các ca thành công và từ chối đối chiếu actor, resource ID khi biết, correlation, timestamp, outcome và reason. `auditFailureRollsBackCreateAndPatch` xác minh audit lỗi làm rollback mutation. `databaseUnavailableUsesRedacted503` xác minh 503, log có correlation ID và không chứa payload thử nghiệm hoặc mật khẩu migration. |

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=CatalogAdminIT verify` (red) | 1 | Gói Catalog chưa có entry point HTTP. |
| `mvnw.cmd -B -ntp -pl services/catalog verify` và `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=CatalogAdminIT verify` (green) | 0 | 6/6 `CatalogMigrationIT`, 9/9 `CatalogAdminIT`. Lần API trước đó đạt 8/9 và phát hiện payload lọt vào log. Bản sửa nhận body dạng byte và kiểm tra UTF-8 trước khi parse JSON. |
| `mvnw.cmd -B -ntp clean verify` | 0 | BUILD SUCCESS do người dùng chạy. Đối chiếu Surefire/Failsafe XML tại chỗ: 78/78 PASS, gồm 9/9 `CatalogAdminIT`, 0 fail/error/skip. |
| `mvnw.cmd -v`, `docker version`, `git diff --check` | 0 | Xác nhận môi trường hiện tại và diff sạch lỗi whitespace. |

Windows 11, Microsoft OpenJDK 21.0.9+10, Maven Wrapper 3.9.11, Node 22.23.5, npm 10.9.9, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Báo cáo JVM xác nhận Java và thư mục tạm dưới `D:\DevTools`. Junction `C:\Users\Admin\.m2` trỏ đến `D:\DevTools\Maven`. Phiên chốt chỉ cập nhật evidence và checklist, dùng lại kết quả root verify. Không còn vấn đề mở trong phạm vi T-019.

## T-018 — PASS · 2026-11-27

Chủ dự án xác nhận `preparation_jobs.status VARCHAR(30)` theo SDD §10.5, với nguyên CHECK năm trạng thái. Diff đồng bộ Plan Appendix A, Catalog Flyway reference, ADR và data dictionary. Module Catalog thêm `pom.xml`, Flyway V1, callback runtime grants, `CatalogRecords`, `CatalogRepository`, `CatalogPostgresFixture` và `CatalogMigrationIT`. Git history không có Catalog V1 runtime, Docker không có container hiện hữu. Bản reference cũ chỉ được áp dụng trong Testcontainers tạm của S0, nên đây là V1 runtime đầu tiên. Repo dùng `catalog_migration` cho Flyway và `catalog_runtime` cho dữ liệu. Quyền DELETE và RLS giới hạn runtime theo C-13.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl services/catalog verify` (red và chẩn đoán) | 1 | Red xác nhận thiếu migration classpath. Sau khi bổ sung, 5/6 ca đạt, một fixture FK bị unique constraint bắt trước. Fixture dùng term khác để tách hai ràng buộc. |
| `fc.exe /b`, so sánh Plan Appendix A, `git diff --check` | 0 | V1 runtime trùng từng byte với reference. Appendix A khớp SQL sau chuẩn hóa newline. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 69/69 PASS, gồm sáu `CatalogMigrationIT`. 0 fail/error/skip. |

PostgreSQL xác nhận độ rộng cột 30, năm trạng thái và CHECK, local FK, ngày/slot không hợp lệ, mã trùng và guard giữ nguyên dữ liệu frozen. Runtime không có DDL, giữ được idempotency chưa hết hạn hoặc không hết hạn. NV-07 được xác minh ở lớp DB. AT-39 ở lớp nghiệp vụ chờ T-021. Windows, OpenJDK 21.0.9, Maven 3.9.11, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Không còn lỗi mở cho T-018.

## T-018 — BLOCKED · 2026-11-27

[SDD §10.5](../sdd/SDD-v2.0.md#105-catalog_db) quy định `preparation_jobs.status VARCHAR(30)`. [Plan §3 và Appendix A](../../specs/s0-s1/plan.md#3-infrastructure) yêu cầu sao chép Flyway V1 từ reference và định nghĩa cột này là `VARCHAR(20)`, cùng [reference-migrations/catalog/V1__initial_schema.sql:41](../../reference-migrations/catalog/V1__initial_schema.sql#L41). Cả hai cùng khai báo năm trạng thái, nhưng khác độ rộng cột trong schema PostgreSQL. C-12 phê duyệt retry và backoff, chưa phê duyệt thay đổi kiểu cột này.

Cần chủ dự án chọn độ rộng thống nhất. Đề xuất giữ `VARCHAR(30)` theo SDD và đồng bộ Plan Appendix A cùng reference Catalog trước khi tạo V1 runtime. Giữ nguyên CHECK của năm trạng thái.

`git status --short`, `rg -n` đối chiếu baseline và `git diff --check` trả exit 0. Diff T-018 chỉ thêm mục evidence. Chưa tạo migration Catalog hay chạy `CatalogMigrationIT` cho T-018. Ô T-018 ở trạng thái mở, T-019–T-024 chờ dependency. Root gate gần nhất là T-017 với 63/63 PASS.

## T-017 — PASS · 2026-11-27

Chủ dự án phê duyệt ngoại lệ OIDC subject ASCII 1–255 cho SDD §§16.1/17.1. Diff đồng bộ SDD, ADR, spec, plan, bootstrap runbook và hai OpenAPI Student. Module Student thêm `StudentApplication`, `StudentDataSource`, `StudentSubject`, API, JWT security và cấu hình HTTP. Repository bổ sung query eligibility và cohort. Seed giữ nguyên subject. Hạ tầng test thêm `StudentApiIT`, fixture phiên Keycloak riêng và oracle schema trong `OpenApiContractTest`. Định danh nghiệp vụ vẫn là UUID.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=StudentApiIT verify` (red) | 1 | Gói Student T-016 chưa có entry point HTTP và flow seed theo contract mới. |
| `mvnw.cmd -B -ntp -pl services/student package` | 0 | Gói Student executable build thành công. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dit.test=StudentApiIT verify` (chẩn đoán) | 1 | Đã xử lý timezone JDBC của tiến trình Windows; lần tiếp theo 5/7 đạt, hai ca vướng cookie đăng nhập dùng chung trong fixture. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 63/63 PASS, gồm 7 Student API IT và 1 oracle schema mới. 0 fail/error/skip. |

AT-22/23/98/99 xác minh phần Student API với token Keycloak thật: profile đúng chủ thể, role 403, audience/token sai 401, scope nội bộ thiếu 403. Issuer lookup khác cấu hình không trả mapping. Test HTTP bao phủ UUID, non-UUID, case, 255/256 ký tự, ký tự ngoài ASCII và các đoạn URL đã mã hóa như slash, dấu chấm, percent lồng nhau. NUL hợp lệ theo tập ASCII nhưng PostgreSQL text không chứa NUL, nên lookup giá trị đó không có mapping. Eligibility lấy version, status và DB clock trong cùng query, cohort lấy cả tập ACTIVE trong một statement. Gateway production không đổi. Windows, OpenJDK 21.0.9, Maven 3.9.11, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0. Không còn lỗi mở cho T-017.

## T-017 — BLOCKED · 2026-11-27

[SDD §16.1](../sdd/SDD-v2.0.md#161-general-protocol) quy định tham số path trong dấu ngoặc nhọn là UUID hoặc giá trị enum đã khai báo. Quy tắc chung này liệt kê cả base path nội bộ. [SDD §17.1](../sdd/SDD-v2.0.md#171-student-identity) khai báo `GET /internal/v1/students/by-sub/{sub}`. Hai OpenAPI đã duyệt đều khai báo `sub` là string dài 1–255 ký tự, không có ràng buộc UUID hoặc enum. Ví dụ `oidc-subject-42` đạt schema tham số OpenAPI, nhưng nằm ngoài tập giá trị cho phép theo §16.1. Không có ngoại lệ Student cho điều khoản này trong hồ sơ phê duyệt T-002. [OpenAPI canonical](../../contracts/openapi/student-v1.yaml#L74) · [OpenAPI S0–S1](../../contracts/openapi/student-s0-s1-v1.yaml#L74) · [Hồ sơ quyết định](../adr/sdd-v2.0-corrections.md)

Cần chủ dự án phê duyệt quy tắc chung cho `{sub}`. Phương án đề xuất là ghi rõ ngoại lệ cho OIDC subject dạng chuỗi 1–255 ký tự tại SDD §16.1/§17.1 và giữ hai OpenAPI. Nếu quyết định UUID-only, đồng bộ cả hai OpenAPI và yêu cầu đối với caller trước triển khai.

`git status --short` và đối chiếu điều khoản/schema bằng `rg -n` trả exit 0. Diff T-017 chỉ có mục evidence này. Chưa chạy `StudentApiIT` hoặc root verify cho T-017. AT-22/23/98/99 chưa được xác minh ở Student API. T-017 còn mở, T-018–T-024 chờ dependency. Root gate gần nhất là T-016 với 55/55 PASS.

## T-016 — PASS · 2026-11-27

Diff trong `services/student`: `pom.xml`, `application/StudentSeed.java`, `adapters/seed/StudentSeedCommand.java`, `adapters/persistence/StudentRepository.java`, `StudentPostgresFixture.java`, `StudentMigrationIT.java`, `StudentStatusIT.java`. Seed qua giao dịch READ COMMITTED bằng `student_runtime`. Lần seed đồng thời đọc lại hàng thắng và chạy lại cùng trạng thái không tạo side effect. Mutation, history, outbox và audit cùng commit hoặc rollback (NV-18, SDD §27.9). Ca lỗi kiểm tra audit từ chối ở giao dịch riêng và log tác vụ đã che dữ liệu khi PostgreSQL từ chối kết nối.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl services/student test-compile` (red) | 1 | Test tham chiếu use case seed chưa được cài đặt. |
| `mvnw.cmd -B -ntp clean verify` (lần đầu) | 1 | Failsafe không tìm được Student classes sau khi repackage. Đã sửa classpath. |
| `mvnw.cmd -B -ntp clean verify` (lần hai) | 1 | 11 Student IT, 1 lỗi seed đồng thời do unique phụ, 0 skip. Đã sửa bằng cách kiểm tra lại hàng sau conflict. |
| `mvnw.cmd -B -ntp clean verify` (green) | 0 | 55/55 PASS, gồm 12 Student IT và 43 ca S0. 0 fail/error/skip. |

Seed từ `infra/keycloak/sdu-realm.json` áp dụng 101 profile; lần hai áp dụng 0. Adapter dùng username fixture làm code và ghép tên từ manifest, giữ UUID Student và OIDC sub đã khai báo. Cấu hình issuer, actor và JDBC từ môi trường cục bộ, mật khẩu từ file. Kiểm thử so SHA-256 với RFC 8785 độc lập và đối chiếu event cùng correlation của audit. AT-124/125 cần luồng Enrollment và còn chờ các task tương ứng. Môi trường Windows, OpenJDK 21.0.9, Maven 3.9.11, Docker Engine 29.9.3, PostgreSQL 16.11 và RabbitMQ 4.1.4. Không còn lỗi mở cho T-016.

## T-015 — PASS · 2026-11-27

Diff trong `services/student`: `pom.xml`, `domain/Student.java`, `adapters/persistence/StudentRepository.java`, `db/migration/V1__initial_schema.sql`, `db/migration/afterMigrate__runtime_grants.sql` và `adapters/persistence/StudentMigrationIT.java`. V1 giống từng byte với reference. Callback Flyway cấp quyền DML theo bảng cho `student_runtime`. Repository đọc bằng tài khoản này. PostgreSQL từ chối DDL, DELETE, trùng issuer/sub, status sai và sửa từng thành phần định danh.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl services/student verify` (red) | 1 | Lần đầu lỗi nhận diện image có digest trong Testcontainers. Sau khi sửa cấu hình, PostgreSQL khởi chạy và Flyway báo chưa có migration classpath. Mỗi lần 1 lỗi setup, 0 skip. |
| `fc.exe /b` (reference và Flyway V1), `git diff --check` | 0 | Hai SQL giống từng byte, không có lỗi whitespace. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 47/47 PASS, gồm 4 Student IT và 43 ca S0. 0 fail/error/skip. |

Windows, OpenJDK 21.0.9, Maven 3.9.11, Docker Engine 29.9.3, PostgreSQL 16.11 và RabbitMQ 4.1.4 theo image lock. T-015 không có AT nghiệp vụ riêng. Các ca xác minh S0 chạy lại qua root gate. Không còn lỗi mở cho T-015.

## T-014 — PASS · 2026-11-27

**S0 Acceptance Gate đạt GO. S1 đủ điều kiện bắt đầu theo gate.** `S0GateTest.requiredEvidenceExists` đối chiếu ô hoàn tất và evidence mới nhất của T-001–T-013. Bằng chứng T-011 theo ADR-08 bổ sung thay thế blocker Moodle runtime cũ.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure "-Dtest=S0GateTest" test` | 0 | 1 PASS, 0 fail/error/skip. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 43 ca gồm 25 unit và 18 integration. Compose foundation smoke và persistence restart đạt. 0 fail/error/skip. |

Version/digest được đối chiếu bằng `VersionPolicyTest`, [version matrix](version-matrix.md) và các image khóa được sử dụng trong suite. Sáu OpenAPI, AsyncAPI, đúng 12 tên JSON Schema, 11 event identity và payload reference, các ca schema dương/âm và canonical hashes đạt. CXF validate WSDL/XSD và sinh mã. Hai bản Constitution giống từng byte. DB isolation và Flyway reference validation, quorum topology, IAM và HTTPS issuer đạt trên PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Môi trường Windows, JBR 21.0.11, Maven 3.9.11 và Docker Desktop Engine 29.9.3.

Các phần foundation của AT-23, AT-62, AT-74, AT-76, AT-98, AT-99, AT-102, AT-110 và AT-145 có bằng chứng từ suite hoặc task trước. Các AT nghiệp vụ giữ nguyên gate theo sprint ở spec. **Moodle runtime verification: DEFERRED TO S3** trước adapter. AT-14, AT-15 và các AT remote liên quan vẫn bắt buộc ở S3. Full AT-111 **DEFERRED TO S5**. Hosted GitHub Actions chưa được chạy. Diff T-014 bổ sung `S0GateTest` và cập nhật trạng thái/evidence. S1 chưa được triển khai.

## T-013 — PASS · 2026-11-27

Bổ sung vào manifest Keycloak 100 hồ sơ fixture ACTIVE và một INACTIVE với UUID Student và OIDC subject riêng. Giữ nguyên ID của tài khoản có sẵn. Issuer theo HTTPS `KC_HOSTNAME` và realm `sdu`. [Bootstrap](bootstrap.md) hướng dẫn tạo cửa sổ term theo fixture clock. [Backup/restore](backup-restore.md) mô tả checkpoint phối hợp, restore từng DB, archive replay và reconciliation.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dtest=SeedManifestTest test` trước triển khai | 1 | 1 lỗi do thiếu metadata fixture. |
| Module verify chọn `SeedManifestTest,FoundationSmokeIT,KeycloakIT` | 1 | Seed và 2 smoke ca PASS. Keycloak re-import giữ đúng ID nhưng lượt xác thực tiếp theo dùng chung cookie SSO, trả 302. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure "-Dtest=SeedManifestTest" "-Dit.test=KeycloakIT" integration-test failsafe:verify` sau khi tách phiên đăng nhập | 0 | 1 unit và 1 integration PASS, 0 fail/error/skip. |
| Gitleaks 8.24.3 `dir` trên `docs/runbooks` và `infra/keycloak` | 0 | Hai lượt quét, 0 phát hiện. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 24 unit và 18 integration PASS, 0 fail/error/skip. |

`KeycloakIT.migrationAndRuntimePermissions` thực thi `repeatDoesNotReset` trong cùng test fixture. So khớp đủ 101 subject trước/sau khi chạy import lần hai với mật khẩu đầu vào khác, xác minh issuer qua Keycloak thật, kiểm tra login với mật khẩu ban đầu cho account đã có và hai hồ sơ đại diện ACTIVE/INACTIVE. `RestartPersistenceIT` xác minh dòng PostgreSQL và message RabbitMQ tồn tại sau restart Compose (AT-110 foundation). Windows, JBR 21.0.11, Maven 3.9.11, Docker Engine 29.9.3, Keycloak 26.7.0, PostgreSQL 16.11, RabbitMQ 4.1.4. Full AT-111 **DEFERRED TO S5**.

## T-012 — PASS · 2026-11-27

Thêm workflow CI khóa SHA của Actions và digest Gitleaks, kiểm tra XML Surefire/Failsafe ở pha verify, inventory REST/AsyncAPI/JSON Schema/SOAP, Flyway reference validation và JaCoCo cho Gateway. Inventory dùng chung phép đối chiếu của T-010 cho đúng 12 filename, 11 identity, schema reference và envelope enum. Bốn ca EventContractTest chạy fixture dương/âm và canonical hashes. Flyway 12.4.0 chạy bốn migration tham chiếu trên DB PostgreSQL riêng, bằng role migration tương ứng, rồi validate và xác minh lần migrate thứ hai không áp dụng script.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure "-Dtest=QualityGateTest,ContractInventoryTest" test` trước triển khai | 1 | Compile red vì các hàm gate chưa có. |
| `mvnw.cmd -B -ntp -pl apps/gateway,tests/infrastructure "-Dtest=GatewayRequestPolicyTest,QualityGateTest,ContractInventoryTest,EventContractTest" "-Dit.test=DatabaseIsolationIT,FoundationSmokeIT" integration-test failsafe:verify` | 0 | 7 unit, 6 integration PASS, 0 fail/error/skip. |
| `docker run` Gitleaks 8.24.3 theo workflow | 0 | Quét 2 commit cục bộ, 0 phát hiện. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 23 unit, 18 integration PASS, 0 fail/error/skip. Hai bước kiểm tra báo cáo suite đều pass. |

JaCoCo 0.8.16 sinh HTML/XML, ghi nhận 27/122 dòng Gateway được bao phủ bởi unit test. Windows, JBR 21.0.11, Maven 3.9.11, Docker Desktop Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Compose smoke, DB isolation, IAM và broker topology chạy hồi quy. CI đã được khai báo và các bước scan/build được xác minh cục bộ. Hosted GitHub Actions chưa chạy. Không tuyên bố AT nghiệp vụ mới.

## T-011 — PASS theo phạm vi đã duyệt · 2026-11-27

[ADR-08 bổ sung](../adr/adr-08-moodle-verification-gates.md) cập nhật SDD §§32/34.2, spec, plan và T-011/T-014. WSDL/XSD trích nguyên văn SDD §§23.8–23.9. CXF 4.2.3 chạy `wsdl2java -validate` với contract cục bộ và biên dịch 12 tệp Java sinh từ WSDL. Ba ca SOAP kiểm tra payment hợp lệ, thiếu `paidAt` và chặn DTD/XXE. [Runbook Moodle](moodle-bootstrap.md) ghi nguồn chính thức và quy trình S3. Hai ca Moodle offline kiểm tra form và hình dạng phản hồi theo SDD §22.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure -Dtest=SoapContractTest test` trước triển khai | 1 | Schema chưa tồn tại, 1 lỗi setup, 0 skip. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure "-Dtest=SoapContractTest,MoodleRestContractTest" "-Dit.test=FoundationSmokeIT" verify` | 0 | 5 unit và 2 integration PASS, 0 fail/error/skip. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 20 unit và 17 integration PASS, 0 fail/error/skip. |

Windows, JBR 21.0.11, Maven 3.9.11, Docker Desktop Engine 29.9.3, PostgreSQL 16.11 và RabbitMQ 4.1.4. Hai bản Constitution giống từng byte. **Moodle runtime verification: DEFERRED TO S3** trước khi triển khai adapter. AT-14/15 và các AT tích hợp Moodle/SOAP vẫn thuộc S3. Quyết định mới thay thế blocker T-011 bên dưới.

## T-011 — BLOCKED · 2026-11-27

Theo `specs/s0-s1/tasks.md` (T-011) và `docs/sdd/SDD-v2.0.md` §§22.2–22.3, 22.9–22.10, cần xác minh trên Moodle thật tương thích 4.5 danh sách hàm của external service, quyền của tài khoản gắn với token và quyền đọc lại ghi danh trong từng course context được hỗ trợ.

Phiên thực thi chưa có cấu hình `MOODLE_BASE_URL` và `MOODLE_WS_TOKEN`. Compose foundation không khai báo Moodle. `docker ps --format '{{.Names}} {{.Image}}'` chạy với quyền đã duyệt, exit 0 và trả danh sách rỗng. Hai bản Constitution có cùng SHA-256. Evidence T-010 hiện có xác nhận dependency đã PASS.

Chủ dự án cần chỉ định instance thử nghiệm đã được phê duyệt, cấp token qua kênh secret và cung cấp fixture user/course với trạng thái ghi danh đã biết để xác minh quyền đọc lại. Diff chỉ cập nhật mục này. Chưa tạo WSDL/XSD, chưa chạy CXF, `SoapContractTest`, module/root verify hay kiểm thử Moodle. Chưa có số ca kiểm thử hoặc AT mới được xác minh. T-011 giữ mở. T-012–T-014 chờ dependency. S1 **NO-GO** vì S0 Acceptance Gate chưa được thực thi. Các AT tích hợp Moodle/SOAP thuộc S3 vẫn deferred.

## T-010 — PASS · 2026-11-27

Khai báo Draft 2020-12 cho 11 payload trong `contracts/asyncapi/university-events-v1.yaml`, giữ nguyên file đích từng tham chiếu. Thêm ba ví dụ Billing/Integration trích đúng SDD §§18.12–18.14. `EventContractTest` kiểm tra 12 tên file, meta-schema, 11 hằng eventType, enum envelope, producer, tham chiếu, trạng thái/phiên bản, định dạng và trường bắt buộc. Ca topology chạy trên broker thật và so khớp chính xác 21 binding domain giữa SDD, AsyncAPI, definitions và broker. Năm DLX binding được kiểm tra hồi quy bởi `RabbitTopologyIT`.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure "-Dtest=EventContractTest" test` trước triển khai | 1 | 4 ca, 1 pass hash, 3 error do thiếu fixture và schemaFormat, 0 skip. |
| Meta-schema AsyncAPI 3.0.0 của spec-json-schemas v6.11.0 | 0 | Tài liệu hợp lệ, kiểm tra riêng schema payload bằng Draft 2020-12. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure "-Dtest=EventContractTest" "-Dit.test=RabbitTopologyIT,FoundationSmokeIT" verify` | 0 | 4 unit và 8 integration pass, 0 fail/error/skip. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 15 unit và 17 integration, 32 pass, 0 fail/error/skip. |

Hash tính bằng JCS 1.1 và SHA-256, đối chiếu canonical section, manifest, snapshot rỗng và phạm vi băm envelope/data theo C-01/C-15. Java 21.0.9, Maven 3.9.11, PostgreSQL 16.11 và RabbitMQ 4.1.4 trên Docker Desktop 4.100.1/Engine 29.9.3. Kiểm tra topology bao phủ phần binding AT-62. Các assertion consumer nghiệp vụ thuộc sprint tương ứng.

## T-009 — PASS · 2026-11-27

Chủ dự án đã duyệt hai quyết định của T-009. Đồng bộ [ADR-02 bổ sung](../adr/adr-02-invoice-sync-and-alert-evidence.md), SDD §§16.12/16.14/17.9/25.3–25.5 và Plan §1. Tạo sáu OpenAPI canonical. Ba tài liệu Student, Catalog và Enrollment tương đương dữ liệu YAML tham chiếu sau khi bung alias. Billing hợp nhất fee-policy S1 và các endpoint hóa đơn/finalization/ownership. Integration và Analytics bao phủ các endpoint trong SDD cùng hai schema đã duyệt. Giữ các bản tham chiếu S1 để truy vết.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -pl tests/infrastructure "-Dtest=OpenApiContractTest" test` trước triển khai | 1 | 7 failure vì thiếu file OpenAPI canonical, 0 skip. |
| Kiểm tra meta-schema OpenAPI 3.1 bản 2025-11-23 và so khớp SDD §§16–17 | 0 | 6 tài liệu hợp lệ. Khớp đủ 46 operation HTTP, gồm cả lifecycle nội bộ. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure "-Dtest=OpenApiContractTest" test` sau triển khai | 0 | 7 pass, 0 fail/error/skip. Ca đầu thất bại vì YAML reader đọc alias thành chuỗi. Bung alias trong bản canonical rồi so sánh dữ liệu với bản tham chiếu. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 11 unit và 16 integration, 27 pass, 0 fail/error/skip. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure "-Dtest=OpenApiContractTest" "-Dit.test=FoundationSmokeIT" verify` | 0 | 7 unit và 2 integration pass, 0 fail/error/skip. |

Test dùng NetworkNT 3.0.9, Draft 2020-12 và format assertions. Kiểm tra ba trạng thái Accounting, invoice ownership, ba schema evidence và hình dạng khi RESOLVED, sai kiểu/cận/thời gian, thiếu trường, trường lạ và mismatch giữa `ruleCode` với evidence. Xác minh không trùng owner public path, không có route internal ở Gateway, tham chiếu hợp lệ và registration từ chối `studentId`. Java 21.0.9, Maven 3.9.11, Docker Desktop 4.100.1, PostgreSQL 16.11, RabbitMQ 4.1.4. AT-98/99 có kiểm tra hồi quy qua Gateway. Assertion nghiệp vụ các sprint sau giữ trạng thái deferred.

## T-009 — BLOCKED · 2026-11-27

T-002 và T-008 đã PASS. Đối chiếu `specs/s0-s1/tasks.md` T-009, Plan §§1/4, SDD §§16–17/21/25, ADR đã duyệt và bốn OpenAPI tham chiếu hiện có. `rg --files contracts/openapi` trả exit 0 và liệt kê bốn file S1. T-009 yêu cầu sáu hợp đồng canonical với schema chặt và yêu cầu dừng khi hợp đồng mở rộng thiếu định nghĩa.

| Hợp đồng bị chặn | Bằng chứng quy phạm | Quyết định cần chủ dự án phê duyệt |
|---|---|---|
| `contracts/openapi/integration-v1.yaml`, `GET /api/v1/invoices/{id}/sync-status` | [SDD §16.12](../sdd/SDD-v2.0.md#1612-integration-status-apis) minh họa `resourceKey`, `desiredVersion`, `desiredState` và `updatedAt` cho giao dịch đã đồng bộ, rồi yêu cầu `NOT_APPLICABLE` trước thanh toán. §17.9 cho phép `paymentId` null trước thanh toán. §21.3 định nghĩa khóa Accounting bằng `paymentId`. | Chốt các trường bắt buộc và nullable hoặc được lược bỏ cho `NOT_APPLICABLE`, cùng nguồn `updatedAt` cho nhánh đó. |
| `contracts/openapi/analytics-v1.yaml`, `GET /api/v1/alerts` | [SDD §16.14](../sdd/SDD-v2.0.md#1614-analytics-apis) chỉ cho ví dụ `evidence` của LOW_CREDITS. §25.3 liệt kê thêm trường cho LOW_CREDITS. §§25.4–25.5 định nghĩa điều kiện của OVERDUE_PAYMENT và INTEGRATION_FAILURE nhưng chưa định nghĩa các trường `evidence` cho hai rule đó. §10 chỉ định cột lưu trữ JSONB. | Chốt schema `evidence` theo từng `ruleCode`, gồm trường bắt buộc và kiểu dữ liệu, để OpenAPI kiểm tra được cả ba loại alert. |

Chưa có ADR xử lý hai mục trên. Diff T-009 chỉ bổ sung bằng chứng này. Chưa tạo OpenAPI canonical và chưa chạy `OpenApiContractTest` hoặc root/module verify cho T-009. Ô T-009 giữ mở. T-010–T-014 chờ chuỗi dependency.

## T-008 — PASS · 2026-11-27

Thêm cấu hình Spring Security cho Gateway, kiểm tra JWT bằng JWKS HTTPS nội bộ và issuer công khai, phân quyền tài liệu S1, CORS theo origin và giới hạn body/tần suất. Compose cấp issuer và CORS qua biến môi trường. Gateway không bật route nghiệp vụ hoặc retry. Thêm nền React/TypeScript/Vite với phiên bản trực tiếp và lockfile, cùng `GatewaySecurityIT`, `GatewayPolicyTest` và fixture lấy token Keycloak.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=GatewaySecurityIT,FoundationSmokeIT" "-Dtest=GatewayPolicyTest" verify` trước implementation | 1 | 1 unit pass, 2 integration pass, 1 failure, 0 skip. Token Student gọi /internal nhận 404 trước bộ lọc, oracle AT-99 yêu cầu 403. |
| `mvnw.cmd -B -ntp -pl apps/gateway -am package` ban đầu | 1 | Spring Framework đã khóa không có `HttpHeaders.containsKey(String)`. Đổi sang `getFirst`. |
| Build Gateway và chạy lại suite mục tiêu | 0 | 1 unit và 3 integration đạt, 0 fail/error/skip. Token thật sai audience 401, Student vào /internal hoặc mang role sai 403, origin lạ 403, body quá 64 KiB 413 và đăng ký thứ 11 bị 429. |
| `npm.cmd install --package-lock-only`, `npm.cmd ci`, `npm.cmd run build` | 0 | Node 22.23.5/npm 10.9.9, TypeScript typecheck và Vite build đạt. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 4 unit và 16 integration đạt, 0 fail/error/skip, gồm hai ca biên body mới. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure verify` | 0 | 4 unit và 16 integration đạt, 0 fail/error/skip. |

AT-23 (role), AT-98, AT-99 và AT-145 được kiểm tra trong phạm vi Gateway S0. Kiểm tra nghiệp vụ và routing tới owner service thuộc T-040. Root và module verify dùng Java 21.0.9, Maven 3.9.11 và Docker Desktop 4.100.1 với kiểm tra biên 65.536 byte, body độ dài không khai báo và kiểm tra thời gian JWT chặt. `docker compose config --quiet` trong fixture Compose đạt ở cả hai suite.

## T-007 — PASS · 2026-11-27

Phạm vi thay đổi gồm `infra/compose/`, Gateway foundation (artifact, TLS và route OIDC), `ComposeSmokeIT`, `RestartPersistenceIT` và fixture `FoundationCompose`. Môi trường Windows 11, Docker Desktop 4.100.1/Engine 29.9.3. Host 16 luồng logic, 34.164.101.120 byte RAM. Docker 16 CPU, 16.672.960.512 byte RAM. Heap JVM và pool ghi trong [version-matrix.md](version-matrix.md).

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=ComposeSmokeIT,RestartPersistenceIT" "-Dtest=ConstitutionMirrorTest" verify` trước implementation | 1 | Hai ca integration đỏ vì profile chỉ có PostgreSQL và RabbitMQ. |
| `mvnw.cmd -B -ntp -pl apps/gateway -am package` | 0 | Đóng gói Gateway bằng Spring Boot 4.1.1. |
| Hai ca Compose sau khi thêm Gateway và Keycloak | 1 | Hook bootstrap RabbitMQ kết nối trước khi Erlang node đăng ký, exit 69. |
| Hai ca Compose sau khi hook chờ node | 1 | `ComposeSmokeIT` đạt. `RestartPersistenceIT` dừng khi Windows làm sai quoting tham số shell mang SQL. Đã đổi fixture sang gửi script qua stdin và truyền dữ liệu theo Base64. |
| Hai ca Compose sau sửa fixture Windows | 0 | 1 unit và 2 integration đạt, 0 fail/error/skip. |
| `mvnw.cmd -B -ntp clean verify` | 0 | 3 unit và 15 integration đạt, 0 fail/error/skip. |
| `mvnw.cmd -B -ntp -pl tests/infrastructure verify` | 0 | 3 unit và 15 integration đạt, 0 fail/error/skip. |

Kiểm tra profile qua `docker compose -f infra/compose/compose.yaml config --quiet` trong fixture đã qua. Discovery qua HTTPS hoạt động với TLS được xác minh, PostgreSQL/RabbitMQ/Keycloak không publish cổng trực tiếp. Ca AT-110 giữ nguyên issuer, giá trị UUID của dòng PostgreSQL và payload message RabbitMQ persistent sau `compose stop` và `compose up --wait` trên cùng volume.

## T-006 — PASS · 2026-11-27

Chủ dự án đã phê duyệt Liquibase riêng cho `keycloak_db`, migration tách khỏi runtime và quyền DML tối thiểu. Đã đồng bộ SDD, hai bản Constitution, AGENTS và Plan theo [ADR bổ sung](../adr/adr-04-keycloak-schema-migration.md). `fc.exe /b .specify\memory\constitution.md specs\constitution.md` trả exit 0.

Thêm `infra/keycloak/` (import realm, entrypoint cho migration/runtime, cấp quyền SQL và hướng dẫn), cùng `KeycloakIT` và fixture OAuth/JWT. Keycloak 26.7.0 chạy trên PostgreSQL 16.11 từ image khóa của S0. Lần kiểm thử đầu cho thấy migration và runtime khởi động được, nhưng probe sau Docker restart giữ cổng cũ. Fixture mới kiểm thử tạo lại Keycloak trên cùng PostgreSQL và chạy lại import. Lần kế tiếp kiểm thử phát hiện cổng TLS mở trước khi discovery sẵn sàng (HTTP 503), nên fixture chờ hostname issuer trả discovery qua TLS trước khi chạy OAuth. Các lượt đó trả exit 1.

Log readiness xác nhận runtime cần `SELECT FOR UPDATE` trên `databasechangeloglock`. Cấp SELECT và UPDATE giới hạn ở cột `locked` cho bảng khóa, còn `databasechangelog` chỉ SELECT. Lượt root `clean verify` tiếp theo chạy 3 unit và 13 integration, một lỗi ở `KeycloakIT` do JWT thiếu `sub`, 0 skip. Realm khai báo mapper `oidc-sub-mapper` trong scope `basic` để kiểm thử lại.

Ngày 2026-11-27, `mvnw.cmd -B -ntp -o -pl tests/infrastructure "-Dit.test=KeycloakIT,FoundationSmokeIT" "-Dtest=ConstitutionMirrorTest" verify` trả exit 0. Một unit và ba integration đạt, 0 skip. Keycloak xác thực PKCE S256 và từ chối plain, ký JWT với issuer chuẩn, audience/role đúng và scope nội bộ chỉ dành cho client được cấp quyền. Scope vượt quyền bị từ chối 400 và sai secret bị từ chối 401. Thay Keycloak container và chạy lại import với mật khẩu đầu vào khác vẫn giữ `sub` và mật khẩu cũ. PostgreSQL từ chối DDL, sửa changelog, đổi vai trò và truy cập chéo DB qua tài khoản runtime.

Root `mvnw.cmd -B -ntp clean verify` trả exit 0. Cả 3 unit và 13 integration đạt, 0 failure/error/skip.

Module verify lần đầu trả exit 1 dù `KeycloakIT` đạt. Ba ca `RabbitTopologyIT` lỗi do Docker trả thông tin cổng rỗng ngay sau restart, khiến fixture giữ cổng AMQP cũ. Fixture cập nhật để chờ đủ ánh xạ cổng, Management API và kết nối AMQP thực trong thời hạn có sẵn. Các assertion topology, persistence và quyền broker giữ nguyên.

Sau sửa fixture, `mvnw.cmd -B -ntp clean verify` và `mvnw.cmd -B -ntp -pl tests/infrastructure verify` đều trả exit 0. Mỗi lệnh chạy 3 unit và 13 integration, 16 pass, 0 failure/error/skip. Java 21.0.9, Maven 3.9.11, Docker Desktop 4.100.1, PostgreSQL 16.11, RabbitMQ 4.1.4 và Keycloak 26.7.0. Đã kiểm chứng các thuộc tính token liên quan AT-23/98/99 trong phạm vi IAM của T-006. HTTP status và authorization của resource server thuộc T-008/T-017/T-040.

## T-006 — BLOCKED · 2026-11-26

Đã đối chiếu trạng thái T-001–T-005 với hồ sơ PASS. Docker Desktop 4.100.1 và Engine Linux 29.9.3 phản hồi qua `docker version` với quyền được cấp (exit 0). Kiểm tra prerequisite bằng PowerShell trả về `specs/s0-s1` (exit 0). Hai bản constitution có cùng SHA-256.

**Xung đột cần chủ dự án quyết định.** SDD §10.1 liệt kê `keycloak_db` trong ma trận và §10.3 quy định chung rằng Flyway sở hữu việc tạo/migrate schema, đồng thời cấm DDL cho tài khoản runtime. Plan §3 giao schema Keycloak cho chính Keycloak. PostgreSQL bootstrap T-004 đã tách `keycloak_migration` và `keycloak_runtime`, chỉ cấp CONNECT/USAGE cho runtime. Keycloak tự quản lý migration qua Liquibase. Quyết định C-14 trong `docs/adr/sdd-v2.0-corrections.md` chỉ xử lý HTTPS issuer, JWKS và DNS. [Tài liệu migration Keycloak](https://www.keycloak.org/docs/26.7.5/upgrading/#migrating-the-database)

Cần xác nhận phạm vi của SDD §10.3 đối với `keycloak_db`. Phương án trình duyệt là áp dụng ngoại lệ Flyway riêng cho Keycloak, chạy migration Liquibase bằng `keycloak_migration` và vận hành bằng `keycloak_runtime` với quyền DML cần thiết. Chưa sửa schema, cấu hình hay baseline. Diff của T-006 chỉ thêm mục bằng chứng này. Chưa chạy `KeycloakIT` hoặc Maven verify cho task, nên AT-23, AT-98 và AT-99 chưa được xác minh ở T-006. Giữ ô T-006 mở. T-007–T-014 chờ dependency.

## T-005 — PASS · 2026-11-26

Thêm `infra/rabbitmq/bootstrap.sh`, cấu hình guest loopback `infra/rabbitmq/30-sdu.conf`, dịch vụ RabbitMQ và volume trong Compose và `RabbitTopologyIT`. Giữ nguyên `definitions.json` sau khi đối chiếu đủ 26 binding với SDD §19. Tách quyền quản trị qua CLI cục bộ, sáu tài khoản runtime theo exchange/routing key/queue và observer chỉ đọc topology qua management.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=RabbitTopologyIT verify` trước implementation | 1 | Ca đỏ ở setup vì broker chưa có topology. |
| `bash -n infra/rabbitmq/bootstrap.sh`, `docker compose -f infra/compose/compose.yaml config --quiet`, đối chiếu topology với SDD | 0 | Cấu hình hợp lệ. 26 binding và 10 queue khớp. |
| `.\mvnw.cmd -B -ntp clean verify` | 0 | 3 unit và 12 integration, 15 pass, 0 fail, 0 error, 0 skip. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure verify` | 0 | 15 pass, 0 fail, 0 error, 0 skip. |

RabbitMQ 4.1.4 và PostgreSQL 16.11 trên Docker Desktop 4.100.1. Xác nhận 10 quorum queue bền, 5 policy DLX, quyền runtime giới hạn, giữ persistent message sau Docker restart (AT-76) và phục hồi cùng message sau mất route DLQ (AT-74). AT-62 xác minh phát hiện binding thiếu. Kiểm chứng publisher chặn event bị ảnh hưởng thuộc T-026. Lượt đầu sau implementation chưa qua vì fixture giữ cổng cũ sau Docker restart và chờ ngắn hơn chu kỳ DLX. Lượt xanh đọc cổng thực sau restart và rút nhịp retry riêng trong fixture, vẫn chờ broker báo lỗi định tuyến và kiểm byte message sau phục hồi.

## T-004 — PASS · 2026-11-26

Thêm `infra/sql/bootstrap.sh`, dịch vụ PostgreSQL nội bộ trong `infra/compose/compose.yaml` và `DatabaseIsolationIT`. `.gitattributes` đặt LF cho shell script. PostgreSQL lấy secret từ file mount. Quyền bootstrap admin, migration owner và runtime được tách. Mỗi runtime role được cấp CONNECT và USAGE trong DB của mình. DML do migration sở hữu cấp theo bảng, theo ADR-04 và SDD §27.7.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dit.test=DatabaseIsolationIT verify` trước implementation | 1 | 3 ca đỏ do role/DB chưa được bootstrap. |
| `bash -n infra/sql/bootstrap.sh` và `docker compose -f infra/compose/compose.yaml config --quiet` | 0 | Script và Compose hợp lệ với image lock và đường dẫn secret được cấp qua môi trường. |
| `.\mvnw.cmd -B -ntp clean verify` | 0 | 3 unit và 7 integration, 10 pass, 0 fail, 0 error, 0 skip. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure verify` | 0 | 10 pass, 0 fail, 0 error, 0 skip. |

PostgreSQL 16.11/RabbitMQ 4.1.4 trên Docker Desktop 4.100.1 của T-003. Test xác nhận 8 DB, 16 role và 24 OID được giữ sau bootstrap lần hai, cùng dữ liệu ghi bằng migration owner. Runtime login đúng DB, bị chặn kết nối chéo và DB quản trị, không có quyền tạo bảng, schema hoặc bảng tạm. AT-102 đạt với Billing runtime bị từ chối ở Enrollment DB. Compose foundation đầy đủ thuộc T-007.

## T-003 — PASS · 2026-11-26

Thay đổi root và tám POM module ứng dụng, `tests/infrastructure/pom.xml`, `VersionPolicyTest`, `PlatformCompatibilityTest`, helper `LockedImages` và cấu hình hai test infrastructure hiện có. Thêm `infra/images.lock.env` và [ma trận phiên bản](version-matrix.md). Bổ sung tiêu chí metrics ở T-026, T-027, T-033 và T-041 theo SDD §28.3. Các module nghiệp vụ hiện có POM, phù hợp ranh giới ADR-01.

| Lệnh | Exit | Kết quả |
|---|---:|---|
| `.\mvnw.cmd -B -ntp -o -pl tests/infrastructure -Dtest=VersionPolicyTest test` trước implementation | 1 | Đúng ca đỏ. Reactor bootstrap chưa có tám module dự kiến. |
| `docker buildx imagetools inspect` cho 5 image và `node.exe --version`, `npm.cmd --version` | 0 | Xác nhận 5 registry manifest digest, Node 22.23.5 và npm 10.9.9. |
| `.\mvnw.cmd -B -ntp org.apache.maven.plugins:maven-help-plugin:3.5.1:effective-pom -Doutput=target/s0-effective-pom.xml` | 0 | Đọc được 10 project gồm root và 9 module. Kiểm tra bản resolved của Boot, Gateway, Camel/CXF, Spring AMQP, Flyway, Hibernate và JDBC. |
| `.\mvnw.cmd -B -ntp clean verify` | 0 | Reactor green. 3 unit test và 4 integration test, 7 pass, 0 fail, 0 error, 0 skip. |
| `.\mvnw.cmd -B -ntp -pl tests/infrastructure verify` | 0 | 7 pass, 0 fail, 0 error, 0 skip. |

Windows 11, Docker Desktop 4.100.1/Engine 29.9.3, Java 21.0.9, Maven 3.9.11. Suite khởi tạo Gateway reactive, Cloud verifier, Camel context và CXF bus theo BOM khóa. Testcontainers khởi động PostgreSQL, RabbitMQ và Ryuk qua digest. AT-110 đầy đủ thuộc T-007. Lần xuất effective POM đầu chỉ ra thiếu version cho artifact CXF core trong BOM starter. Đã chuyển sang starter CXF do BOM quản lý và xác minh lại.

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

## S4 Batch 6 governance exception — 2026-12-14

Project Owner authorized T-087 then T-088 on baseline HEAD `9a0081f`, using T-083–T-086 `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING` as provisional dependencies. This extends Fast-track execution sequencing only. All acceptance criteria, targeted and module gates, real browser/infrastructure checks, traceability and eventual root verification remain mandatory. Healthy-50 recovery is deferred; preserve HikariCP, Moodle fixture correction and Batch 4–5 evidence. Do not run root in this batch instruction, tick T-083–T-088, commit, or advance to T-089/S5. Stop at S4 BATCH 6 TARGETED PASS or BLOCKED. S4 plan/tasks retain the normal root prerequisite wording; this owner instruction is the scoped execution exception, not a normative contract change.

## T-087 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Diff: Camel Integration adds read-only paginated audit projection and GET `/api/v1/integrations/audit`; Integration and Gateway restrict it to SYSTEM_ADMIN. Audit DTO selects only auditId, nullable taskId/eventId, action, outcome, correlationId and createdAt; filter before count/page, order createdAt DESC then auditId DESC. System UI adds task list/detail, filters, persisted attempts, mapping create/edit with If-Match and frozen guard, replay preserving the original key after uncertain results, reconciliation scheduling, dead-message metadata, loading/empty/error/pagination and mobile layout. Existing [operator audit procedure](core-messaging-recovery.md#s4-integration-audit-inspection) was checked against D-07; no separate audit screen or extra mutation added. Files: `integrations/camel-esb/src/main/java/vn/sdu/integration/{adapters/persistence/IntegrationViews.java,api/IntegrationController.java,api/IntegrationSecurity.java}`, `apps/gateway/src/main/java/vn/sdu/gateway/security/S1GatewayRoutes.java`, `apps/web/src/{main.tsx,system/}`, `apps/web/browser/system.spec.ts`, `tests/infrastructure/src/test/java/vn/sdu/infrastructure/{IntegrationGatewayIT.java,WebSystemBrowserIT.java}`.

Test-first: new provider oracle was written before endpoint; initial sandbox run exit 1 at Docker named-pipe access before assertions. Docker Engine 29.9.3 was reachable with test execution permission. System model oracle red on missing module, then green. First module gate failed at Java generic filter type, corrected and rerun green. Provider targeted `IntegrationGatewayIT#exposesRestrictedAuditMetadataWithFiltersAndStableOrder` exit 0, 1/1. Relevant Integration API suite exit 0, 2/2; provider + first browser gate exit 0, 2/2; final `WebSystemBrowserIT` exit 0, 1/1 JUnit/Failsafe and 2/2 Playwright. Final browser asserts real Keycloak login, Gateway and Integration task state, audit DTO restrictions, Finance 403/direct-route denial, and 202 reconcile with persisted success audit at Integration application boundary. `-pl integrations/camel-esb,apps/gateway clean verify` exit 0; Gateway unit 1/1, Camel ESB compiled/repackaged. `npm.cmd ci`, `npm.cmd test` 16/16, `npm.cmd run build` exit 0. No test skipped. Logs: [provider](../../logs/s4-batch-6/t087-provider.log), [API suite](../../logs/s4-batch-6/t087-integration-api.log), [browser gate](../../logs/s4-batch-6/t087-browser-final.log), [Playwright](../../logs/s4-batch-6/t087-browser/playwright.log).

Trace FR-S4-08/10/14/15, SC-S4-03, S4-D07, SDD §§16.13/26.5/27.9; backend replay/stale/mapping invariants retain prior T-071 oracle and current IntegrationApiIT. Environment Windows, JDK 21, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0, pinned Chromium. Root verify pending by Batch 6 instruction; checkbox remains `[ ]`. Next task T-088 under the owner-approved provisional dependency exception.

## T-088 — IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING

Diff: shared Analytics Dashboard/Alerts route in `apps/web/src/{main.tsx,navigation.ts,analytics/}` for Academic, Finance and System roles; reuses Academic term list and the T-086 Finance/System term-options provider. Typed Analytics DTOs preserve optional sections, freshnessStatus, snapshotComplete, asOf, role-visible metrics, OPEN/RESOLVED filters, severity/status and rule-specific evidence. Missing section renders an explicit unavailable message, never a fabricated zero. Only D-08 financial aggregate strings use `BigInt` for exact vi-VN formatting; single-invoice evidence retains its approved numeric form. Browser fixtures/oracles: `apps/web/browser/analytics-{fresh,stale,finance}.spec.ts`, `tests/infrastructure/src/test/java/vn/sdu/infrastructure/WebAnalyticsBrowserIT.java`, narrow `FoundationCompose` constructor for Analytics Gateway routing.

Test-first: analytics model oracle red on absent module, then green. First browser run failed before UI at observer credential setup order; second reached Messaging and failed at a non-existent service-specific exchange; third reached baseline and failed because the operational sample singleton already existed; fourth passed Fresh 3/3 but STALE sample was refreshed by the live observer. Fixture corrections kept the same product assertions: start S4 observer before broker, publish through canonical domain exchange, update the existing sample, and retain a controlled unresolved recovery gap for STALE. No Analytics production code, contract, acceptance threshold or expected amount changed. Final browser run `-pl tests/infrastructure -Dit.test=WebAnalyticsBrowserIT test-compile failsafe:integration-test@infrastructure-integration-tests failsafe:verify@infrastructure-integration-tests` exit 0, JUnit/Failsafe 1/1, Playwright 6/6 (Fresh/AT-141 4, STALE 1, D-08 Finance 1), zero failure/error/skip. It uses real Keycloak, Catalog/term-options, Gateway, Analytics, PostgreSQL and RabbitMQ. AT-141 fixture publishes FAILED v4, SUCCESS v5, then FAILED v4 with a new event ID; Analytics receipt is IGNORED_STALE, browser/API show latest SUCCESS, failedTasks=0, RESOLVED alert and retained statusVersion 4. Student direct route and API 403, Academic/Finance/System sections and filters, unobserved INCOMPLETE, operational-gap STALE, live FRESH, snapshotComplete API/UI parity, pagination state, and exact `"9382499223688525"` JSON string/`9.382.499.223.688.525 ₫` render were observed. Browser baseline/gap rows are controlled test fixtures for presentation; T-082 retains the separate real archive coverage certification evidence.

Gates: `npm.cmd ci` exit 0; final `npm.cmd test` exit 0, 18/18; `npm.cmd run build` exit 0; `-pl services/analytics clean verify` exit 0, 8/8 unit; `git diff --check` exit 0. Environment Windows, JDK 21, Docker Engine 29.9.3, PostgreSQL 16.11, RabbitMQ 4.1.4, Keycloak 26.7.0, pinned Chromium. Evidence: [final browser gate](../../logs/s4-batch-6/t088-browser-final.log), [Fresh/AT-141](../../logs/s4-batch-6/t088-browser/analytics-fresh.spec.ts.log), [STALE](../../logs/s4-batch-6/t088-browser/analytics-stale.spec.ts.log), [Finance D-08](../../logs/s4-batch-6/t088-browser/analytics-finance.spec.ts.log), [Analytics module](../../logs/s4-batch-6/t088-analytics-module.log), [npm ci](../../logs/s4-batch-6/web-npm-ci-final.log), [web unit](../../logs/s4-batch-6/web-unit-final.log), [web build](../../logs/s4-batch-6/web-build-final.log). Trace FR-S4-07/08/10/12/13/14, SC-S4-02/03, S4-D06/D08, AT-141 browser/UI. Root verification remains pending by owner instruction; checkbox `[ ]`. End S4 Batch 6 here; do not start T-089/S5.
