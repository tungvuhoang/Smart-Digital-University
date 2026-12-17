
# SOFTWARE DESIGN DOCUMENT
# SMART DIGITAL UNIVERSITY — SDU
# Implementation-Ready Architecture Baseline

---

## 0. Document Control

| Attribute | Value |
|---|---|
| Project | Smart Digital University |
| Project Type | Project 3 |
| Document | Software Design Document |
| Version | 2.0 |
| Architecture Status | Approved Design Baseline |
| Implementation Status | Not Implemented |
| Development Methodology | Spec-driven Development |
| Coding Agent | OpenAI Codex |
| Deployment Target | Single-node Docker Compose |
| Development Environment | Windows 11, VS Code, Docker Desktop |
| Architecture Style | Domain-oriented Microservices |
| Integration Style | Event-driven Architecture and Apache Camel ESB |
| Verification Status | Pending Implementation and Automated Verification |

### 0.1. Document Authority

Tài liệu này thay thế toàn bộ SDD phiên bản trước.

Project Owner approved the [S3 design amendments](../adr/sdd-v2.0-s3-camel-esb-decisions.md) on 2026-12-06 and the [S4 design amendments S4-D01–D09](../adr/sdd-v2.0-s4-analytics-frontend-decisions.md) on 2026-12-12.

Tài liệu đã hợp nhất:

- Các quyết định kiến trúc ADR-01 đến ADR-10.
- Các quyết định thiết kế FD-01 đến FD-124 đã được phê duyệt.
- Các bất biến nghiệp vụ NV-01 đến NV-24.
- Các yêu cầu chức năng và phi chức năng.
- Các API contracts công khai và nội bộ.
- Các event contracts.
- Data ownership và database constraints.
- Transaction boundaries và concurrency control.
- Moodle REST Web Services contract.
- Legacy Accounting SOAP/WSDL/XSD contract.
- Distributed failure recovery.
- Security requirements.
- Acceptance tests gốc và các acceptance tests bổ sung.
- Implementation roadmap và release gates.

Các từ khóa quy phạm:

- MUST: Yêu cầu bắt buộc.
- MUST NOT: Hành vi bị cấm.
- SHOULD: Khuyến nghị mặc định.
- MAY: Tùy chọn được phép trong phạm vi xác định.

Coding agent MUST NOT tự ý:

- Thay đổi kiến trúc đã phê duyệt.
- Thêm microservice.
- Thêm endpoint nghiệp vụ không được đặc tả.
- Thêm domain event không được đặc tả.
- Thay đổi transaction boundary.
- Thay đổi business invariant.
- Thay đổi database ownership.
- Tạo business rule dựa trên suy đoán.
- Bỏ qua acceptance test để hoàn thành implementation.
- Thay thế Moodle thật bằng mock trong acceptance tests yêu cầu tích hợp thật.
- Tuyên bố implementation thành công khi chưa kiểm thử.

Nếu phát hiện mâu thuẫn giữa SRS, SDD, ADR, OpenAPI, AsyncAPI, JSON Schema, WSDL hoặc XSD, coding agent MUST dừng phần implementation bị ảnh hưởng và báo cáo conflict.

Không được tự giải quyết conflict bằng cách âm thầm thay đổi contract.

Các contract machine-readable được tạo từ baseline này phải bảo toàn đầy đủ các kiểu dữ liệu, field, constraint, HTTP status và semantics được định nghĩa.

---

# 1. System Overview

## 1.1. System Name

Smart Digital University — SDU.

Tên tiếng Việt: Nền tảng Đại học số thông minh.

## 1.2. System Objectives

Hệ thống hỗ trợ quản lý đăng ký học phần, học phí, tích hợp hệ thống ngoài và cảnh báo nghiệp vụ thông minh.

Các mục tiêu chính:

1. Cho phép sinh viên xem thông tin học kỳ, môn học và lớp học phần.
2. Cho phép sinh viên đăng ký và hủy đăng ký học phần.
3. Bảo đảm tính toàn vẹn dữ liệu khi có concurrent requests.
4. Không vượt quá sức chứa của lớp.
5. Không đăng ký trùng môn hoặc trùng lịch học.
6. Không vượt quá giới hạn tín chỉ.
7. Tính học phí dựa trên dữ liệu đăng ký cuối kỳ.
8. Hỗ trợ thanh toán mô phỏng.
9. Đồng bộ ghi danh và hủy ghi danh với Moodle thật.
10. Đồng bộ thanh toán với Legacy Accounting SOAP Simulator.
11. Duy trì khả năng phục hồi khi RabbitMQ hoặc hệ thống ngoài gặp sự cố.
12. Cung cấp dashboard và cảnh báo dựa trên rule.
13. Chứng minh vai trò của ESB trong tích hợp các giao thức không đồng nhất.
14. Cung cấp môi trường demo có khả năng tái hiện.
15. Hỗ trợ triển khai từng phần bằng AI coding agent dựa trên contract.

## 1.3. Architectural Principles

- Database per service.
- Domain-oriented service boundaries.
- Contract-first development.
- Explicit transaction boundaries.
- Eventual consistency.
- At-least-once message delivery.
- Idempotent business effects.
- Immutable published snapshots.
- Explicit lifecycle management.
- No distributed database transaction.
- External integration independence.
- Defense in depth.
- Automated verification.

## 1.4. In Scope

MVP bao gồm:

- Student identity mapping.
- Student profile.
- Student ACTIVE/INACTIVE status.
- Academic term management.
- Course management.
- Section management.
- Section publishing.
- Registration term preparation.
- Registration opening and closing.
- Course registration.
- Course cancellation.
- Seat management.
- Credit management.
- Schedule conflict detection.
- Draft invoice generation.
- Final invoice reconciliation.
- Invoice issuance.
- Simulated payment.
- Moodle enrolment synchronization.
- Moodle unenrolment synchronization.
- Legacy SOAP payment synchronization.
- Integration mapping.
- Integration task monitoring.
- Retry and replay.
- Dead-message inspection.
- Rule-based alerts.
- Administrative dashboard.
- Authentication and authorization.
- Audit logging.
- Docker Compose deployment.
- Automated functional, integration and performance tests.

## 1.5. Out of Scope

MVP MUST NOT triển khai:

- AI/ML prediction.
- Large Language Model integration.
- Prerequisite course checking.
- Grade management.
- Transcript management.
- Degree audit.
- Curriculum optimization.
- Timetable optimization.
- Weekly alternating schedules.
- Makeup-class schedules.
- Cross-term schedule conflict detection.
- Real banking integration.
- Real payment gateway.
- Partial payment.
- Refund.
- Invoice adjustment after issuance.
- Credit note.
- Reopening a closed registration term.
- Changing an externally used Moodle mapping.
- Automatic Moodle account provisioning.
- Automatic Moodle course provisioning.
- Multi-tenant university architecture.
- Kubernetes.
- Kafka.
- Redis distributed locking.
- Service mesh.
- Distributed transaction coordinator.
- Two-phase commit.
- Production high availability.
- Multi-region deployment.

---

# 2. Functional Requirements

## 2.1. Student Requirements

| ID | Requirement |
|---|---|
| FR-STU-01 | Sinh viên đăng nhập thông qua Keycloak. |
| FR-STU-02 | Sinh viên xem profile của chính mình. |
| FR-STU-03 | Student Service quản lý mapping giữa Keycloak identity và studentId. |
| FR-STU-04 | Student Service cung cấp eligibility API. |
| FR-STU-05 | Chỉ sinh viên ACTIVE tại thời điểm eligibility check được tạo registration mới. |
| FR-STU-06 | Sinh viên INACTIVE vẫn được hủy registration của chính mình trong registration window. |
| FR-STU-07 | Thay đổi trạng thái sinh viên không tự động hủy registration đã tồn tại. |

## 2.2. Catalog Requirements

| ID | Requirement |
|---|---|
| FR-CAT-01 | Academic Admin tạo và chỉnh sửa học kỳ khi còn DRAFT. |
| FR-CAT-02 | Academic Admin tạo và chỉnh sửa môn học. |
| FR-CAT-03 | Academic Admin tạo và chỉnh sửa section khi còn DRAFT và kỳ chưa khóa manifest. |
| FR-CAT-04 | Academic Admin publish section. |
| FR-CAT-05 | Metadata nghiệp vụ của section được đóng băng khi PUBLISHED. |
| FR-CAT-06 | Catalog chuẩn bị immutable term manifest. |
| FR-CAT-07 | Catalog phối hợp với Billing để freeze fee policy. |
| FR-CAT-08 | Catalog gửi lệnh mở kỳ tới Enrollment. |
| FR-CAT-09 | Catalog gửi lệnh đóng kỳ tới Enrollment. |
| FR-CAT-10 | Catalog hiển thị registration lifecycle được xác nhận bởi Enrollment. |

## 2.3. Enrollment Requirements

| ID | Requirement |
|---|---|
| FR-ENR-01 | Enrollment nhận và lưu immutable section snapshots. |
| FR-ENR-02 | Enrollment chỉ chuyển kỳ sang READY khi manifest đầy đủ và hợp lệ. |
| FR-ENR-03 | Enrollment sở hữu authoritative registration lifecycle. |
| FR-ENR-04 | Sinh viên đăng ký lớp trong registration window. |
| FR-ENR-05 | Sinh viên hủy registration ACTIVE trong registration window. |
| FR-ENR-06 | Registration thành công không vượt sức chứa. |
| FR-ENR-07 | Registration thành công không trùng môn hoặc lịch. |
| FR-ENR-08 | Tổng tín chỉ ACTIVE không vượt 24. |
| FR-ENR-09 | Registration command hỗ trợ idempotency. |
| FR-ENR-10 | Registration và cancellation sử dụng transaction đồng nhất với counters và outbox. |
| FR-ENR-11 | Enrollment tự động đóng kỳ khi hết registration window. |
| FR-ENR-12 | Enrollment cung cấp immutable final registration snapshot sau closing. |
| FR-ENR-13 | Sinh viên được đăng ký lại bằng registrationId mới sau khi hủy. |

## 2.4. Billing Requirements

| ID | Requirement |
|---|---|
| FR-BIL-01 | Finance Admin cấu hình fee policy trước khi freeze. |
| FR-BIL-02 | Billing tạo DRAFT invoice từ Enrollment events. |
| FR-BIL-03 | Billing hỗ trợ reconciliation với final registration snapshot. |
| FR-BIL-04 | Billing phát hành ISSUED invoice sau khi kỳ CLOSED. |
| FR-BIL-05 | Billing không phát hành hóa đơn có tổng tiền bằng 0. |
| FR-BIL-06 | DRAFT invoice rỗng chuyển VOID sau finalization. |
| FR-BIL-07 | Finance Admin thực hiện simulated payment. |
| FR-BIL-08 | Mỗi invoice có tối đa một payment. |
| FR-BIL-09 | Invoice ISSUED và PAID không thay đổi line items hoặc amount. |
| FR-BIL-10 | PaymentRecorded event được ghi cùng payment transaction. |
| FR-BIL-11 | Finalization có thể resume sau khi service restart. |

## 2.5. Integration Requirements

| ID | Requirement |
|---|---|
| FR-INT-01 | Apache Camel tiếp nhận domain events từ RabbitMQ. |
| FR-INT-02 | Camel chuyển đổi Enrollment events thành Moodle form-encoded requests. |
| FR-INT-03 | Camel chuyển đổi PaymentRecorded events thành SOAP XML. |
| FR-INT-04 | External calls được thực hiện bởi durable database-backed workers. |
| FR-INT-05 | Integration duy trì latest desired state theo logical resource. |
| FR-INT-06 | Integration hỗ trợ bounded retry và circuit breaker. |
| FR-INT-07 | Integration hỗ trợ audited replay. |
| FR-INT-08 | Integration không replay command lỗi thời. |
| FR-INT-09 | Integration hỗ trợ reconciliation với hệ thống ngoài. |
| FR-INT-10 | Integration công bố trạng thái đồng bộ độc lập với core business state. |
| FR-INT-11 | Mapping đã được sử dụng cho remote mutation là bất biến. |
| FR-INT-12 | Integration hỗ trợ kiểm tra và lưu dead messages. |

## 2.6. Analytics Requirements

| ID | Requirement |
|---|---|
| FR-ANA-01 | Analytics xây dựng projections từ domain events. |
| FR-ANA-02 | Analytics đánh giá cảnh báo tín chỉ thấp sau closing. |
| FR-ANA-03 | Analytics nhận diện sinh viên có 0 tín chỉ. |
| FR-ANA-04 | Analytics phát hiện học phí quá hạn bằng scheduler. |
| FR-ANA-05 | Analytics cập nhật cảnh báo khi payment được ghi nhận. |
| FR-ANA-06 | Analytics phát hiện integration failure. |
| FR-ANA-07 | Dashboard cung cấp asOf và freshness status. |
| FR-ANA-08 | Analytics không được dùng làm source-of-truth cho Enrollment hoặc Billing. |

---

# 3. Architecture Decision Records

The [T-002 approval record](../adr/sdd-v2.0-corrections.md) traces implementation clarifications to the existing decisions and invariants.

## ADR-01 — Domain Service Boundaries

Status: ACCEPTED.

Hệ thống có đúng năm domain microservices:

1. Student Service.
2. Catalog Service.
3. Enrollment Service.
4. Billing Service.
5. Analytics Service.

Các ứng dụng hỗ trợ:

- React Web UI.
- API Gateway.
- Keycloak.
- Apache Camel Integration Layer.
- RabbitMQ.
- PostgreSQL.
- Moodle.
- Legacy Accounting SOAP Simulator.

Apache Camel không phải domain microservice thứ sáu.

Integration Layer MUST NOT sở hữu logic đăng ký hoặc học phí.

## ADR-02 — Synchronous and Asynchronous Communication

Status: ACCEPTED.

REST được sử dụng cho:

- Truy vấn dữ liệu authoritative.
- Identity mapping.
- Student eligibility.
- Term lifecycle commands.
- Fee policy freeze.
- Final registration snapshot.
- Resource ownership verification.

RabbitMQ được sử dụng cho:

- Domain event propagation.
- Read model updates.
- Billing projections.
- Analytics projections.
- External integration triggers.
- Integration status updates.

Không chuyển toàn bộ internal REST communication qua ESB.

## ADR-03 — Enterprise Service Bus

Status: ACCEPTED.

Apache Camel kết hợp Spring Boot làm Integration Layer.

ESB chịu trách nhiệm:

- Message routing.
- Protocol adaptation.
- Format mediation.
- JSON-to-form mapping.
- JSON-to-SOAP XML mapping.
- Durable integration tasks.
- Retry.
- Replay.
- External reconciliation.
- Integration audit.

ESB MUST NOT:

- Sửa registration.
- Sửa invoice.
- Sửa payment.
- Thay đổi seat counter.
- Thay đổi credit counter.
- Truy cập trực tiếp database của domain service khác.

## ADR-04 — Database Ownership

Status: ACCEPTED.

Mỗi service sở hữu database riêng.

MVP được phép sử dụng một PostgreSQL instance chứa nhiều logical databases.

Mỗi database có runtime credentials riêng và migration credentials riêng.

Không có:

- Cross-database foreign key.
- Cross-database JOIN.
- Shared domain table.
- Shared JPA entity.
- Direct write into another service database.

Stable UUID được sử dụng để tham chiếu giữa các service.

## ADR-05 — Transactional Messaging

Status: ACCEPTED.

Hệ thống sử dụng:

- Transactional Outbox.
- Transactional Inbox.
- Publisher confirms.
- Mandatory publishing.
- Durable quorum queues.
- Persistent messages.
- Manual consumer acknowledgement.
- Stable event IDs.
- Aggregate versioning.
- Canonical payload hashes.

Delivery semantics: at-least-once.

Business effects phải idempotent.

Không tuyên bố distributed exactly-once delivery.

## ADR-06 — Immutable Catalog Snapshots

Status: ACCEPTED.

Section metadata được đóng băng ngay tại PUBLISHED.

Enrollment sở hữu:

- Immutable section projection.
- Seat ledger.
- Student term credit counter.
- Enrollment pair version.
- Authoritative registration lifecycle.

Term manifest và registration window trở thành bất biến khi quá trình preparation được xác lập.

Không sửa published section hoặc thêm section sau khi term manifest được khóa.

## ADR-07 — Billing After Registration Closing

Status: ACCEPTED.

Draft invoice có thể được cập nhật trong thời gian đăng ký.

Invoice chỉ được phát hành sau:

1. Enrollment xác nhận CLOSED.
2. Closing barrier hoàn thành.
3. Final registration snapshot được xác minh.
4. Invoice reconciliation hoàn thành.

Payment chỉ được ghi nhận khi invoice ISSUED.

MVP không hỗ trợ refund.

## ADR-08 — External System Integration

Status: ACCEPTED.

Moodle là test instance thật.

Legacy Accounting là SOAP simulator độc lập, có:

- WSDL.
- XSD.
- SOAP endpoint.
- Database riêng.
- Idempotent ledger.
- Payment status query.

Không mô tả Legacy Accounting Simulator là ERP production thật.

## ADR-09 — Explainable Intelligence

Status: ACCEPTED.

Yếu tố thông minh của hệ thống là rule-based analytics.

MVP cung cấp ba rule:

- LOW_CREDITS.
- OVERDUE_PAYMENT.
- INTEGRATION_FAILURE.

Mỗi alert phải có evidence và ruleVersion.

Không tuyên bố sử dụng AI/ML.

## ADR-10 — Deployment

Status: ACCEPTED.

Docker Compose single-node được sử dụng cho development và demo.

Hệ thống MUST hỗ trợ:

- Persistent volumes.
- Restart policies.
- Health checks.
- Readiness checks.
- Reproducible bootstrap.
- Database migration.
- RabbitMQ topology provisioning.
- Keycloak realm provisioning.
- Backup and restore documentation.

Không tuyên bố production HA hoặc zero downtime.

---

# 4. Logical Architecture

```mermaid
flowchart TB

    USER[Student and Admin Users]
    WEB[React TypeScript Web]
    IAM[Keycloak]
    GW[Spring Cloud Gateway]

    USER --> WEB
    WEB <-->|OIDC Authorization Code PKCE| IAM
    WEB -->|HTTPS REST| GW
    GW -.->|JWT Verification| IAM

    subgraph DOMAIN[Five Domain Microservices]
        STU[Student Service]
        CAT[Catalog Service]
        ENR[Enrollment Service]
        BIL[Billing Service]
        ANA[Analytics Service]
    end

    GW --> STU
    GW --> CAT
    GW --> ENR
    GW --> BIL
    GW --> ANA
    GW --> ESB

    ENR -->|Identity and Eligibility REST| STU
    CAT -->|Freeze Fee Policy REST| BIL
    CAT -->|Open Close Registration REST| ENR
    BIL -->|Final Registration Snapshot REST| ENR
    ANA -->|Final Registration Snapshot REST| ENR
    ANA -->|Student Cohort REST| STU

    STU --> STUDB[(student_db)]
    CAT --> CATDB[(catalog_db)]
    ENR --> ENRDB[(enrollment_db)]
    BIL --> BILDB[(billing_db)]
    ANA --> ANADB[(analytics_db)]

    MQ[RabbitMQ Domain Event Exchange]

    STU -->|Outbox| MQ
    CAT <-->|Outbox and Inbox| MQ
    ENR <-->|Outbox and Inbox| MQ
    BIL <-->|Outbox and Inbox| MQ
    MQ -->|Inbox| ANA

    subgraph INTEGRATION[Apache Camel Integration Layer]
        ESB[Event Ingestion and Management APIs]
        WORKER[Durable Integration Workers]
        ESBDB[(integration_db)]
        ESB --> ESBDB
        WORKER --> ESBDB
    end

    MQ <-->|Inbox and Outbox| ESB

    ESB -->|Ownership REST| ENR
    ESB -->|Ownership REST| BIL
    ESB -->|Identity REST| STU

    WORKER -->|REST Form Encoded| MOODLE[Moodle Test Instance]
    WORKER -->|SOAP XML| LEGACY[Legacy Accounting Simulator]

    MOODLE --> MDB[(Moodle Database)]
    LEGACY --> LDB[(legacy_accounting_db)]
    IAM --> KDB[(keycloak_db)]
```

## 4.1. Component Responsibilities

| Component | Responsibility | Prohibited Responsibility |
|---|---|---|
| Web UI | Presentation, user interaction, form validation | Authoritative business validation |
| API Gateway | Routing, JWT verification, CORS, rate limiting | Enrollment or Billing transactions |
| Student | Identity, student profile, eligibility | Seat or invoice ownership |
| Catalog | Terms, courses, section metadata, preparation | Authoritative registration state or seat counter |
| Enrollment | Registration, seats, credits, closing snapshot | Payment or Moodle mutation |
| Billing | Fee policy, invoices, payments | Registration modification |
| Analytics | Projection and rule-based alerts | Authoritative business decisions |
| Integration | External mapping, delivery, retry, reconciliation | Domain state mutation |
| RabbitMQ | Asynchronous event delivery | Business rule execution |
| Moodle | External learning enrolment | Authoritative SDU registration |
| Legacy Accounting | External payment ledger | Authoritative SDU payment |

## 4.2. Synchronous Dependency Rules

Synchronous service-to-service calls MUST have:

- Explicit timeout.
- Service token.
- Correlation ID.
- Explicit failure mapping.
- Bounded resource usage.

Remote calls MUST NOT occur while holding Enrollment business locks or Billing invoice locks.

Long-running cross-service workflows use persisted orchestration state.

No service may assume that a remote timeout proves the remote operation did not happen.

---

# 5. Technology Stack

| Component | Technology |
|---|---|
| Programming Language | Java 21 LTS |
| Backend Framework | Spring Boot |
| Gateway | Spring Cloud Gateway |
| Integration | Apache Camel Spring Boot |
| SOAP Integration | Apache Camel CXF |
| Database | PostgreSQL |
| Database Migration | Flyway for SDU application databases, Keycloak bundled Liquibase for `keycloak_db` |
| Persistence | Spring Data JPA and explicit SQL/JDBC for locking-sensitive operations |
| Messaging | RabbitMQ |
| Messaging Client | Spring AMQP |
| IAM | Keycloak |
| Authorization | OAuth 2.0 and OpenID Connect |
| Frontend | React |
| Frontend Language | TypeScript |
| Frontend Build | Vite |
| Backend Build | Maven Wrapper |
| Frontend Package Management | npm and package-lock.json |
| REST Contract | OpenAPI 3.1 |
| Event Contract | AsyncAPI 3.0 and JSON Schema Draft 2020-12 |
| SOAP Contract | WSDL 1.1 and XSD 1.0 |
| Containerization | Docker |
| Local Deployment | Docker Compose |
| Backend Tests | JUnit 5 |
| Infrastructure Tests | Testcontainers |
| Frontend E2E | Playwright |
| Performance Tests | k6 |
| Observability | Spring Boot Actuator and structured JSON logs |
| Optional Monitoring | Prometheus and Grafana |

## 5.1. Dependency Version Policy

Java major version is fixed at 21.

Moodle compatibility target is Moodle 4.5 LTS Web Services.

Exact dependency versions MUST be locked during S0 in:

- Root Maven dependency management.
- Spring Boot BOM.
- Spring Cloud BOM.
- Camel Spring Boot BOM.
- Maven Wrapper configuration.
- package-lock.json.
- Docker Compose image definitions.
- docs/runbooks/version-matrix.md.

Version selection MUST satisfy the official compatibility matrix.

Spring Boot, Spring Cloud and Camel MUST NOT be independently upgraded without compatibility verification.

Docker images MUST use explicit version tags and verified image digests.

Forbidden:

- Docker image tag latest.
- Maven dependency version ranges.
- Unlocked npm dependency resolution in CI.
- Runtime dependency downloading without reproducible configuration.

S0 MUST fail if version pinning or compatibility verification is incomplete.

The architecture does not claim that an untested dependency combination is compatible.

---

# 6. User Roles and Authorization

## 6.1. Roles

### STUDENT

Permissions:

- Read own profile.
- Read available academic terms.
- Read published sections.
- Read section availability.
- Create own registration.
- Cancel own registration.
- Read own registrations.
- Read own invoices.
- Read own Moodle synchronization status.

Restrictions:

- Cannot register for another student.
- Cannot cancel another student's registration.
- Cannot change student status.
- Cannot configure fee policies.
- Cannot issue invoices.
- Cannot record payments.
- Cannot replay integration tasks.

### ACADEMIC_ADMIN

Permissions:

- Manage draft terms.
- Manage courses.
- Manage draft sections.
- Publish sections.
- Prepare registration terms.
- Open registration.
- Trigger closing.
- Read registration lifecycle.
- Read academic dashboard and LOW_CREDITS alerts.

Restrictions:

- Cannot modify frozen section metadata.
- Cannot modify seat or credit counters directly.
- Cannot reopen closed terms.
- Cannot record payments.
- Cannot modify fee policy.

### FINANCE_ADMIN

Permissions:

- Configure fee policy before freeze.
- Trigger invoice finalization.
- Inspect finalization status.
- Read invoices.
- Record simulated payment.
- Read Accounting synchronization status.
- Read financial dashboard and OVERDUE_PAYMENT alerts.

Restrictions:

- Cannot modify registration.
- Cannot modify seat counters.
- Cannot change issued invoice amounts.
- Cannot create refunds or partial payments.

### SYSTEM_ADMIN

Permissions:

- Inspect integration tasks.
- Inspect external mappings.
- Create or correct eligible mappings.
- Replay eligible integration tasks.
- Trigger reconciliation.
- Inspect dead messages.
- Read integration dashboard and integration alerts.
- Inspect integration audit.

Restrictions:

- Cannot create or cancel registration through ESB.
- Cannot create or modify core payments through ESB.
- Cannot bypass desired-state version checks.
- Cannot modify mappings after external mutation may have occurred.
- Cannot replay stale tasks.

## 6.2. Identity Mapping

Student Service owns the mapping:

(issuer, subject) -> studentId.

The identity key consists of:

- JWT iss claim.
- JWT sub claim.

Email, username and studentCode MUST NOT be used as identity keys.

Student identity mappings are provisioned by idempotent bootstrap procedures in MVP.

No public API is provided for changing identity mappings.

Keycloak subject identifiers MUST remain stable across ordinary application restarts.

## 6.3. Authentication

Web uses:

- Authorization Code Flow.
- PKCE S256.
- Public OIDC client.
- Access token in browser memory.
- No embedded client secret.

Each backend service independently validates:

- JWT signature.
- Issuer.
- Audience.
- Expiration.
- Not-before timestamp.
- Required roles.
- Resource ownership.

Gateway validation does not replace service-level validation.

Use one configured HTTPS issuer for browser and container clients. Use internal DNS or an explicit JWKS URI override where necessary. Validate the same JWT issuer on both paths.

## 6.4. Service Authentication

Internal endpoints require OAuth 2.0 client credentials.

Each service has a distinct Keycloak confidential client.

Service tokens MUST have:

- Approved issuer.
- Service-specific audience.
- Required internal scope.
- Valid expiration.
- Authorized service identity.

Example scopes:

| Scope | Authorized Caller |
|---|---|
| student.identity.read | Enrollment, Billing, Analytics, Integration |
| student.eligibility.read | Enrollment |
| student.cohort.read | Analytics |
| billing.fee-policy.read | Catalog |
| billing.fee-policy.freeze | Catalog |
| enrollment.term.manage | Catalog |
| enrollment.term.read | Catalog, Billing, Analytics |
| enrollment.snapshot.read | Billing, Analytics |
| enrollment.ownership.read | Integration |
| billing.ownership.read | Integration |

Student user tokens MUST NOT authorize internal API access.

HTTP headers supplied by clients MUST NOT establish identity or authorization.

---

# 7. Business Invariants

## NV-01 — Capacity Integrity

For every section:

0 <= usedSeats <= capacity.

usedSeats equals the number of ACTIVE registrations for that section.

Enrollment Service owns enforcement.

## NV-02 — Registration Uniqueness

A student MUST NOT have:

- More than one ACTIVE registration for the same section.
- More than one ACTIVE registration for the same course in the same term.

courseId is the authoritative course identifier.

courseCode is display metadata.

## NV-03 — Credit Limit

For every student and term:

0 <= activeCredits <= 24.

activeCredits equals the sum of credits for all ACTIVE registrations of the student in the term.

The limit is fixed at 24 for MVP.

Changing it requires a baseline revision and database migration.

## NV-04 — Schedule Integrity

A student MUST NOT have overlapping ACTIVE section schedules within the same term.

Two weekly slots overlap when:

- Their dayOfWeek values are equal.
- First.startTime < Second.endTime.
- Second.startTime < First.endTime.

Intervals use half-open semantics:

[startTime, endTime).

Adjacent intervals are not conflicts.

## NV-05 — Eligibility Snapshot

A new registration requires a successful Student eligibility response indicating ACTIVE.

Enrollment stores:

- studentStatusVersion.
- eligibilityCheckedAt.

Eligibility evidence MUST be no older than five seconds at the authoritative registration decision point.

MVP eligibility semantics are snapshot-based, not distributed commit-time consistency.

A subsequent Student status change does not invalidate an already accepted registration transaction.

Existing registrations are not automatically canceled when a student becomes INACTIVE.

An INACTIVE student MAY cancel an existing registration within the allowed window.

## NV-06 — Registration Window

Registration and cancellation are permitted only when:

- Enrollment term lifecycle is OPEN.
- registrationOpenAt <= decisionTime.
- decisionTime < registrationCloseAt.

The decision time is obtained from the PostgreSQL server using clock_timestamp() after required locks are acquired.

An accepted transaction may commit after registrationCloseAt.

The closing barrier MUST include its committed result.

## NV-07 — Immutable Metadata

Published section metadata is immutable.

Fields include:

- termId.
- courseId.
- courseCode snapshot.
- credits.
- capacity.
- scheduleSlots.

Prepared term registration metadata is immutable.

Published sections and prepared terms are not reopened or edited in MVP.

## NV-08 — Invoice Reconciliation

Invoice issuance requires:

- Enrollment lifecycle CLOSED.
- Valid closureId.
- Complete final registration snapshot.
- Valid frozen fee policy.
- Successful snapshot verification.
- Exact invoice line reconciliation.

## NV-09 — Payment Uniqueness

Only ISSUED invoices can receive payment.

Each invoice has at most one payment.

Payment creation, invoice PAID transition and PaymentRecorded outbox insertion occur in the same transaction.

## NV-10 — No Refund

Registration cancellation is forbidden after closing.

Issued invoices cannot be modified.

Payment occurs only after issuance.

Refund and invoice adjustment are not supported.

## NV-11 — Event Ordering

Duplicate events MUST NOT duplicate business effects.

Older aggregate versions MUST NOT overwrite newer aggregate states.

Equal versions with conflicting state content MUST be quarantined.

## NV-12 — External Failure Independence

Moodle or Legacy Accounting failures MUST NOT roll back committed core transactions.

Core state and synchronization state are independent.

## NV-13 — Readiness

A term cannot transition to READY until:

- The immutable manifest exists.
- All expected section snapshots exist.
- Snapshot hashes match.
- All seat ledgers exist.
- Frozen fee policy evidence exists.
- Registration window is valid.

## NV-14 — Closing Barrier

The term closing transaction MUST wait for all registration and cancellation transactions holding the term shared lock.

CLOSED MUST NOT become visible before those transactions complete.

## NV-15 — Counter Consistency

Seat and credit counters MUST match authoritative ACTIVE registration rows after every successful write transaction.

## NV-16 — Invoice Immutability

Once an invoice is ISSUED or PAID, the following are immutable:

- studentId.
- termId.
- closureId.
- feePolicyId.
- invoice lines.
- totalCredits.
- amountVnd.
- dueAt.

## NV-17 — Command Idempotency

A successful command retried with the same idempotency identity and request payload MUST NOT create another business effect.

## NV-18 — Transactional Outbox

A domain state change and its corresponding outbox records MUST commit or roll back together.

## NV-19 — Transactional Inbox

A consumer inbox record and all local effects of the event MUST commit or roll back together.

## NV-20 — Logical Resource Ordering

Moodle desired state is ordered by enrollmentPairVersion for the studentId and sectionId pair.

RegistrationId versions MUST NOT be compared across distinct registrations.

## NV-21 — External Payment Idempotency

A paymentId MUST represent exactly one immutable business payment payload.

Repeated requests with conflicting payloads MUST be rejected.

## NV-22 — Independent Synchronization Status

An external synchronization failure cannot change:

- Registration ACTIVE/CANCELLED state.
- Invoice ISSUED/PAID/VOID state.
- Recorded payment amount.

## NV-23 — Safe Replay

An obsolete integration task MUST NOT be replayed as a new business command.

## NV-24 — Final Snapshot Immutability

After a term is CLOSED:

- Registrations cannot be created.
- ACTIVE registrations cannot be canceled.
- Final registration snapshot content cannot change.
- closureId cannot change.

---

# 8. Business Configuration

## 8.1. Fixed MVP Business Configuration

| Configuration | Value |
|---|---|
| Maximum credits per term | 24 |
| Minimum credits per section | 1 |
| Maximum credits per section | 6 |
| Low-credit threshold | 12 |
| Default fee per credit | 450000 VND |
| Minimum section capacity | 1 |
| Maximum section capacity | 1000 |
| Currency | VND |
| Business timezone | Asia/Ho_Chi_Minh |
| Timestamp storage timezone | UTC |
| Payment type | Full simulated payment |
| Partial payment | Disabled |
| Refund | Disabled |
| Early registration closing | Disabled |
| Reopening closed terms | Disabled |
| Published section editing | Disabled |
| Prerequisite checking | Disabled |
| Cross-term schedule conflict checking | Disabled |

Business configuration values are demo policies, not universal university regulations.

## 8.2. Runtime Configuration

| Configuration | Value |
|---|---|
| Student eligibility timeout | 2000 ms |
| Eligibility TTL | 5000 ms |
| Registration command deadline | 5000 ms |
| Database lock timeout | 1000 ms |
| Database statement timeout | 3000 ms |
| Gateway mutation timeout | 7000 ms |
| Internal REST default timeout | 2000 ms |
| External connection timeout | 3000 ms |
| External response timeout | 10000 ms |
| Outbox confirm timeout | 5000 ms |
| Outbox claim batch | 50 |
| Outbox polling interval | 500 ms |
| Outbox claim lease | 60 seconds |
| Integration polling interval | 1000 ms |
| Integration worker lease | 60 seconds |
| Integration worker concurrency | 4 per target |
| Integration automatic attempts | 6 per cycle |
| Retry delays | 10s, 30s, 90s, 300s, 900s |
| Retry jitter | Plus or minus 10 percent |
| Circuit breaker failure threshold | 5 consecutive transient connection failures |
| Circuit breaker open duration | 60 seconds |
| Circuit breaker half-open probes | 1 |
| Moodle reconciliation interval | 30 seconds |
| Analytics evaluation interval | 60 seconds |
| Term closing scheduler interval | 1 second |
| Default page size | 20 |
| Maximum page size | 100 |
| Maximum ordinary JSON command body | 65536 bytes |
| Maximum SOAP body | 65536 bytes |
| Maximum RabbitMQ event body | 1048576 bytes |
| Maximum sections per term | 1000 |
| Consumer prefetch initial value | 10 |
| RabbitMQ delivery limit | 20 |
| Minimum command idempotency retention | 24 hours |

Runtime values are baseline starting values.

Changing concurrency, polling, timeout and resource pool settings requires performance regression testing.

Business invariants cannot be relaxed to improve performance.

## 8.3. Time Rules

Absolute timestamps use ISO 8601 UTC.

Database type: TIMESTAMPTZ.

Example:

2026-12-01T01:00:00Z.

Weekly class schedules use local time in Asia/Ho_Chi_Minh.

dayOfWeek follows ISO convention:

- 1: Monday.
- 2: Tuesday.
- 3: Wednesday.
- 4: Thursday.
- 5: Friday.
- 6: Saturday.
- 7: Sunday.

Each schedule slot MUST satisfy:

- dayOfWeek between 1 and 7.
- startTime before endTime.
- Both times belong to the same calendar day.
- No duplicate slots.
- No overlapping slots within the same section.

---

# 9. Domain State Machines

## 9.1. Catalog Preparation State

| Current State | Action | Next State |
|---|---|---|
| DRAFT | Request preparation | PREPARING |
| PREPARING | Complete preparation workflow | PREPARED |

PREPARING is a durable orchestration state.

A retry resumes the existing preparation operation.

The manifest is locked when the preparation workflow begins.

A PREPARING term cannot return to DRAFT.

The preparation workflow may remain PREPARING with an observable error if an external dependency is unavailable.

An administrator may retry the same preparation operation after correcting the dependency.

Transient preparation failures retry the same durable job with 1–60 second backoff. A FAILED job may resume through an explicit, audited repeat of the prepare command.

No new manifest is generated for the same preparation.

## 9.2. Enrollment Term State

```mermaid
stateDiagram-v2
    [*] --> PREPARING
    PREPARING --> READY
    READY --> OPEN
    READY --> CLOSED
    OPEN --> CLOSED
```

READY -> CLOSED is allowed only if registrationCloseAt has been reached without opening.

A term that never opened has an empty final registration snapshot.

Rules:

- OPEN is forbidden before registrationOpenAt.
- OPEN is forbidden at or after registrationCloseAt.
- CLOSED is forbidden before registrationCloseAt.
- CLOSED is terminal.
- Catalog lifecycle projections are not authoritative.

If required snapshots are still missing at registrationCloseAt, the term remains non-openable and reports a preparation failure.

After all preparation prerequisites are recovered, it transitions to READY and is immediately eligible for closing without opening.

## 9.3. Section State

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> PUBLISHED
    PUBLISHED --> OPEN
    PUBLISHED --> CLOSED
    OPEN --> CLOSED
```

Section OPEN and CLOSED are derived from the authoritative term registration lifecycle.

Section metadata becomes immutable at PUBLISHED.

No independent section registration window exists.

PUBLISHED -> CLOSED applies when the term closes without opening.

## 9.4. Registration State

```mermaid
stateDiagram-v2
    [*] --> ACTIVE
    ACTIVE --> CANCELLED
```

CANCELLED is terminal.

Re-enrollment creates a new registrationId.

## 9.5. Invoice State

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> ISSUED
    DRAFT --> VOID
    ISSUED --> PAID
```

Rules:

- DRAFT may contain zero or more invoice lines.
- ISSUED requires at least one valid invoice line.
- ISSUED requires amountVnd greater than zero.
- VOID requires zero payable amount.
- VOID is terminal.
- PAID is terminal.
- No public operation transitions ISSUED to VOID.
- No invoice reopening is supported.

## 9.6. Fee Policy State

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> FROZEN
```

FROZEN is terminal for the term.

## 9.7. Integration Task State

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> PROCESSING
    RETRYING --> PROCESSING
    PROCESSING --> RETRYING
    PROCESSING --> SUCCESS
    PROCESSING --> FAILED
    PROCESSING --> FAILED_NONRETRYABLE
    PROCESSING --> SUPERSEDED
    PROCESSING --> PENDING: Lease expired
    PENDING --> SUPERSEDED
    RETRYING --> SUPERSEDED
    FAILED --> SUCCESS: Verified read-back reconciliation
    FAILED --> FAILED_NONRETRYABLE: Verified Accounting payment conflict
    FAILED --> PENDING: Authorized replay
    FAILED_NONRETRYABLE --> PENDING: Corrected precondition and replay
    FAILED --> SUPERSEDED
    FAILED_NONRETRYABLE --> SUPERSEDED
    SUCCESS --> PENDING: Verified remote drift
```

SUCCESS -> PENDING is a corrective reconciliation transition, not blind replay.

It is permitted only when:

- The task still represents latest desired state.
- Actual remote state has been verified as incorrect.
- Reconciliation has recorded drift evidence.
- A new retry cycle is created.

Historical successful attempts remain auditable. FAILED may transition directly to SUCCESS only under verified read-back reconciliation in §§24.3, 24.9 and 24.10. The transition preserves prior failure evidence and the existing attempts, totalAttempts and retryCycle. It applies to Moodle and Accounting and does not authorize a remote mutation or another retry cycle. FAILED may transition to FAILED_NONRETRYABLE only for a definitive Accounting payment conflict under §§24.3 and 24.10. A successful task retains historical SUCCESS when superseded by a newer desired version (§24.8).

## 9.8. Billing Finalization State

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> LOADING_SNAPSHOT
    LOADING_SNAPSHOT --> SNAPSHOT_VERIFIED
    SNAPSHOT_VERIFIED --> PROCESSING
    PROCESSING --> SUCCESS
    LOADING_SNAPSHOT --> FAILED_RETRYABLE
    PROCESSING --> FAILED_RETRYABLE
    LOADING_SNAPSHOT --> FAILED_NONRETRYABLE
    PROCESSING --> FAILED_NONRETRYABLE
    FAILED_RETRYABLE --> PENDING
```

SUCCESS is terminal.

FAILED_NONRETRYABLE requires operator investigation and explicit audited remediation before the existing run may resume.

A new finalization run MUST NOT be created for an existing closureId.

---

# 10. Data Ownership and Database Design

## 10.1. Database Ownership Matrix

| Database | Owner |
|---|---|
| student_db | Student Service |
| catalog_db | Catalog Service |
| enrollment_db | Enrollment Service |
| billing_db | Billing Service |
| analytics_db | Analytics Service |
| integration_db | Apache Camel Integration Layer |
| legacy_accounting_db | Legacy Accounting Simulator |
| keycloak_db | Keycloak |
| Moodle database | Moodle |

## 10.2. Data Type Conventions

| Logical Type | PostgreSQL Type |
|---|---|
| Domain identifier | UUID |
| External Moodle identifier | BIGINT |
| Monetary amount | BIGINT |
| Timestamp | TIMESTAMPTZ |
| Local schedule time | TIME WITHOUT TIME ZONE |
| Counter | INTEGER |
| Aggregate version | BIGINT |
| Boolean | BOOLEAN |
| JSON snapshot | JSONB |
| SHA-256 hash | CHAR(64) |
| Status | VARCHAR with CHECK constraint |
| Human-readable name | VARCHAR(200) |

All mandatory fields are NOT NULL.

Nullable fields must be explicitly identified.

All database column names use snake_case.

REST and event field names use camelCase.

Table names use plural snake_case except established ledger, projection and state table names.

## 10.3. Global Persistence Rules

- Flyway owns schema creation and migration for SDU application databases. The sole exception is `keycloak_db`, which uses the Liquibase migrations bundled with the pinned Keycloak release.
- Initialize and migrate `keycloak_db` separately from normal Keycloak startup using `keycloak_migration`. Normal startup uses migration strategy `validate` and `keycloak_runtime` with CONNECT, USAGE and necessary DML only. The runtime role has no schema or object ownership, DDL or access to other databases.
- Hibernate ddl-auto MUST be validate.
- Application runtime users MUST NOT have DDL privileges.
- Runtime applications MUST NOT use PostgreSQL superuser credentials.
- Local foreign keys are allowed.
- Cross-database foreign keys are forbidden.
- Business data referenced by committed registrations or payments MUST NOT be hard deleted.
- Database constraints are mandatory even when equivalent application validations exist.

## 10.4. student_db

### students

| Column | Type | Constraint |
|---|---|---|
| student_id | UUID | PK |
| keycloak_issuer | VARCHAR(500) | NOT NULL |
| keycloak_sub | VARCHAR(255) | NOT NULL |
| code | VARCHAR(50) | UNIQUE |
| full_name | VARCHAR(200) | NOT NULL |
| email | VARCHAR(254) | NOT NULL |
| status | VARCHAR(20) | ACTIVE or INACTIVE |
| version | BIGINT | >= 1 |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

Unique constraint:

(keycloak_issuer, keycloak_sub).

### student_status_history

| Column | Type | Constraint |
|---|---|---|
| history_id | UUID | PK |
| student_id | UUID | FK students |
| previous_status | VARCHAR(20) | Nullable for creation |
| new_status | VARCHAR(20) | ACTIVE or INACTIVE |
| status_version | BIGINT | >= 1 |
| changed_at | TIMESTAMPTZ | NOT NULL |
| changed_by | VARCHAR(500) | NOT NULL |

Unique constraint:

(student_id, status_version).

Student creation and status changes are performed through controlled bootstrap or fixture management in MVP.

No public Student status mutation API is provided.

Every persisted status transition generates StudentStatusChanged.v1 atomically.

### outbox_events

Uses the common outbox schema defined in section 10.11.

## 10.5. catalog_db

### terms

| Column | Type | Constraint |
|---|---|---|
| term_id | UUID | PK |
| code | VARCHAR(50) | UNIQUE |
| name | VARCHAR(200) | NOT NULL |
| registration_open_at | TIMESTAMPTZ | NOT NULL |
| registration_close_at | TIMESTAMPTZ | NOT NULL |
| payment_due_at | TIMESTAMPTZ | NOT NULL |
| preparation_status | VARCHAR(20) | DRAFT, PREPARING, PREPARED |
| registration_status | VARCHAR(20) | Nullable until known |
| registration_version | BIGINT | >= 0 |
| manifest_version | BIGINT | >= 0 |
| manifest_hash | CHAR(64) | Nullable before preparation |
| manifest_payload | JSONB | Nullable before preparation |
| fee_policy_id | UUID | Nullable before fee freeze |
| closure_id | UUID | Nullable before CLOSED |
| version | BIGINT | >= 1 |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

Constraints:

- registration_open_at < registration_close_at.
- registration_close_at < payment_due_at.

### courses

| Column | Type | Constraint |
|---|---|---|
| course_id | UUID | PK |
| code | VARCHAR(50) | UNIQUE |
| name | VARCHAR(200) | NOT NULL |
| default_credits | INTEGER | Between 1 and 6 |
| version | BIGINT | >= 1 |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

Course code cannot change after a section referencing the course has been published.

Changing course name or default credits does not modify an existing section snapshot.

### sections

| Column | Type | Constraint |
|---|---|---|
| section_id | UUID | PK |
| term_id | UUID | FK terms |
| course_id | UUID | FK courses |
| code | VARCHAR(50) | Unique within term |
| course_code_snapshot | VARCHAR(50) | NOT NULL |
| course_name_snapshot | VARCHAR(200) | NOT NULL |
| credits | INTEGER | Between 1 and 6 |
| capacity | INTEGER | Between 1 and 1000 |
| publication_status | VARCHAR(20) | DRAFT or PUBLISHED |
| snapshot_hash | CHAR(64) | Nullable before publish |
| published_at | TIMESTAMPTZ | Nullable before publish |
| version | BIGINT | >= 1 |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

Unique:

(term_id, code).

### section_schedule_slots

| Column | Type | Constraint |
|---|---|---|
| slot_id | UUID | PK |
| section_id | UUID | FK sections |
| day_of_week | INTEGER | Between 1 and 7 |
| start_time | TIME | NOT NULL |
| end_time | TIME | Greater than start_time |

Unique:

(section_id, day_of_week, start_time, end_time).

Application validation under the section write lock prevents overlapping slots.

### preparation_jobs

| Column | Type | Constraint |
|---|---|---|
| job_id | UUID | PK |
| term_id | UUID | UNIQUE |
| status | VARCHAR(30) | PENDING, PROCESSING, RETRYING, SUCCESS, FAILED |
| manifest_hash | CHAR(64) | NOT NULL |
| attempts | INTEGER | >= 0 |
| next_attempt_at | TIMESTAMPTZ | NOT NULL |
| lease_until | TIMESTAMPTZ | Nullable |
| claim_token | UUID | Nullable |
| last_error_code | VARCHAR(100) | Nullable |
| updated_at | TIMESTAMPTZ | NOT NULL |

A preparation job is created atomically with manifest locking.

### inbox_events

Common inbox schema.

### outbox_events

Common outbox schema.

### idempotency_requests

Common idempotency schema.

## 10.6. enrollment_db

### enrollment_terms

| Column | Type | Constraint |
|---|---|---|
| term_id | UUID | PK |
| lifecycle_status | VARCHAR(20) | PREPARING, READY, OPEN, CLOSED |
| lifecycle_version | BIGINT | >= 1 |
| manifest_version | BIGINT | >= 1 |
| manifest_hash | CHAR(64) | NOT NULL |
| registration_open_at | TIMESTAMPTZ | NOT NULL |
| registration_close_at | TIMESTAMPTZ | NOT NULL |
| payment_due_at | TIMESTAMPTZ | NOT NULL |
| fee_policy_id | UUID | NOT NULL |
| unit_price_vnd | BIGINT | 1..375299968947541 |
| expected_section_count | INTEGER | Between 1 and 1000 |
| closure_id | UUID | UNIQUE, nullable |
| final_registration_count | INTEGER | Nullable before CLOSED |
| final_snapshot_hash | CHAR(64) | Nullable before CLOSED |
| ready_at | TIMESTAMPTZ | Nullable |
| opened_at | TIMESTAMPTZ | Nullable |
| closed_at | TIMESTAMPTZ | Nullable |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

### term_manifest_sections

| Column | Type | Constraint |
|---|---|---|
| term_id | UUID | FK enrollment_terms |
| section_id | UUID | NOT NULL |
| expected_version | BIGINT | >= 1 |
| expected_snapshot_hash | CHAR(64) | NOT NULL |

Composite PK:

(term_id, section_id).

Section snapshots may arrive before the manifest.

Therefore catalog_projection does not require an enrollment_terms foreign key until the term manifest is available.

### catalog_projection

| Column | Type | Constraint |
|---|---|---|
| section_id | UUID | PK |
| term_id | UUID | NOT NULL |
| course_id | UUID | NOT NULL |
| section_code | VARCHAR(50) | NOT NULL |
| course_code | VARCHAR(50) | NOT NULL |
| course_name | VARCHAR(200) | NOT NULL |
| credits | INTEGER | Between 1 and 6 |
| capacity | INTEGER | Between 1 and 1000 |
| snapshot_version | BIGINT | >= 1 |
| snapshot_hash | CHAR(64) | NOT NULL |
| published_at | TIMESTAMPTZ | NOT NULL |

Immutable after successful insertion.

### catalog_schedule_projection

| Column | Type | Constraint |
|---|---|---|
| section_id | UUID | FK catalog_projection |
| slot_index | INTEGER | >= 0 |
| day_of_week | INTEGER | Between 1 and 7 |
| start_time | TIME | NOT NULL |
| end_time | TIME | Greater than start_time |

Composite PK:

(section_id, slot_index).

### seat_ledger

| Column | Type | Constraint |
|---|---|---|
| section_id | UUID | PK, FK catalog_projection |
| capacity | INTEGER | Between 1 and 1000 |
| used_seats | INTEGER | Between 0 and capacity |
| updated_at | TIMESTAMPTZ | NOT NULL |

Initial used_seats is zero.

Capacity is copied from the immutable Catalog snapshot.

### student_term_state

| Column | Type | Constraint |
|---|---|---|
| student_id | UUID | Composite PK |
| term_id | UUID | Composite PK, FK enrollment_terms |
| credits | INTEGER | Between 0 and 24 |
| updated_at | TIMESTAMPTZ | NOT NULL |

Composite PK:

(student_id, term_id).

### enrollment_pair_state

| Column | Type | Constraint |
|---|---|---|
| student_id | UUID | Composite PK |
| section_id | UUID | Composite PK, FK catalog_projection |
| pair_version | BIGINT | >= 1 |
| desired_status | VARCHAR(20) | ENROLLED or UNENROLLED |
| latest_registration_id | UUID | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

pair_version never resets when a student re-enrolls.

The latest registration reference is a deferred local foreign key over registration ID, student ID and section ID. Lock an existing pair in the standard order. For the first pair, preallocate the registration UUID and insert the pair after validation. The transaction must insert the matching registration before commit.

### registrations

| Column | Type | Constraint |
|---|---|---|
| registration_id | UUID | PK |
| student_id | UUID | NOT NULL |
| term_id | UUID | FK enrollment_terms |
| section_id | UUID | FK catalog_projection |
| course_id | UUID | NOT NULL |
| course_code | VARCHAR(50) | NOT NULL |
| credits | INTEGER | Between 1 and 6 |
| status | VARCHAR(20) | ACTIVE or CANCELLED |
| version | BIGINT | >= 1 |
| enrollment_pair_version | BIGINT | >= 1 |
| student_status_version | BIGINT | >= 1 |
| eligibility_checked_at | TIMESTAMPTZ | NOT NULL |
| registered_at | TIMESTAMPTZ | NOT NULL |
| cancelled_at | TIMESTAMPTZ | Nullable |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

Immutable fields after creation:

- student_id.
- term_id.
- section_id.
- course_id.
- course_code.
- credits.
- student_status_version.
- eligibility_checked_at.
- registered_at.

Mandatory partial unique indexes:

```sql
CREATE UNIQUE INDEX uq_reg_active_section
ON registrations(student_id, section_id)
WHERE status = 'ACTIVE';

CREATE UNIQUE INDEX uq_reg_active_course_term
ON registrations(student_id, term_id, course_id)
WHERE status = 'ACTIVE';
```

Mandatory check constraints:

```sql
ALTER TABLE seat_ledger
ADD CONSTRAINT ck_seat_capacity
CHECK (
    capacity BETWEEN 1 AND 1000
    AND used_seats >= 0
    AND used_seats <= capacity
);

ALTER TABLE student_term_state
ADD CONSTRAINT ck_student_term_credits
CHECK (credits BETWEEN 0 AND 24);

ALTER TABLE registrations
ADD CONSTRAINT ck_registration_status
CHECK (
    (status = 'ACTIVE' AND cancelled_at IS NULL)
    OR
    (status = 'CANCELLED' AND cancelled_at IS NOT NULL)
);
```

Additional indexes:

- registrations(student_id, term_id, status).
- registrations(section_id, status).
- registrations(term_id, registration_id).
- catalog_projection(term_id).
- enrollment_terms(lifecycle_status, registration_close_at).

### idempotency_requests

Common idempotency schema.

### inbox_events

Common inbox schema.

### outbox_events

Common outbox schema.

## 10.7. billing_db

### term_fee_policies

| Column | Type | Constraint |
|---|---|---|
| fee_policy_id | UUID | PK |
| term_id | UUID | UNIQUE |
| unit_price_vnd | BIGINT | 1..375299968947541 |
| currency | CHAR(3) | VND |
| status | VARCHAR(20) | DRAFT or FROZEN |
| version | BIGINT | >= 1 |
| frozen_at | TIMESTAMPTZ | Nullable |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

If no policy exists when preparation requests freezing, Billing creates and freezes the approved default policy of 450000 VND per credit.

Freeze is idempotent.

### invoices

| Column | Type | Constraint |
|---|---|---|
| invoice_id | UUID | PK |
| student_id | UUID | NOT NULL |
| term_id | UUID | NOT NULL |
| fee_policy_id | UUID | FK term_fee_policies |
| closure_id | UUID | Nullable before finalization |
| status | VARCHAR(20) | DRAFT, ISSUED, PAID, VOID |
| total_credits | INTEGER | Between 0 and 24 |
| amount_vnd | BIGINT | >= 0 |
| currency | CHAR(3) | VND |
| due_at | TIMESTAMPTZ | NOT NULL |
| version | BIGINT | >= 1 |
| issued_at | TIMESTAMPTZ | Nullable |
| paid_at | TIMESTAMPTZ | Nullable |
| voided_at | TIMESTAMPTZ | Nullable |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

Unique:

(student_id, term_id).

### invoice_lines

| Column | Type | Constraint |
|---|---|---|
| invoice_line_id | UUID | PK |
| invoice_id | UUID | FK invoices |
| registration_id | UUID | NOT NULL |
| section_id | UUID | NOT NULL |
| course_id | UUID | NOT NULL |
| course_code | VARCHAR(50) | NOT NULL |
| credits | INTEGER | Between 1 and 6 |
| fee_policy_id | UUID | FK term_fee_policies |
| unit_price_vnd | BIGINT | > 0 |
| line_amount_vnd | BIGINT | > 0 |

Unique:

(invoice_id, registration_id).

Check:

line_amount_vnd = credits * unit_price_vnd.

Amounts MUST use checked integer arithmetic.

Overflow MUST be rejected rather than wrapped.

### payments

| Column | Type | Constraint |
|---|---|---|
| payment_id | UUID | PK |
| invoice_id | UUID | UNIQUE, FK invoices |
| student_id | UUID | NOT NULL |
| term_id | UUID | NOT NULL |
| amount_vnd | BIGINT | > 0 |
| currency | CHAR(3) | VND |
| payment_method | VARCHAR(20) | SIMULATED |
| recorded_by | VARCHAR(500) | NOT NULL |
| paid_at | TIMESTAMPTZ | NOT NULL |

Payment fields are immutable.

### enrollment_projection

| Column | Type | Constraint |
|---|---|---|
| registration_id | UUID | PK |
| student_id | UUID | NOT NULL |
| term_id | UUID | NOT NULL |
| section_id | UUID | NOT NULL |
| course_id | UUID | NOT NULL |
| course_code | VARCHAR(50) | NOT NULL |
| credits | INTEGER | Between 1 and 6 |
| status | VARCHAR(20) | ACTIVE or CANCELLED |
| aggregate_version | BIGINT | >= 1 |
| payload_hash | CHAR(64) | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

Cancellation tombstones are retained. Out-of-order events for different registrations can temporarily make the sum of projected ACTIVE credits for a student and term exceed 24. The Enrollment and invoice credit constraints still apply.

Billing durably tracks pending draft reconciliation per student and term in its own database. See [S2 Billing decisions](../adr/sdd-v2.0-s2-billing-decisions.md).

### billing_term_state

| Column | Type | Constraint |
|---|---|---|
| term_id | UUID | PK |
| registration_status | VARCHAR(20) | PREPARING, READY, OPEN, CLOSED |
| registration_version | BIGINT | >= 1 |
| closure_id | UUID | Nullable |
| payment_due_at | TIMESTAMPTZ | NOT NULL |
| snapshot_status | VARCHAR(20) | NOT_LOADED, LOADING, VERIFIED |
| finalization_status | VARCHAR(30) | Nullable |

The term state coordinates event-driven draft updates and finalization.

### billing_finalization_runs

| Column | Type | Constraint |
|---|---|---|
| run_id | UUID | PK |
| term_id | UUID | UNIQUE |
| closure_id | UUID | UNIQUE |
| status | VARCHAR(30) | Finalization state |
| expected_registration_count | INTEGER | >= 0 |
| expected_snapshot_hash | CHAR(64) | NOT NULL |
| loaded_registration_count | INTEGER | >= 0 |
| snapshot_cursor | VARCHAR(500) | Nullable |
| issued_invoice_count | INTEGER | >= 0 |
| void_invoice_count | INTEGER | >= 0 |
| requested_by | VARCHAR(500) | NOT NULL |
| lease_until | TIMESTAMPTZ | Nullable |
| claim_token | UUID | Nullable |
| last_error_code | VARCHAR(100) | Nullable |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |
| completed_at | TIMESTAMPTZ | Nullable |

### final_registration_snapshot

| Column | Type | Constraint |
|---|---|---|
| closure_id | UUID | Composite PK |
| registration_id | UUID | Composite PK |
| student_id | UUID | NOT NULL |
| term_id | UUID | NOT NULL |
| section_id | UUID | NOT NULL |
| course_id | UUID | NOT NULL |
| course_code | VARCHAR(50) | NOT NULL |
| credits | INTEGER | Between 1 and 6 |

Immutable after verification.

### finalization_students

| Column | Type | Constraint |
|---|---|---|
| run_id | UUID | Composite PK, FK billing_finalization_runs |
| student_id | UUID | Composite PK |
| status | VARCHAR(20) | PENDING, ISSUED, VOID, NO_INVOICE |
| invoice_id | UUID | Nullable |
| updated_at | TIMESTAMPTZ | NOT NULL |

The student set is the union of:

- Students in the final active registration snapshot.
- Students having an existing DRAFT invoice for the term.

### inbox_events

Common inbox schema.

### outbox_events

Common outbox schema.

### idempotency_requests

Common idempotency schema.

## 10.8. analytics_db

Analytics stores independent projections.

### student_projection

Fields:

- student_id UUID PRIMARY KEY.
- status VARCHAR(20) NOT NULL.
- aggregate_version BIGINT NOT NULL.
- payload_hash CHAR(64) NOT NULL.
- updated_at TIMESTAMPTZ NOT NULL.

### term_projection

Fields:

- term_id UUID PRIMARY KEY.
- lifecycle_status VARCHAR(20) NOT NULL.
- aggregate_version BIGINT NOT NULL.
- closure_id UUID nullable.
- registration_close_at TIMESTAMPTZ NOT NULL.
- payment_due_at TIMESTAMPTZ NOT NULL.
- snapshot_status VARCHAR(20) NOT NULL.
- cohort_as_of TIMESTAMPTZ nullable.
- updated_at TIMESTAMPTZ NOT NULL.

### section_projection

Fields:

- section_id UUID PRIMARY KEY.
- term_id UUID NOT NULL.
- course_id UUID NOT NULL.
- credits INTEGER NOT NULL.
- capacity INTEGER NOT NULL.
- snapshot_hash CHAR(64) NOT NULL.
- aggregate_version BIGINT NOT NULL.

### registration_projection

Uses the same logical full-state fields as Billing enrollment_projection.

### invoice_projection

Fields:

- invoice_id UUID PRIMARY KEY.
- student_id UUID NOT NULL.
- term_id UUID NOT NULL.
- status VARCHAR(20) NOT NULL.
- amount_vnd BIGINT NOT NULL.
- total_credits INTEGER NOT NULL.
- due_at TIMESTAMPTZ NOT NULL.
- paid_at TIMESTAMPTZ nullable.
- payment_id UUID nullable.
- aggregate_version BIGINT NOT NULL.
- payload_hash CHAR(64) NOT NULL.
- updated_at TIMESTAMPTZ NOT NULL.

### integration_projection

Fields:

- aggregate_id UUID PRIMARY KEY.
- target VARCHAR(20) NOT NULL.
- resource_key VARCHAR(500) NOT NULL.
- desired_version BIGINT NOT NULL.
- status_version BIGINT NOT NULL.
- sync_status VARCHAR(30) NOT NULL.
- student_id UUID nullable.
- term_id UUID nullable.
- last_error_code VARCHAR(100) nullable.
- updated_at TIMESTAMPTZ NOT NULL.

### term_cohorts

Fields:

- term_id UUID PRIMARY KEY.
- cohort_id UUID UNIQUE NOT NULL.
- cohort_as_of TIMESTAMPTZ NOT NULL.
- expected_count INTEGER NOT NULL.
- cohort_hash CHAR(64) NOT NULL.
- status VARCHAR(20) NOT NULL.

### term_cohort_students

Fields:

- cohort_id UUID NOT NULL.
- student_id UUID NOT NULL.

Composite PK:

(cohort_id, student_id).

### final_term_registrations

Fields:

- closure_id UUID NOT NULL.
- registration_id UUID NOT NULL.
- student_id UUID NOT NULL.
- term_id UUID NOT NULL.
- section_id UUID NOT NULL.
- course_id UUID NOT NULL.
- credits INTEGER NOT NULL.

Composite PK:

(closure_id, registration_id).

### alert_rules

Fields:

- rule_code VARCHAR(50) PRIMARY KEY.
- rule_version BIGINT NOT NULL.
- enabled BOOLEAN NOT NULL.
- configuration JSONB NOT NULL.

Seed rules:

- LOW_CREDITS version 1.
- OVERDUE_PAYMENT version 1.
- INTEGRATION_FAILURE version 1.

### alerts

Fields:

- alert_id UUID PRIMARY KEY.
- rule_code VARCHAR(50) NOT NULL.
- rule_version BIGINT NOT NULL.
- resource_key VARCHAR(500) NOT NULL.
- student_id UUID nullable.
- term_id UUID nullable.
- severity VARCHAR(20) NOT NULL.
- status VARCHAR(20) NOT NULL.
- evidence JSONB NOT NULL.
- detected_at TIMESTAMPTZ NOT NULL.
- resolved_at TIMESTAMPTZ nullable.
- updated_at TIMESTAMPTZ NOT NULL.

Unique:

(rule_code, resource_key).

Resource key conventions:

- LOW_CREDITS: studentId:termId.
- OVERDUE_PAYMENT: studentId:termId.
- INTEGRATION_FAILURE: target:resourceKey.

### inbox_events

Common inbox schema.

### Durable Analytics evidence and work

S4-D01 adds immutable CLOSED evidence keyed by term and closure: closed_at TIMESTAMPTZ, nonnegative expected_registration_count, and expected_snapshot_hash CHAR(64) of the canonical final snapshot. The term and closure identities and values come from the accepted Closed event. Store snapshot work durably, with a current claim or equivalent fencing token and a persisted cursor. Stage rows by closure and registration ID. Commit the staged rows and cursor together and require the current claim and closure for every progress and completion write. The verified final read set exposes only complete snapshots. Staging does not contribute to final academic counts.

Analytics Inbox retains the envelope SHA-256 under the common receipt key. Retain an append-only full-data SHA-256 for each observed (consumer_name, aggregate_type, aggregate_id, aggregate_version), including legitimate stale versions. Store task_id and source_aggregate_id (non-null UUIDs) with the latest Integration projection so the full violation evidence remains available. Analytics persists baseline and recovery evidence under §25.7 in its owned database. All new storage is service-owned Flyway work and preserves existing applied migrations.

## 10.9. integration_db

### external_mappings

| Column | Type | Constraint |
|---|---|---|
| mapping_id | UUID | PK |
| target_instance_id | VARCHAR(100) | NOT NULL |
| entity_type | VARCHAR(20) | STUDENT or SECTION |
| internal_id | UUID | NOT NULL |
| external_id | BIGINT | > 0 |
| mapping_version | BIGINT | >= 1 |
| status | VARCHAR(20) | VERIFIED or INVALID |
| verified_at | TIMESTAMPTZ | Nullable |
| first_remote_attempt_at | TIMESTAMPTZ | Nullable |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |

Unique constraints:

- (target_instance_id, entity_type, internal_id).
- (target_instance_id, entity_type, external_id).

After first_remote_attempt_at is populated, external_id cannot change.

The freeze occurs before sending a remote mutation, not after receiving success.

This covers ambiguous remote outcomes caused by timeout.

### target_state

| Column | Type | Constraint |
|---|---|---|
| target_state_id | UUID | PK |
| target | VARCHAR(20) | MOODLE or ACCOUNTING |
| resource_key | VARCHAR(500) | NOT NULL |
| student_id | UUID | Nullable |
| term_id | UUID | Nullable |
| source_aggregate_id | UUID | NOT NULL |
| desired_version | BIGINT | >= 1 |
| desired_state | VARCHAR(20) | ENROLLED, UNENROLLED, POSTED |
| desired_payload | JSONB | NOT NULL |
| desired_payload_hash | CHAR(64) | NOT NULL |
| sync_status | VARCHAR(30) | NOT NULL |
| status_version | BIGINT | >= 1 |
| remote_serialization_key | VARCHAR(500) | Nullable until mapped |
| active_task_id | UUID | Nullable |
| lease_owner | VARCHAR(100) | Nullable |
| lease_until | TIMESTAMPTZ | Nullable |
| claim_token | UUID | Nullable |
| last_verified_at | TIMESTAMPTZ | Nullable |
| next_reconcile_at | TIMESTAMPTZ | Nullable |
| updated_at | TIMESTAMPTZ | NOT NULL |

Unique:

(target, resource_key).

### integration_tasks

| Column | Type | Constraint |
|---|---|---|
| task_id | UUID | PK |
| event_id | UUID | NOT NULL |
| correlation_id | UUID | NOT NULL |
| target | VARCHAR(20) | MOODLE or ACCOUNTING |
| operation | VARCHAR(20) | ENROL, UNENROL, SUBMIT_PAYMENT |
| aggregate_id | UUID | NOT NULL |
| resource_key | VARCHAR(500) | NOT NULL |
| desired_version | BIGINT | >= 1 |
| status | VARCHAR(30) | Integration task state |
| attempts | INTEGER | >= 0 |
| total_attempts | BIGINT | >= 0 |
| retry_cycle | INTEGER | >= 0 |
| next_attempt_at | TIMESTAMPTZ | NOT NULL |
| request_payload | JSONB | NOT NULL |
| request_hash | CHAR(64) | NOT NULL |
| remote_reference | VARCHAR(255) | Nullable |
| mapping_version | JSONB | Nullable |
| lease_owner | VARCHAR(100) | Nullable |
| lease_until | TIMESTAMPTZ | Nullable |
| claim_token | UUID | Nullable |
| status_version | BIGINT | >= 1 |
| error_category | VARCHAR(50) | Nullable |
| last_error_code | VARCHAR(100) | Nullable |
| last_attempt_at | TIMESTAMPTZ | Nullable |
| created_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |
| completed_at | TIMESTAMPTZ | Nullable |

Unique:

(target, resource_key, desired_version, operation).

Task payload and desired version are immutable.

Replay reuses the existing task row.

### integration_audit

Fields:

- audit_id UUID PRIMARY KEY.
- task_id UUID nullable.
- event_id UUID nullable.
- actor VARCHAR(500) NOT NULL.
- action VARCHAR(100) NOT NULL.
- reason VARCHAR(1000) nullable.
- correlation_id UUID NOT NULL.
- outcome VARCHAR(30) NOT NULL.
- metadata JSONB NOT NULL.
- created_at TIMESTAMPTZ NOT NULL.

Audit metadata MUST NOT contain secrets.

### dead_messages

Fields:

- dead_message_id UUID PRIMARY KEY.
- event_id UUID nullable.
- source_queue VARCHAR(200) NOT NULL.
- routing_key VARCHAR(200) nullable.
- payload_hash CHAR(64) NOT NULL.
- protected_payload BYTEA nullable.
- error_code VARCHAR(100) NOT NULL.
- status VARCHAR(20) NOT NULL.
- received_at TIMESTAMPTZ NOT NULL.
- resolved_at TIMESTAMPTZ nullable.
- resolved_by VARCHAR(500) nullable.

Status:

- OPEN.
- RESOLVED.

Malformed messages without eventId receive a generated dead_message_id.

Original message bytes are protected and never returned through ordinary management APIs.

### inbox_events

Common inbox schema.

### outbox_events

Common outbox schema.

### idempotency_requests

Common idempotency schema.

## 10.10. legacy_accounting_db

### ledger_records

| Column | Type | Constraint |
|---|---|---|
| payment_id | UUID | PK |
| invoice_id | UUID | UNIQUE |
| amount_vnd | BIGINT | > 0 |
| paid_at | TIMESTAMPTZ | NOT NULL |
| request_hash | CHAR(64) | NOT NULL |
| accepted_reference | VARCHAR(100) | UNIQUE |
| accepted_at | TIMESTAMPTZ | NOT NULL |

Ledger records are immutable.

## 10.11. Common Transactional Outbox Schema

### outbox_events

| Column | Type | Constraint |
|---|---|---|
| event_id | UUID | PK |
| event_type | VARCHAR(100) | NOT NULL |
| aggregate_type | VARCHAR(100) | NOT NULL |
| aggregate_id | UUID | NOT NULL |
| aggregate_version | BIGINT | >= 1 |
| routing_key | VARCHAR(200) | NOT NULL |
| correlation_id | UUID | NOT NULL |
| payload | JSONB | NOT NULL |
| payload_hash | CHAR(64) | NOT NULL |
| occurred_at | TIMESTAMPTZ | NOT NULL |
| status | VARCHAR(20) | PENDING, PUBLISHING, PUBLISHED |
| attempts | BIGINT | >= 0 |
| next_attempt_at | TIMESTAMPTZ | NOT NULL |
| lease_until | TIMESTAMPTZ | Nullable |
| claim_token | UUID | Nullable |
| last_error_code | VARCHAR(100) | Nullable |
| published_at | TIMESTAMPTZ | Nullable |
| created_at | TIMESTAMPTZ | NOT NULL |

Indexes:

- (status, next_attempt_at).
- (status, lease_until).
- (aggregate_type, aggregate_id, aggregate_version).

Outbox payload and eventId are immutable.

Published outbox events are retained as the event archive throughout the MVP lifecycle.

## 10.12. Common Transactional Inbox Schema

### inbox_events

| Column | Type | Constraint |
|---|---|---|
| consumer_name | VARCHAR(100) | Composite PK |
| event_id | UUID | Composite PK |
| event_type | VARCHAR(100) | NOT NULL |
| payload_hash | CHAR(64) | NOT NULL |
| processed_at | TIMESTAMPTZ | NOT NULL |
| outcome | VARCHAR(20) | APPLIED, IGNORED_STALE, IGNORED_EQUAL |

Inbox records are retained throughout the MVP data lifecycle.

A duplicate eventId with conflicting hash is a data-integrity incident.

It MUST NOT overwrite the original inbox row.

## 10.13. Common Idempotency Schema

### idempotency_requests

| Column | Type | Constraint |
|---|---|---|
| request_id | UUID | PK |
| principal_issuer | VARCHAR(500) | NOT NULL |
| principal_subject | VARCHAR(255) | NOT NULL |
| http_method | VARCHAR(10) | NOT NULL |
| resource_path | VARCHAR(500) | NOT NULL |
| idempotency_key | VARCHAR(128) | NOT NULL |
| request_hash | CHAR(64) | NOT NULL |
| resource_id | UUID | Required at commit. Nullable during an uncommitted claim. |
| response_status | INTEGER | 2xx required at commit. Nullable during an uncommitted claim. |
| response_body | JSONB | Required for a completed 2xx other than 204. SQL NULL for 204. |
| response_headers | JSONB | NOT NULL object of original stable headers. Empty object when none apply. |
| created_at | TIMESTAMPTZ | NOT NULL |
| expires_at | TIMESTAMPTZ | Nullable |

Unique:

(
    principal_issuer,
    principal_subject,
    http_method,
    resource_path,
    idempotency_key
).

A transient claim may exist inside an uncommitted transaction.

A deferred constraint checks the final stored claim and prohibits commit when resource ID or successful response status is missing. Row constraints enforce the response body and header representation.

No successful idempotency record may commit without the corresponding business effect.

Payment idempotency records have no expiry during MVP.

Registration idempotency retention is the later of:

- Successful command time plus 24 hours.
- registrationCloseAt plus seven days.

## 10.14. Integrity, audit and retention

The [data dictionary](data-dictionary.md) defines service-owned S1 quarantine, integrity-block and audit storage and points to the reference SQL. The runtime may delete only draft schedule slots and expired idempotency records in S1. Published metadata and slots are guarded. The runtime retains business history, inbox, outbox and durable audit.

---

# 11. Canonical Serialization and Hashing

## 11.1. General Rules

- SHA-256 is used for payload hashes.
- JSON is normalized using RFC 8785 JSON Canonicalization Scheme.
- Hash representation is lowercase hexadecimal.
- UUID textual representation is lowercase.
- Timestamps are normalized to UTC.
- Money values are integer VND amounts.
- Externally serialized JSON integers must fit the interoperable safe integer range. The upper bound is 9007199254740991. S1 unit price is at most 375299968947541 VND per credit. Arithmetic uses checked operations and unsafe configuration input returns 422 INVALID_BUSINESS_CONFIGURATION. The two Analytics dashboard aggregate VND amounts are decimal integer JSON strings under §16.14 (S4-D08). Invoice, payment, fee-policy and single-invoice alert amounts remain JSON integers.
- Duplicate JSON property names are rejected.
- Unknown command fields are rejected.

Hash inputs MUST NOT contain transient transport fields.

## 11.2. Request Hash

Request hash includes:

- HTTP method.
- Normalized concrete resource path.
- Canonical validated request body.

For empty bodies, the canonical body is JSON null.

The principal and idempotency key form the unique identity and are not required inside the request hash.

## 11.3. Section Snapshot Hash

Hash input contains:

- sectionId.
- termId.
- courseId.
- sectionCode.
- courseCode.
- courseName.
- credits.
- capacity.
- snapshotVersion.
- scheduleSlots.

scheduleSlots are sorted by:

1. dayOfWeek.
2. startTime.
3. endTime.

snapshotHash itself is excluded from the hash input.

## 11.4. Manifest Hash

Hash input contains:

- termId.
- manifestVersion.
- registrationOpenAt.
- registrationCloseAt.
- paymentDueAt.
- Ordered expectedSections.

Each expected section contains:

- sectionId.
- snapshotVersion.
- snapshotHash.

Expected sections are sorted by sectionId.

Fee policy evidence is attached to the prepared event after freezing but is not included in the pre-freeze manifest hash.

## 11.5. Final Registration Snapshot Hash

Hash input is a canonical JSON array of rows sorted by registrationId.

Each row contains exactly:

- registrationId.
- studentId.
- termId.
- sectionId.
- courseId.
- courseCode.
- credits.

Pagination MUST NOT change hash semantics.

The empty snapshot hash is SHA-256 of the UTF-8 representation of the canonical JSON array [].

The digest is `4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945`.

## 11.6. Accounting Request Hash

Accounting request hash includes:

- paymentId.
- invoiceId.
- amountVnd.
- paidAt normalized to UTC.

SOAP namespace prefixes, XML indentation and transport headers do not affect the business payload hash.

---

# 12. Catalog Preparation and Term Lifecycle

## 12.1. Section Publication

Academic Admin invokes section publish.

Catalog transaction:

1. Lock parent term.
2. Lock section.
3. If the section is already PUBLISHED, return its stored PUBLISHED representation and ETag, even when the term manifest is locked.
4. For a DRAFT section, verify that the term is DRAFT and the manifest is unlocked. Return 409 IMMUTABLE_RESOURCE when the term is locked. Lock the course before reading its metadata.
5. Validate credits.
6. Validate capacity.
7. Validate all schedule slots.
8. Validate course and term references.
9. Copy current course display metadata.
10. Increment section version.
11. Compute immutable snapshot hash.
12. Transition section to PUBLISHED.
13. Insert SectionPublished.v1 into outbox.
14. Commit.
15. Return published section.

Authentication, authorization and request validation apply to each call. Repeated publish of a PUBLISHED section performs no mutation, version increment, outbox insertion or mutation audit. A successful first publication persists the snapshot, outbox event and durable audit in the same transaction.

## 12.2. Term Preparation Workflow

Preparation is an asynchronous durable workflow owned by Catalog.

Initial command transaction:

1. Lock term.
2. Verify term is DRAFT.
3. Verify at least one section exists.
4. Verify every section belonging to the term is PUBLISHED.
5. Verify section count does not exceed 1000.
6. Validate registration window and due date.
7. Construct immutable manifest.
8. Set manifestVersion to 1.
9. Store manifest hash and payload.
10. Transition term to PREPARING.
11. Create durable preparation job.
12. Commit.

Preparation worker:

1. Claim the preparation job.
2. Call Billing fee-policy freeze endpoint outside a database transaction.
3. Receive authoritative FROZEN fee policy.
4. If response is ambiguous, retry the same freeze command.
5. Verify fee policy belongs to the term.
6. Persist fee policy evidence.
7. Insert TermRegistrationPrepared.v1 into Catalog outbox.
8. Transition preparation status to PREPARED.
9. Mark preparation job SUCCESS.
10. Commit.

Billing freeze is idempotent.

If Catalog crashes after Billing freezes the fee policy but before Catalog records success, the worker retries and obtains the same policy.

No fee-policy rollback is attempted.

## 12.3. Snapshot Consumption

SectionPublished may arrive before or after TermRegistrationPrepared.

Enrollment MUST handle both orders.

On SectionPublished:

- Validate schema.
- Insert inbox record.
- Verify snapshot hash.
- Insert immutable section projection.
- Insert schedule projection.
- Create seat ledger with usedSeats zero.
- Attempt readiness evaluation if manifest exists.
- Commit.
- ACK.

A duplicate snapshot with identical content is harmless.

A conflicting immutable snapshot is quarantined.

## 12.4. Prepared Manifest Consumption

Enrollment transaction:

1. Validate event.
2. Insert inbox record.
3. Create or validate enrollment_terms.
4. Store expected manifest sections.
5. Verify frozen fee-policy evidence.
6. Verify manifest hash.
7. Evaluate readiness.
8. Commit.
9. ACK.

Both snapshot and manifest ingestion take a local PostgreSQL transaction advisory lock keyed by the normalized term UUID hash, then lock the term row exclusively when it exists. This serializes first delivery when the row is absent. Re-evaluate readiness on each accepted ingest. Registration, cancellation and closing retain their term-row lock protocol.

READY requires an exact match between the manifest and locally stored published snapshots.

An unresolved integrity block prevents READY or OPEN, affected writes or closing according to the scope of the incident. Preserve evidence and require approved remediation.

Unexpected snapshots are not silently added to the manifest.

When READY is first reached:

- Increment lifecycleVersion.
- Set readyAt.
- Insert TermRegistrationReady.v1 into outbox.
- Commit atomically.

## 12.5. Opening Registration

Catalog forwards the authenticated administrative command to Enrollment.

Enrollment:

1. Locks enrollment_terms exclusively.
2. Verifies lifecycle READY.
3. Verifies readiness conditions.
4. Reads clock_timestamp().
5. Verifies openAt <= now < closeAt.
6. Sets lifecycle OPEN.
7. Sets openedAt.
8. Increments lifecycleVersion.
9. Inserts TermRegistrationOpened.v1.
10. Commits.

Repeated open when already OPEN returns the existing state.

Repeated open after CLOSED returns HTTP 409.

A lost HTTP response does not cause a second transition.

Catalog updates its lifecycle projection from Enrollment events or authoritative status queries.

## 12.6. Closing Registration

Enrollment owns automatic closing.

The scheduler evaluates eligible terms every second.

Close command:

1. Begin transaction.
2. Acquire exclusive row lock on enrollment_terms.
3. Wait for active registration transactions holding shared term locks.
4. Read clock_timestamp().
5. Reject closing before registrationCloseAt.
6. If already CLOSED, return existing closureId.
7. Verify lifecycle OPEN or READY.
8. Generate closureId once.
9. Read final ACTIVE registrations.
10. Compute final registration count.
11. Compute final snapshot hash.
12. Set lifecycle CLOSED.
13. Set closedAt.
14. Increment lifecycleVersion.
15. Insert TermRegistrationClosed.v1.
16. Commit.

No registration mutation can commit after this transaction without observing CLOSED.

The final snapshot consists of authoritative immutable ACTIVE registration rows.

A separate duplicate copy inside Enrollment is not required because no further registration mutation is permitted after closing.

## 12.7. Lifecycle Failure Handling

| Failure | Required Behavior |
|---|---|
| Broker unavailable | Prepared and lifecycle events remain in outbox |
| Missing snapshot | Term remains PREPARING |
| Conflicting snapshot | Quarantine and block readiness |
| Billing freeze timeout | Retry same freeze command |
| Catalog crash during preparation | Resume preparation job |
| Open response lost | Query authoritative Enrollment state or retry |
| Close transaction timeout | Roll back and retry |
| Close scheduler crash | Restart scans eligible terms |
| Closing deadline passes before OPEN | Close READY term without accepting registration |

---

# 13. Enrollment Transaction Design

## 13.1. Transaction Isolation

PostgreSQL READ COMMITTED is the default isolation level.

Correctness is established using:

- Explicit row locks.
- Unique constraints.
- Check constraints.
- Atomic transactions.

Java synchronized and in-memory locks are forbidden as business consistency mechanisms.

## 13.2. Global Lock Order

Registration and cancellation acquire locks in this order:

1. Idempotency key row, when applicable.
2. Enrollment term shared lock.
3. Student term state exclusive lock.
4. Seat ledger exclusive lock.
5. Enrollment pair state exclusive lock.
6. Existing registration exclusive lock, when applicable.

This list governs lock acquisition. POST registration follows the write sequence in §13.4, and cancellation follows §13.6. Each command retains its service-owned transaction boundary.

Closing uses an exclusive lock on the term row.

Shared term locks MUST conflict with the exclusive closing lock.

PostgreSQL implementation:

- Registration and cancellation: SELECT FOR SHARE.
- Closing: SELECT FOR UPDATE.
- Student term and seat ledger: SELECT FOR UPDATE.

No remote HTTP call is allowed after business lock acquisition.

## 13.3. Create Registration Sequence

```mermaid
sequenceDiagram
    participant UI as Web UI
    participant GW as Gateway
    participant ENR as Enrollment
    participant STU as Student
    participant DB as Enrollment DB
    participant MQ as RabbitMQ
    participant BIL as Billing
    participant ESB as Camel
    participant ANA as Analytics

    UI->>GW: POST registration + Idempotency-Key
    GW->>ENR: Authorized command
    ENR->>DB: Lookup committed idempotency result

    alt Existing successful request
        DB-->>ENR: Stored response
        ENR-->>UI: Original response
    else New request
        ENR->>STU: Resolve student identity
        STU-->>ENR: studentId
        ENR->>STU: Eligibility check
        STU-->>ENR: ACTIVE and statusVersion
        ENR->>DB: Begin transaction
        ENR->>DB: Claim idempotency key
        ENR->>DB: Lock term and business rows
        ENR->>DB: Validate time, eligibility TTL and rules
        ENR->>DB: Create registration and update counters
        ENR->>DB: Insert outbox and response
        ENR->>DB: Commit
        ENR-->>UI: 201 Created
        DB-->>MQ: Outbox publisher
        MQ-->>BIL: EnrollmentCreated
        MQ-->>ESB: EnrollmentCreated
        MQ-->>ANA: EnrollmentCreated
    end
```

## 13.4. Registration Algorithm

Pre-transaction:

1. Validate JWT and STUDENT role.
2. Validate Idempotency-Key.
3. Validate JSON body.
4. Resolve principal issuer and subject.
5. Query previously committed idempotency result.
6. Return stored response if key and payload match.
7. Reject if the same key has a different payload.
8. Resolve studentId through Student Service.
9. Call Student eligibility.
10. Reject if Student is INACTIVE.
11. Reject with HTTP 503 if Student Service is unavailable.
12. Capture eligibility status version and timestamp.
13. Start the database transaction within the command deadline.

Transaction:

1. Atomically claim the idempotency identity.
2. Handle competing completed idempotency requests.
3. Resolve immutable section projection.
4. Acquire term shared lock.
5. Create student_term_state using INSERT ON CONFLICT DO NOTHING.
6. Lock student_term_state.
7. Lock seat_ledger.
8. Lock an existing enrollment_pair_state, then an existing registration when applicable.
9. Read clock_timestamp() after the required locks.
10. Verify eligibility evidence age.
11. Verify registration window.
12. Verify term OPEN.
13. Verify section belongs to manifest.
14. Verify no ACTIVE registration for the same section.
15. Verify no ACTIVE registration for the same course and term.
16. Verify no schedule conflict.
17. Verify current credits plus section credits does not exceed 24.
18. Verify usedSeats is less than capacity.
19. Preallocate registrationId.
20. Insert the first pair at version 1 or increment the existing pair version.
21. Insert ACTIVE registration with version 1.
22. Increase usedSeats by one.
23. Increase student term credits.
24. Set pair desired state ENROLLED.
25. Insert EnrollmentCreated.v1.
26. Persist successful idempotency response.
27. Insert the mandatory success audit in the same transaction.
28. Commit.
29. Return HTTP 201.

The total command deadline is five seconds including identity and token calls, measured using a monotonic clock. The eligibility call has a two-second timeout. At the authoritative decision, checkedAt must be at or before decisionTime and decisionTime must be at or before checkedAt plus five seconds. Monotonic evidence age must also be at most five seconds. Future or expired evidence returns 503 ELIGIBILITY_EXPIRED.

If a mandatory row is absent and the full lock sequence cannot be completed, read PostgreSQL `clock_timestamp()` immediately after detecting the absence and apply both eligibility freshness checks before returning the resource error. This terminal rejection does not create replacement rows or make business mutations. A lock timeout, deadlock or infrastructure failure is handled under §13.8. Any request that can succeed still checks freshness after acquiring all required locks in the specified order.

If any step fails before commit:

- Roll back registration.
- Roll back counters.
- Roll back pair state.
- Roll back outbox.
- Roll back idempotency claim.
- Roll back the mandatory success audit.

No registration failure may leave partially updated counters.

## 13.5. Error Priority

For valid authenticated requests, business checks use this priority:

1. Idempotency conflict.
2. Eligibility failure.
3. Missing resource.
4. Invalid registration lifecycle or window.
5. Missing or invalid section snapshot.
6. Duplicate section.
7. Duplicate course.
8. Schedule conflict.
9. Credit limit exceeded.
10. Section capacity exhausted.

Transport validation and authentication take precedence over business checks.

For registration, an otherwise valid section projection for the expected term with both the manifest and term row pending returns 409 SECTION_NOT_READY after eligibility validation. A genuinely unknown term or section, or a section outside the expected term, returns 404 RESOURCE_NOT_FOUND. The expected term is resolved by Enrollment. The request body continues to contain only sectionId.

## 13.6. Cancellation Algorithm

1. Authenticate STUDENT.
2. Resolve studentId.
3. Read registration and immutable identifiers.
4. Verify ownership.
5. Begin transaction.
6. Acquire term shared lock.
7. Lock student_term_state.
8. Lock seat_ledger.
9. Lock enrollment_pair_state.
10. Lock registration.
11. Re-read registration state.
12. If already CANCELLED, return 204 without changing data.
13. Verify lifecycle OPEN.
14. Verify registration window.
15. Transition ACTIVE to CANCELLED.
16. Increment registration version.
17. Set cancelledAt.
18. Decrease usedSeats by one.
19. Decrease activeCredits by registration credits.
20. Increment enrollmentPairVersion.
21. Set pair desired state UNENROLLED.
22. Insert EnrollmentCancelled.v1.
23. Commit.
24. Return HTTP 204.

Cancellation does not require ACTIVE Student status.

Repeated cancellation of a CANCELLED registration returns 204 even after closing.

Cancellation of an ACTIVE registration after closing returns 409 REGISTRATION_CLOSED.

## 13.7. Re-enrollment

Re-enrollment is a new registration command.

It requires a new idempotency key.

It creates:

- New registrationId.
- Registration version 1.
- Incremented enrollmentPairVersion.

The previous CANCELLED registration remains unchanged.

## 13.8. Database Conflict Handling

Transient PostgreSQL errors include:

- Deadlock detected.
- Lock acquisition timeout.
- Serialization failure when applicable.

Rules:

- Roll back entire transaction.
- Retry at most once if the total command deadline permits.
- Revalidate eligibility TTL before the new attempt.
- Never retry a business rejection.
- If deadline expires, return 503 CONCURRENT_UPDATE_RETRY.

A uniqueness violation MUST be mapped to the appropriate domain error.

Raw SQL errors MUST NOT be returned.

## 13.9. Counter Reconciliation

Counter reconciliation compares:

- seat_ledger.used_seats against ACTIVE registration count.
- student_term_state.credits against ACTIVE credit sum.

The check runs under the appropriate locks or a consistent database snapshot.

If discrepancy exists:

- Emit integrity alert.
- Mark affected resource operationally blocked.
- Reject affected new mutations with HTTP 503.
- Preserve original evidence.

MVP does not automatically repair inconsistent counters.

Recovery requires an audited maintenance procedure based on authoritative registration rows.

---

# 14. Idempotency Protocol

## 14.1. Required Header

Idempotency-Key is mandatory for:

- POST /api/v1/registrations.
- POST /api/v1/invoices/{id}/simulate-payment.
- POST /api/v1/integrations/tasks/{id}/replay.

Other lifecycle commands use natural business idempotency or durable job uniqueness.

Header constraints:

- Length between 1 and 128.
- Allowed characters: ASCII letters, digits, hyphen, underscore, period and colon.
- Case sensitive. For simulated payment the canonical header pattern is `^[A-Za-z0-9\_.:-]{1,128}$`.

Clients SHOULD use random UUIDs.

## 14.2. Idempotency Identity

The identity is:

issuer + subject + HTTP method + concrete resource path + idempotency key.

It uses verified JWT identity.

This permits successful registration retries even if Student Service is unavailable.

Role authorization is still checked before returning a stored response.

Identity mappings are immutable in MVP.

## 14.3. Concurrent Requests

If concurrent requests use the same key:

- The first transaction claims the key.
- The second transaction waits for the unique-key outcome within the lock deadline.
- After first commit, the second returns the committed result if hashes match.
- If hashes differ, return 409 IDEMPOTENCY_KEY_REUSED.
- If waiting exceeds the allowed deadline, return 409 REQUEST_IN_PROGRESS.
- If the first transaction rolls back, the second may acquire the key.

## 14.4. Response Persistence

Successful response persistence includes:

- HTTP status.
- JSON response body.
- Relevant stable response headers.
- Resource identifier.

A repeated successful command returns the original response.

The stored response is not regenerated from current resource state.

Persist the resource ID, request hash, original status, body and stable headers in the same local transaction as the business effect. Retry with the same identity and hash returns the stored status, body and headers even after the resource state changes.

The client can query the current resource separately.

## 14.5. Failure Policy

Transient failures are not cached as completed successful commands.

Examples:

- Student timeout.
- Database outage.
- Lock timeout.
- Dependency unavailable.

Business validation failures do not reserve the key permanently.

Once a key is associated with a successful committed request, it cannot be reused with another payload within its retention period.

---

# 15. Billing and Payment Design

## 15.1. Fee Policy

Billing owns term_fee_policies.

Finance Admin may configure a DRAFT policy.

Billing stages S1 configuration by term UUID. The policy can affect registration only after an authorized freeze and matching prepared manifest. S1 has no Catalog validation call for this operation.

Preparation requests freeze.

Freeze behavior:

- If DRAFT policy exists, transition it to FROZEN.
- If no policy exists, create and freeze the default 450000 VND policy.
- If already FROZEN, return the existing policy.

No fee-policy mutation is allowed after freeze.

Draft and final invoice calculations use frozen policy values.

## 15.2. Draft Invoice Generation

Billing consumes EnrollmentCreated and EnrollmentCancelled.

Each event carries full registration state.

Consumer transaction:

1. Insert or verify inbox record.
2. Acquire billing term-state lock.
3. Apply version check to registration projection.
4. Insert or update projection.
5. Preserve CANCELLED tombstones.
6. If final snapshot is VERIFIED, do not modify DRAFT data from asynchronous enrollment events.
7. Before creating or changing an invoice, check whether the projected student-term ACTIVE set fits the invoice limits.
8. If credits temporarily exceed 24, record durable pending atomically with inbox and projection. Preserve the entire last valid DRAFT, including the absence of an invoice. This condition alone is neither quarantine nor a retryable message failure.
9. Otherwise create or locate the student-term invoice when required and lock its row.
10. For a DRAFT, reconcile the affected line and compute totals. If reconciliation is pending for that student and term, rebuild the complete DRAFT from the current projection and resolve pending in the same transaction.
11. Commit.
12. ACK.

Pending reconciliation survives restart, is observable with operational alerting, and means the last valid DRAFT may differ from the current projection. The verified final snapshot supersedes the projection and any pending draft work.

Cancel arriving before Create does not create a payable invoice.

A later stale Create is ignored.

When a student cancels the last ACTIVE registration, an existing DRAFT invoice remains with zero lines and zero amount until finalization.

## 15.3. Invoice Calculation

lineAmountVnd = credits * unitPriceVnd.

invoice.totalCredits = sum(invoiceLine.credits).

invoice.amountVnd = sum(invoiceLine.lineAmountVnd).

Example:

- Section A: 3 credits.
- Section B: 2 credits.
- Total: 5 credits.
- Unit price: 450000 VND.
- Total amount: 2250000 VND.

All arithmetic uses integer values and overflow checks.

## 15.4. Finalization Preconditions

Invoice finalization requires:

- Authenticated FINANCE_ADMIN.
- Enrollment term CLOSED.
- Valid closureId.
- Frozen fee policy.
- Valid paymentDueAt.
- No conflicting existing finalization run.

A finalization request returns HTTP 202 and runId.

It MUST NOT wait for all invoices to be issued.

## 15.5. Finalization Workflow

### Phase A — Run Creation

1. Query authoritative Enrollment lifecycle outside DB transaction.
2. Verify CLOSED.
3. Obtain closureId, registrationCount and snapshotHash.
4. Create finalization run uniquely by closureId.
5. Persist expected snapshot metadata.
6. Return HTTP 202.

Repeated finalization returns the existing run.

### Phase B — Snapshot Loading

1. Worker claims finalization run.
2. Request immutable snapshot pages from Enrollment.
3. Require matching closureId on every page.
4. Store rows idempotently.
5. Persist cursor.
6. Resume after interruption.
7. Verify registration count.
8. Verify canonical snapshot hash.
9. Mark snapshot VERIFIED.

Duplicate rows with conflicting content cause FAILED_NONRETRYABLE.

Partial snapshot loading cannot authorize issuance.

### Phase C — Freeze Billing Input

In a local transaction:

1. Lock billing_term_state.
2. Set snapshot_status VERIFIED.
3. Stop asynchronous Enrollment events from modifying invoice drafts and supersede pending draft reconciliation for the term.
4. Construct finalization_students from the verified snapshot and existing DRAFT invoices.
5. Commit.

The verified authoritative snapshot supersedes incomplete or stale draft projections.

### Phase D — Per-student Invoice Reconciliation

For each finalization student:

1. Begin transaction.
2. Lock billing_term_state.
3. Lock finalization student row.
4. Create or locate invoice.
5. Lock invoice.
6. Read authoritative rows from final_registration_snapshot.
7. Replace DRAFT lines with exact authoritative lines.
8. Calculate totals using frozen fee policy.
9. Verify invoice content.
10. If active credits greater than zero, transition to ISSUED.
11. If no active registrations and an existing invoice exists, transition to VOID.
12. If no active registrations and no invoice exists, record NO_INVOICE.
13. Insert InvoiceIssued.v1 only for ISSUED transition.
14. Mark finalization student complete.
15. Commit.

An already completed student is skipped.

### Phase E — Completion

Finalization run becomes SUCCESS only after every finalization student has a completed outcome.

Crash recovery resumes unfinished students.

Previously issued invoices are not regenerated.

## 15.6. Late Enrollment Events

After snapshot verification:

- Inbox processing continues.
- Registration projection may advance to a newer valid version.
- Asynchronous Enrollment events MUST NOT change invoice lines, totals or amounts.
- ISSUED invoices MUST NOT return to DRAFT.
- VOID invoices MUST NOT become payable.
- PAID invoices MUST NOT change amount.

A late event that conflicts with the authoritative final snapshot creates reconciliation evidence.

## 15.7. Simulated Payment

Request body is empty JSON object.

Billing determines amount from invoice.

Payment transaction:

1. Authenticate FINANCE_ADMIN.
2. Validate idempotency.
3. Claim idempotency key.
4. Lock invoice row.
5. If existing completed idempotency result matches, return it.
6. Reject DRAFT or VOID.
7. Reject PAID when the request has a different idempotency identity.
8. Verify ISSUED.
9. Verify amountVnd greater than zero.
10. Generate paymentId.
11. Insert payment.
12. Transition invoice to PAID.
13. Increment invoice version.
14. Set paidAt.
15. Insert PaymentRecorded.v1.
16. Persist successful response.
17. Commit.
18. Return HTTP 201.

Accounting synchronization starts asynchronously.

Payment remains PAID even if Accounting is unavailable.

Payment after dueAt is permitted.

No late payment interest is calculated.

## 15.8. Billing Lock Order

Payment:

1. Idempotency key.
2. Invoice row.
3. Payment insertion.
4. Outbox.

Draft processing and finalization:

1. Billing term-state row.
2. Registration projection or finalization student row.
3. Invoice row.
4. Invoice lines.
5. Outbox where applicable.

No operation locks invoice first and subsequently attempts to acquire billing term-state lock.

---

# 16. REST API Contract

## 16.1. General Protocol

- Public base path: /api/v1.
- Internal base path: /internal/v1.
- Content-Type: application/json.
- Character encoding: UTF-8.
- Authentication: Bearer JWT.
- Resource IDs: UUID.
- JSON property names: camelCase.
- Unknown command fields: rejected.
- Null is accepted only for explicitly nullable fields.

The REST contracts in this section MUST be converted into OpenAPI 3.1 during S0.

Path parameters in braces represent concrete UUIDs or declared enum values.
The sole exception is `{sub}` in `GET /internal/v1/students/by-sub/{sub}` (§17.1). It is an opaque, case-sensitive OIDC subject of 1–255 ASCII characters. Encode it as one URL path segment and decode it once without trimming, case conversion or normalization. Business resource IDs remain UUIDs.

## 16.2. Common Headers

| Header | Usage |
|---|---|
| Authorization | Bearer access token |
| Content-Type | application/json for JSON requests |
| Idempotency-Key | Required on specified mutation endpoints |
| X-Correlation-Id | Optional valid UUID supplied by caller |
| If-Match | Required on optimistic mutable resource updates |
| ETag | Resource version returned by relevant APIs |
| Location | Documented URI of a newly created resource or asynchronous run. In S1, prepare uses the existing registration-status URI. |

If a supplied correlation ID is invalid, return 400.

If absent, generate a UUID.

ETag format:

"3"

If-Match must match current resource version.

Missing required If-Match returns 428.

Stale If-Match returns 412.

## 16.3. Common Error Response

```json
{
  "code": "SECTION_FULL",
  "message": "Section has reached its maximum capacity",
  "traceId": "90000000-0000-4000-8000-000000000001",
  "details": {
    "sectionId": "30000000-0000-4000-8000-000000000001"
  }
}
```

Required:

- code.
- message.
- traceId.

details is optional.

No stack trace, SQL error, raw XML or credentials may appear.

## 16.4. Error Code Registry

| HTTP Status | Error Code |
|---|---|
| 400 | INVALID_REQUEST |
| 400 | MISSING_IDEMPOTENCY_KEY |
| 400 | INVALID_CURSOR |
| 401 | UNAUTHENTICATED |
| 401 | INVALID_TOKEN |
| 403 | FORBIDDEN |
| 404 | RESOURCE_NOT_FOUND |
| 409 | ALREADY_ENROLLED |
| 409 | SUBJECT_DUPLICATE |
| 409 | SECTION_FULL |
| 409 | SCHEDULE_CONFLICT |
| 409 | CREDIT_LIMIT_EXCEEDED |
| 409 | REGISTRATION_CLOSED |
| 409 | REGISTRATION_NOT_OPEN |
| 409 | TERM_NOT_READY |
| 409 | SECTION_NOT_READY |
| 409 | TERM_NOT_CLOSED |
| 409 | CLOSING_NOT_ALLOWED_YET |
| 409 | INVOICE_NOT_ISSUED |
| 409 | PAYMENT_ALREADY_RECORDED |
| 409 | IDEMPOTENCY_KEY_REUSED |
| 409 | REQUEST_IN_PROGRESS |
| 409 | INTEGRATION_NOT_REPLAYABLE |
| 409 | STALE_INTEGRATION_TASK |
| 409 | IMMUTABLE_RESOURCE |
| 409 | MAPPING_CONFLICT |
| 409 | CONCURRENT_PREPARATION |
| 409 | SNAPSHOT_CONFLICT |
| 409 | DUPLICATE_CODE |
| 412 | VERSION_MISMATCH |
| 413 | REQUEST_TOO_LARGE |
| 422 | STUDENT_INACTIVE |
| 422 | INVALID_BUSINESS_CONFIGURATION |
| 428 | PRECONDITION_REQUIRED |
| 429 | RATE_LIMIT_EXCEEDED |
| 503 | STUDENT_SERVICE_UNAVAILABLE |
| 503 | CONCURRENT_UPDATE_RETRY |
| 503 | DEPENDENCY_UNAVAILABLE |
| 503 | ELIGIBILITY_EXPIRED |
| 503 | RESOURCE_INTEGRITY_BLOCKED |
| 500 | INTERNAL_ERROR |

## 16.5. Pagination

Ordinary list APIs use:

- page: zero-based integer, default 0.
- size: integer between 1 and 100, default 20.

Response structure:

```json
{
  "items": [],
  "page": 0,
  "size": 20,
  "totalElements": 0,
  "totalPages": 0
}
```

items contains the endpoint-specific resource representation.

Invalid pagination values return 400.

List ordering must be stable and include resource ID as tie-breaker.

Ordinary S1 lists sort by resource ID ascending.

Final registration snapshot uses cursor pagination instead of offset pagination.

## 16.6. Student API

### GET /api/v1/me

Owner: Student.

Role: STUDENT.

Success: HTTP 200.

```json
{
  "studentId": "10000000-0000-4000-8000-000000000001",
  "studentCode": "20260001",
  "fullName": "Demo Student",
  "email": "student01@example.test",
  "status": "ACTIVE",
  "version": 1
}
```

No request body.

No studentId query parameter.

## 16.7. Catalog Read APIs

### GET /api/v1/terms

Roles: STUDENT, ACADEMIC_ADMIN.

Returns paginated terms.

Example term representation:

```json
{
  "termId": "20000000-0000-4000-8000-000000000001",
  "code": "20262",
  "name": "Academic Term 20262",
  "registrationOpenAt": "2026-12-01T01:00:00Z",
  "registrationCloseAt": "2026-12-15T10:00:00Z",
  "paymentDueAt": "2026-12-31T16:59:59Z",
  "preparationStatus": "PREPARED",
  "registrationStatus": "OPEN",
  "version": 3
}
```

Students do not see unprepared draft terms.

registrationStatus is the latest confirmed projection and may be stale.

### GET /api/v1/sections?termId={termId}

Roles: STUDENT, ACADEMIC_ADMIN.

Returns paginated sections.

Example section representation:

```json
{
  "sectionId": "30000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "courseId": "40000000-0000-4000-8000-000000000001",
  "sectionCode": "DBI101-01",
  "courseCode": "DBI101",
  "courseName": "Database Systems",
  "credits": 3,
  "capacity": 40,
  "status": "OPEN",
  "scheduleSlots": [
    {
      "dayOfWeek": 2,
      "startTime": "07:00:00",
      "endTime": "09:00:00"
    }
  ],
  "version": 2
}
```

Students see only published sections belonging to visible terms.

Catalog response does not claim authoritative remaining seat count.

S1 uses catalog IDs and versions from the declared command responses and seed. S4-D05 authorizes the course list below. Other course/detail and resource GETs require a separate contract decision. Duplicate catalog codes return 409 DUPLICATE_CODE.

### GET /api/v1/admin/courses

ACADEMIC_ADMIN only at Gateway and Catalog. Return a §16.5 page of the existing Course representation sorted by courseId ascending. Each item's version supplies the §16.2 If-Match value for PATCH. Keep 412 for stale If-Match and 428 for a missing required If-Match.

### GET /api/v1/admin/term-options

FINANCE_ADMIN or SYSTEM_ADMIN at Gateway and Catalog. Return a §16.5 page sorted by termId ascending with only termId, code and name. FINANCE_ADMIN sees all stored terms, including drafts. SYSTEM_ADMIN sees terms whose preparation status is PREPARED. Use the union for both roles. Filter before count and pagination. A selected termId does not confer authorization or lifecycle eligibility at the destination.

## 16.8. Enrollment APIs

### GET /api/v1/sections/{id}/availability

Roles: STUDENT, ACADEMIC_ADMIN.

Unknown section or term returns 404 RESOURCE_NOT_FOUND. A known section projection awaiting its manifest returns 409 SECTION_NOT_READY.

Response:

```json
{
  "sectionId": "30000000-0000-4000-8000-000000000001",
  "capacity": 40,
  "usedSeats": 35,
  "availableSeats": 5,
  "registrationStatus": "OPEN",
  "asOf": "2026-12-02T03:00:00Z"
}
```

This response is informational.

It is not a seat reservation.

### POST /api/v1/registrations

Role: STUDENT.

Required header: Idempotency-Key.

Request:

```json
{
  "sectionId": "30000000-0000-4000-8000-000000000001"
}
```

Success: HTTP 201.

```json
{
  "registrationId": "50000000-0000-4000-8000-000000000001",
  "studentId": "10000000-0000-4000-8000-000000000001",
  "sectionId": "30000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "status": "ACTIVE",
  "credits": 3,
  "creditsInTerm": 15,
  "enrollmentPairVersion": 1,
  "externalSyncStatus": "PENDING",
  "registeredAt": "2026-12-02T03:00:00Z"
}
```

Success means local registration committed.

It does not mean Moodle synchronization completed.

### DELETE /api/v1/registrations/{id}

Role: STUDENT and resource owner.

Request body: none.

Success: HTTP 204.

Rules:

- Existing CANCELLED registration: 204.
- Existing ACTIVE registration outside registration window: 409.
- Unknown or other student's registration: 404.

### GET /api/v1/registrations/me

Role: STUDENT.

Optional filters:

- termId.
- status: ACTIVE or CANCELLED.
- page.
- size.

Item representation:

```json
{
  "registrationId": "50000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "sectionId": "30000000-0000-4000-8000-000000000001",
  "courseId": "40000000-0000-4000-8000-000000000001",
  "courseCode": "DBI101",
  "credits": 3,
  "status": "ACTIVE",
  "version": 1,
  "enrollmentPairVersion": 1,
  "registeredAt": "2026-12-02T03:00:00Z",
  "cancelledAt": null
}
```

Current integration status is obtained from the Integration API.

Enrollment does not read Integration database.

## 16.9. Billing APIs

### GET /api/v1/invoices/me

Role: STUDENT.

Use Student's authoritative mapping for the verified JWT issuer and subject. Return `404 RESOURCE_NOT_FOUND` when Student confirms no mapping, `200` with an empty page when a mapped student has no matching invoices, and `503 DEPENDENCY_UNAVAILABLE` when a required dependency is unavailable or times out. Preserve the existing `401` and `403` rules and expose only the mapped student's invoices. See [S2-B03](../adr/sdd-v2.0-s2-billing-decisions.md#s2-b03--student-invoice-list-identity-outcomes).

Optional filters:

- termId.
- status.
- page.
- size.

Invoice representation:

```json
{
  "invoiceId": "60000000-0000-4000-8000-000000000001",
  "studentId": "10000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "status": "ISSUED",
  "currency": "VND",
  "totalCredits": 3,
  "amountVnd": 1350000,
  "dueAt": "2026-12-31T16:59:59Z",
  "issuedAt": "2026-12-15T10:05:00Z",
  "paidAt": null,
  "version": 2,
  "lines": [
    {
      "registrationId": "50000000-0000-4000-8000-000000000001",
      "courseId": "40000000-0000-4000-8000-000000000001",
      "courseCode": "DBI101",
      "sectionId": "30000000-0000-4000-8000-000000000001",
      "credits": 3,
      "unitPriceVnd": 450000,
      "lineAmountVnd": 1350000
    }
  ]
}
```

DRAFT, ISSUED, PAID and VOID are supported.

VOID invoices contain zero payable amount and no payable lines.

### POST /api/v1/invoices/{id}/simulate-payment

Role: FINANCE_ADMIN.

Required header: Idempotency-Key. Apply the case-sensitive syntax in §14.1 and the canonical Billing OpenAPI.

Request:

```json
{}
```

Success: HTTP 201.

```json
{
  "paymentId": "70000000-0000-4000-8000-000000000001",
  "invoiceId": "60000000-0000-4000-8000-000000000001",
  "status": "PAID",
  "amountVnd": 1350000,
  "currency": "VND",
  "paymentMethod": "SIMULATED",
  "paidAt": "2026-12-16T02:00:00Z",
  "externalSyncStatus": "PENDING"
}
```

Supplying amountVnd or studentId is invalid.

## 16.10. Academic Administration APIs

All endpoints in this subsection require ACADEMIC_ADMIN.

### POST /api/v1/admin/terms

Request:

```json
{
  "code": "20262",
  "name": "Academic Term 20262",
  "registrationOpenAt": "2026-12-01T01:00:00Z",
  "registrationCloseAt": "2026-12-15T10:00:00Z",
  "paymentDueAt": "2026-12-31T16:59:59Z"
}
```

Response: HTTP 201 with term representation and ETag.

### PATCH /api/v1/admin/terms/{id}

Required: If-Match.

Allowed fields:

- name.
- registrationOpenAt.
- registrationCloseAt.
- paymentDueAt.

At least one field required.

Example:

```json
{
  "paymentDueAt": "2027-01-05T16:59:59Z"
}
```

Success: HTTP 200 with updated term representation.

Only DRAFT terms are editable.

Term code is immutable after creation.

### POST /api/v1/admin/courses

Request:

```json
{
  "code": "DBI101",
  "name": "Database Systems",
  "defaultCredits": 3
}
```

Success: HTTP 201.

```json
{
  "courseId": "40000000-0000-4000-8000-000000000001",
  "code": "DBI101",
  "name": "Database Systems",
  "defaultCredits": 3,
  "version": 1
}
```

### PATCH /api/v1/admin/courses/{id}

Required: If-Match.

Allowed fields:

- code.
- name.
- defaultCredits.

Example:

```json
{
  "name": "Introduction to Database Systems"
}
```

Code changes are forbidden after any associated section is published.

Success: HTTP 200 with course representation.

### POST /api/v1/admin/sections

Request:

```json
{
  "termId": "20000000-0000-4000-8000-000000000001",
  "courseId": "40000000-0000-4000-8000-000000000001",
  "sectionCode": "DBI101-01",
  "credits": 3,
  "capacity": 40,
  "scheduleSlots": [
    {
      "dayOfWeek": 2,
      "startTime": "07:00:00",
      "endTime": "09:00:00"
    }
  ]
}
```

Success: HTTP 201 with section representation.

### PATCH /api/v1/admin/sections/{id}

Required: If-Match.

Allowed fields:

- courseId.
- sectionCode.
- credits.
- capacity.
- scheduleSlots.

termId cannot change.

Example:

```json
{
  "capacity": 35,
  "scheduleSlots": [
    {
      "dayOfWeek": 3,
      "startTime": "09:00:00",
      "endTime": "11:00:00"
    }
  ]
}
```

scheduleSlots replaces the complete slot list.

Only DRAFT sections in an unlocked term may be modified.

Success: HTTP 200 with section representation.

### POST /api/v1/admin/sections/{id}/publish

Request:

```json
{}
```

Success: HTTP 200 with PUBLISHED section representation.

Repeated publish returns HTTP 200 with the stored PUBLISHED representation and ETag even after the term manifest is locked. It performs no mutation, version increment, outbox insertion or mutation audit. A DRAFT section in a locked term returns HTTP 409 IMMUTABLE_RESOURCE.

### POST /api/v1/admin/terms/{id}/prepare

Request:

```json
{}
```

Success: HTTP 202.

```json
{
  "jobId": "80000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "preparationStatus": "PREPARING"
}
```

Repeated command returns the existing preparation job.

### POST /api/v1/admin/terms/{id}/open

Request:

```json
{}
```

Success: HTTP 200 with registration lifecycle representation.

### POST /api/v1/admin/terms/{id}/close

Request:

```json
{}
```

Success: HTTP 200 with registration lifecycle representation.

Closing before registrationCloseAt returns 409.

### GET /api/v1/admin/terms/{id}/registration-status

Success: HTTP 200.

```json
{
  "termId": "20000000-0000-4000-8000-000000000001",
  "preparationStatus": "PREPARED",
  "registrationStatus": "OPEN",
  "registrationVersion": 3,
  "expectedSections": 1,
  "receivedSections": 1,
  "closureId": null,
  "lastErrorCode": null,
  "updatedAt": "2026-12-01T01:00:00Z"
}
```

This endpoint queries authoritative Enrollment status when it exists.

For T-039, read preparation progress in the [approved headers of the existing Enrollment GET](../adr/sdd-v2.0-corrections.md#enrollment-registration-progress-for-catalog-t-039).

## 16.11. Finance Administration APIs

### GET /api/v1/admin/terms/{id}/fee-policy

FINANCE_ADMIN only at Gateway and Billing. Read the Billing-owned policy by term ID. Return 200 with the existing FeePolicy representation and the strong ETag for its current version on DRAFT and FROZEN. A missing policy returns 404 RESOURCE_NOT_FOUND. Storage dependency failure returns 503 DEPENDENCY_UNAVAILABLE. This is a read-only operation: version and freeze state are preserved. The Catalog internal GET and service scope in §17.4 retain their current semantics.

### PUT /api/v1/admin/terms/{id}/fee-policy

Role: FINANCE_ADMIN.

Request:

```json
{
  "unitPriceVnd": 450000,
  "currency": "VND"
}
```

For existing policy updates, If-Match is required.

New policy creation returns 201.

Existing DRAFT update returns 200.

FROZEN policy modification returns 409 IMMUTABLE_RESOURCE.

Response:

```json
{
  "feePolicyId": "61000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "unitPriceVnd": 450000,
  "currency": "VND",
  "status": "DRAFT",
  "version": 1,
  "frozenAt": null
}
```

### POST /api/v1/admin/terms/{id}/finalize-invoices

Role: FINANCE_ADMIN.

Request:

```json
{}
```

Success: HTTP 202.

```json
{
  "runId": "62000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "closureId": "21000000-0000-4000-8000-000000000001",
  "status": "PENDING"
}
```

### GET /api/v1/admin/terms/{id}/finalization-status

Role: FINANCE_ADMIN.

Response:

```json
{
  "runId": "62000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "status": "SUCCESS",
  "expectedRegistrationCount": 100,
  "loadedRegistrationCount": 100,
  "issuedInvoiceCount": 40,
  "voidInvoiceCount": 3,
  "lastErrorCode": null,
  "completedAt": "2026-12-15T10:05:00Z"
}
```

### GET /api/v1/admin/invoices?termId={termId}

Role: FINANCE_ADMIN.

Returns paginated invoice representations.

Optional status filter.

## 16.12. Integration Status APIs

### GET /api/v1/registrations/{id}/sync-status

Role: STUDENT owner or SYSTEM_ADMIN.

Response:

```json
{
  "resourceId": "50000000-0000-4000-8000-000000000001",
  "target": "MOODLE",
  "resourceKey": "10000000-0000-4000-8000-000000000001:30000000-0000-4000-8000-000000000001",
  "desiredVersion": 1,
  "desiredState": "ENROLLED",
  "syncStatus": "SUCCESS",
  "updatedAt": "2026-12-02T03:00:03Z",
  "lastErrorCode": null
}
```

For a registration that exists and is authorized, return HTTP 200. If Integration has no target_state for the pair or its desiredVersion is behind the authoritative registration version, return the following eight fields without creating a target_state or task:

| Field | Value before matching event ingestion |
|---|---|
| resourceId | registrationId |
| target | MOODLE |
| resourceKey | studentId:sectionId |
| desiredVersion | Authoritative enrollmentPairVersion |
| desiredState | ENROLLED for ACTIVE or UNENROLLED for CANCELLED |
| syncStatus | PENDING |
| updatedAt | Authoritative Registration Ownership updatedAt (§17.8) |
| lastErrorCode | null |

For a matching version use the corresponding target_state. If a newer desired version is known, return SUPERSEDED for that historical registration synchronization view. Apply the existing authorization, resource-not-found and dependency error semantics before deriving a response.

### GET /api/v1/invoices/{id}/sync-status

Roles:

- STUDENT owner.
- FINANCE_ADMIN.
- SYSTEM_ADMIN.

Response:

```json
{
  "resourceId": "60000000-0000-4000-8000-000000000001",
  "target": "ACCOUNTING",
  "resourceKey": "70000000-0000-4000-8000-000000000001",
  "desiredVersion": 1,
  "desiredState": "POSTED",
  "syncStatus": "SUCCESS",
  "updatedAt": "2026-12-16T02:00:04Z",
  "lastErrorCode": null
}
```

All eight shown fields are required. `resourceId` is a non-null UUID and `target` is ACCOUNTING. `resourceKey` is a nullable string, `desiredVersion` is a nullable positive integer, and `desiredState` is POSTED or null. `syncStatus` is a non-null enum covering the Integration synchronization states and NOT_APPLICABLE. `updatedAt` is a non-null UTC date-time and `lastErrorCode` is a nullable string.

- An invoice that has not reached PAID returns NOT_APPLICABLE, with null `resourceKey`, `desiredVersion`, `desiredState` and `lastErrorCode`. Read `updatedAt` from the authoritative invoice's `updated_at`.
- A PAID invoice whose event has not reached Integration returns PENDING, with `resourceKey` equal to `paymentId`, `desiredVersion` equal to 1, `desiredState` equal to POSTED, `updatedAt` equal to invoice `paidAt` and null `lastErrorCode`.
- After Integration receives the event, use the corresponding `target_state` synchronization status and timestamp.

No Accounting integration task is created before payment is recorded. Use `paymentId` as the Accounting resource key. Dependency unavailability returns the appropriate dependency error. If Integration cannot be reached, the frontend displays UNKNOWN.

## 16.13. Integration Management APIs

All management endpoints require SYSTEM_ADMIN.

### GET /api/v1/integrations/tasks

Filters:

- target.
- status.
- page.
- size.

### GET /api/v1/integrations/tasks/{id}

Task representation:

```json
{
  "taskId": "81000000-0000-4000-8000-000000000001",
  "eventId": "82000000-0000-4000-8000-000000000001",
  "target": "MOODLE",
  "operation": "ENROL",
  "resourceKey": "10000000-0000-4000-8000-000000000001:30000000-0000-4000-8000-000000000001",
  "desiredVersion": 1,
  "status": "FAILED_NONRETRYABLE",
  "attempts": 0,
  "totalAttempts": 0,
  "retryCycle": 0,
  "lastErrorCode": "MAPPING_NOT_FOUND",
  "remoteReference": null,
  "updatedAt": "2026-12-02T03:00:04Z"
}
```

Task list and detail expose the persisted outcome after verified reconciliation on the same task, including SUCCESS or FAILED_NONRETRYABLE as authorized in §24. Historical tasks that completed successfully still report SUCCESS after a newer desired version arrives. attempts and totalAttempts count logical worker executions, and all three counters including retryCycle are unchanged by read-only reconciliation. Earlier failure evidence remains auditable (§24).

### POST /api/v1/integrations/tasks/{id}/replay

Required: Idempotency-Key.

Request:

```json
{
  "reason": "Verified missing Moodle course mapping"
}
```

reason length: 1 to 1000 characters.

Success: HTTP 202 with existing task representation in PENDING.

Replay does not create another payment or registration.

### GET /api/v1/integrations/mappings

Optional filters:

- entityType.
- status.
- page.
- size.

### PUT /api/v1/integrations/mappings/{entityType}/{internalId}

entityType:

- STUDENT.
- SECTION.

Request:

```json
{
  "externalId": 42,
  "reason": "Verified Moodle test instance mapping"
}
```

Target instance is determined by configuration.

The API does not accept arbitrary external URLs.

Success response:

```json
{
  "mappingId": "83000000-0000-4000-8000-000000000001",
  "targetInstanceId": "moodle-demo",
  "entityType": "SECTION",
  "internalId": "30000000-0000-4000-8000-000000000001",
  "externalId": 42,
  "mappingVersion": 1,
  "status": "VERIFIED",
  "immutable": false,
  "verifiedAt": "2026-12-01T00:30:00Z"
}
```

Create returns 201.

Eligible correction returns 200.

Existing mapping update requires If-Match.

### GET /api/v1/integrations/dead-messages

Returns paginated metadata.

Example item:

```json
{
  "deadMessageId": "84000000-0000-4000-8000-000000000001",
  "eventId": null,
  "sourceQueue": "sdu.integration.events.v1",
  "routingKey": "university.enrollment.created.v1",
  "errorCode": "INVALID_EVENT_SCHEMA",
  "status": "OPEN",
  "receivedAt": "2026-12-02T03:00:00Z"
}
```

Raw protected payload is not returned.

### POST /api/v1/integrations/reconcile

Request:

```json
{
  "target": "MOODLE",
  "resourceKey": "10000000-0000-4000-8000-000000000001:30000000-0000-4000-8000-000000000001",
  "reason": "Operator requested remote state verification"
}
```

Success: HTTP 202.

```json
{
  "target": "MOODLE",
  "accepted": true,
  "scheduledAt": "2026-12-02T03:01:00Z"
}
```

The command schedules durable reconciliation by updating next_reconcile_at.

It does not execute arbitrary raw external requests.

### GET /api/v1/integrations/audit

SYSTEM_ADMIN only at Gateway and Integration. Return a §16.5 page filtered by optional taskId and correlationId before count and pagination. Order by createdAt descending, then auditId descending. The closed response item contains auditId, nullable taskId and eventId, action, outcome, correlationId and UTC createdAt. Actor, reason and metadata remain in protected audit storage. The read does not mutate integration state. S4 provides the read contract and operator runbook.

## 16.14. Analytics APIs

### GET /api/v1/dashboard

Roles:

- ACADEMIC_ADMIN.
- FINANCE_ADMIN.
- SYSTEM_ADMIN.

Required query parameter: termId.

Response:

```json
{
  "termId": "20000000-0000-4000-8000-000000000001",
  "asOf": "2026-12-16T02:01:00Z",
  "freshnessStatus": "FRESH",
  "snapshotComplete": true,
  "academic": {
    "activeRegistrations": 100,
    "totalRegisteredCredits": 300,
    "lowCreditAlerts": 12
  },
  "financial": {
    "issuedInvoices": 40,
    "paidInvoices": 20,
    "issuedAmountVnd": "135000000",
    "paidAmountVnd": "67500000",
    "overdueInvoices": 0
  },
  "integration": {
    "pendingTasks": 2,
    "successfulTasks": 118,
    "failedTasks": 0
  }
}
```

Only role-authorized sections are returned.

Unauthorized sections and sections without an established population are omitted. All included sections use one consistent Analytics-local read snapshot and one UTC asOf.

- Academic OPEN uses the count and credit sum of ACTIVE registration heads. CLOSED uses the verified final rows for the exact closure. lowCreditAlerts counts OPEN LOW_CREDITS alerts for the term.
- Financial issued count/amount includes ISSUED and PAID. Paid count/amount includes PAID only. overdueInvoices counts ISSUED with dueAt <= asOf. DRAFT and VOID are excluded.
- Integration counts the latest head once per (target, resourceKey) with the requested termId. PENDING, PROCESSING and RETRYING count as pending, SUCCESS as successful, and FAILED/FAILED_NONRETRYABLE as failed. SUPERSEDED and null termId are excluded from term buckets. These are current logical synchronization targets.
- issuedAmountVnd and paidAmountVnd are exact whole-VND decimal strings matching `^(0|[1-9][0-9]*)$`. Compute with exact integer arithmetic and format in the browser without conversion to floating point or JavaScript Number. Other monetary contracts retain §11.1.
- A valid but unobserved term returns 200 INCOMPLETE and snapshotComplete=false. See §25.7 for the observation and completeness rules.

### GET /api/v1/alerts

Required roles: authorized administrative role.

Filters:

- termId.
- ruleCode.
- status.
- page.
- size.

Example item:

```json
{
  "alertId": "85000000-0000-4000-8000-000000000001",
  "ruleCode": "LOW_CREDITS",
  "ruleVersion": 1,
  "studentId": "10000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "severity": "WARNING",
  "status": "OPEN",
  "evidence": {
    "studentId": "10000000-0000-4000-8000-000000000001",
    "termId": "20000000-0000-4000-8000-000000000001",
    "activeCredits": 9,
    "threshold": 12,
    "closureId": "21000000-0000-4000-8000-000000000001",
    "cohortAsOf": "2026-12-15T10:00:01Z"
  },
  "detectedAt": "2026-12-15T10:05:00Z",
  "resolvedAt": null
}
```

Each alert selects its evidence schema by `ruleCode` using OpenAPI `oneOf`. Each listed property in §§25.3–25.5 is required and unknown evidence properties are rejected. RESOLVED alerts retain their most recent violation evidence. `resolvedAt` records the time of resolution.

---

# 17. Internal REST Contracts

## 17.1. Student Identity

### GET /internal/v1/students/by-sub/{sub}

Required scope: student.identity.read.

Required query parameter: issuer.
Resolve the exact subject under the configured, verified issuer. A caller-supplied issuer is only a lookup selector and does not establish trust. The endpoint remains internal and requires an authorized service credential.

Response:

```json
{
  "studentId": "10000000-0000-4000-8000-000000000001",
  "issuer": "https://sdu.local/realms/sdu",
  "subject": "11000000-0000-4000-8000-000000000001"
}
```

Unknown identity returns 404.

## 17.2. Student Eligibility

### GET /internal/v1/students/{id}/eligibility

Required scope: student.eligibility.read.

Response:

```json
{
  "studentId": "10000000-0000-4000-8000-000000000001",
  "status": "ACTIVE",
  "eligible": true,
  "statusVersion": 1,
  "checkedAt": "2026-12-02T02:59:59Z"
}
```

eligible is true if and only if status is ACTIVE.

Status and version are read consistently from the same student row.

## 17.3. Student Cohort

### GET /internal/v1/students?status=ACTIVE

Required scope: student.cohort.read.

MVP returns an atomic, consistently read cohort snapshot in a single response.

Response:

```json
{
  "cohortId": "12000000-0000-4000-8000-000000000001",
  "asOf": "2026-12-15T10:01:00Z",
  "totalStudents": 1,
  "students": [
    {
      "studentId": "10000000-0000-4000-8000-000000000001"
    }
  ]
}
```

The snapshot contains no email or name.

Analytics persists the complete response atomically before using it.

Cohort semantics are ACTIVE students at evaluation snapshot time, not historical exact closing-time status.

MVP demo dataset must be small enough for this bounded single-response cohort contract.

## 17.4. Fee Policy Read

### GET /internal/v1/terms/{id}/fee-policy

Scope: billing.fee-policy.read.

Response: fee-policy representation.

## 17.5. Fee Policy Freeze

### POST /internal/v1/terms/{id}/fee-policy/freeze

Scope: billing.fee-policy.freeze.

Request:

```json
{
  "manifestVersion": 1
}
```

Response:

```json
{
  "feePolicyId": "61000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "unitPriceVnd": 450000,
  "currency": "VND",
  "status": "FROZEN",
  "version": 2,
  "frozenAt": "2026-11-30T08:00:00Z"
}
```

Natural business idempotency is based on termId.

## 17.6. Enrollment Lifecycle

Endpoints:

- POST /internal/v1/terms/{id}/open.
- POST /internal/v1/terms/{id}/close.
- GET /internal/v1/terms/{id}/registration-status.

Mutation scope: enrollment.term.manage.

Read scope: enrollment.term.read.

The registration-status GET returns the Lifecycle body and the response headers `X-Expected-Sections`, `X-Received-Sections` and `X-Lifecycle-Updated-At`. It includes `X-Lifecycle-Last-Error-Code` when Enrollment reports a preparation failure. The read includes only manifest entries with matching section snapshots in the received count.

Open and close request body:

```json
{}
```

Closed lifecycle response:

```json
{
  "termId": "20000000-0000-4000-8000-000000000001",
  "status": "CLOSED",
  "version": 4,
  "registrationOpenAt": "2026-12-01T01:00:00Z",
  "registrationCloseAt": "2026-12-15T10:00:00Z",
  "paymentDueAt": "2026-12-31T16:59:59Z",
  "feePolicyId": "61000000-0000-4000-8000-000000000001",
  "closureId": "21000000-0000-4000-8000-000000000001",
  "registrationCount": 0,
  "snapshotHash": "4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945",
  "closedAt": "2026-12-15T10:00:01Z"
}
```

The example hash corresponds to an empty canonical JSON array.

Before CLOSED, closureId, registrationCount, snapshotHash and closedAt are null.

## 17.7. Final Registration Snapshot

### GET /internal/v1/terms/{termId}/registrations

Scope: enrollment.snapshot.read.

Required query parameter:

- closureId.

Optional:

- cursor.
- size, default 100, maximum 100.

Response:

```json
{
  "termId": "20000000-0000-4000-8000-000000000001",
  "closureId": "21000000-0000-4000-8000-000000000001",
  "totalRegistrations": 1,
  "items": [
    {
      "registrationId": "50000000-0000-4000-8000-000000000001",
      "studentId": "10000000-0000-4000-8000-000000000001",
      "termId": "20000000-0000-4000-8000-000000000001",
      "sectionId": "30000000-0000-4000-8000-000000000001",
      "courseId": "40000000-0000-4000-8000-000000000001",
      "courseCode": "DBI101",
      "credits": 3
    }
  ],
  "nextCursor": null
}
```

The authoritative snapshot hash is obtained from the lifecycle response.

Cursor semantics:

- Encodes closureId and last returned registrationId.
- Uses URL-safe encoding.
- Is validated against the requested closureId.
- Results are ordered by registrationId.
- Next page uses registrationId greater than the last returned ID.

A cursor is not an authentication mechanism.

Requests before CLOSED are rejected.

Malformed cursors and cursors tied to a different closure return 400 INVALID_CURSOR. A request closureId that differs from the authoritative closure returns 409 SNAPSHOT_CONFLICT.

## 17.8. Registration Ownership

### GET /internal/v1/registrations/{id}/ownership

Scope: enrollment.ownership.read.

Response:

```json
{
  "registrationId": "50000000-0000-4000-8000-000000000001",
  "studentId": "10000000-0000-4000-8000-000000000001",
  "sectionId": "30000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "status": "ACTIVE",
  "enrollmentPairVersion": 1,
  "updatedAt": "2026-12-02T03:00:00Z"
}
```

updatedAt is a required non-null UTC date-time. Enrollment returns registrations.registered_at for ACTIVE and registrations.cancelled_at for CANCELLED.

## 17.9. Invoice Ownership

### GET /internal/v1/invoices/{id}/ownership

Scope: billing.ownership.read.

Response:

```json
{
  "invoiceId": "60000000-0000-4000-8000-000000000001",
  "studentId": "10000000-0000-4000-8000-000000000001",
  "termId": "20000000-0000-4000-8000-000000000001",
  "status": "PAID",
  "paymentId": "70000000-0000-4000-8000-000000000001",
  "updatedAt": "2026-12-16T02:00:00Z",
  "paidAt": "2026-12-16T02:00:00Z"
}
```

`paymentId` and `paidAt` are required fields and are null before payment. `updatedAt` is a required non-null UTC date-time from `invoices.updated_at`. `paidAt` is a UTC date-time sourced from `invoices.paid_at` when the invoice is PAID.

---

# 18. Event Contract

## 18.1. Event Registry

| Event | Producer | Consumers | Routing Key |
|---|---|---|---|
| StudentStatusChanged.v1 | Student | Analytics | university.student.status-changed.v1 |
| SectionPublished.v1 | Catalog | Enrollment, Analytics | university.catalog.section-published.v1 |
| TermRegistrationPrepared.v1 | Catalog | Enrollment | university.catalog.term-prepared.v1 |
| TermRegistrationReady.v1 | Enrollment | Catalog | university.enrollment.term-ready.v1 |
| TermRegistrationOpened.v1 | Enrollment | Catalog, Billing, Analytics | university.enrollment.term-opened.v1 |
| TermRegistrationClosed.v1 | Enrollment | Catalog, Billing, Analytics | university.enrollment.term-closed.v1 |
| EnrollmentCreated.v1 | Enrollment | Billing, Analytics, Integration | university.enrollment.created.v1 |
| EnrollmentCancelled.v1 | Enrollment | Billing, Analytics, Integration | university.enrollment.cancelled.v1 |
| InvoiceIssued.v1 | Billing | Analytics | university.billing.invoice-issued.v1 |
| PaymentRecorded.v1 | Billing | Analytics, Integration | university.billing.payment-recorded.v1 |
| IntegrationStatusChanged.v1 | Integration | Analytics | university.integration.status-changed.v1 |

These are the only domain event types in MVP.

VOID invoices do not require a domain event because Analytics does not maintain DRAFT invoice statistics.

Analytics financial projections begin at ISSUED.

## 18.2. Event Envelope

Required fields:

| Field | Type |
|---|---|
| eventId | UUID |
| eventType | String enum from registry |
| occurredAt | UTC date-time |
| correlationId | UUID |
| causationId | UUID or null |
| aggregateType | String |
| aggregateId | UUID |
| aggregateVersion | Positive integer |
| producer | String |
| data | Event-specific JSON object |

causationId is null for root commands.

Aggregate ordering scope:

(producer, aggregateType, aggregateId).

Event timestamps are not ordering guarantees.

Registration events use aggregate version 1 for Create and 2 for Cancel. Lifecycle versions increase along the authoritative transition path. For a repeated eventId, compare the canonical hash of the entire envelope. For equal versions within one aggregate ordering scope, compare canonical full-state data hashes. Quarantine a conflict and retain the original state. Identical equal-version data records IGNORED_EQUAL when delivered under a distinct event ID.

## 18.3. Aggregate Types

| Event Group | Aggregate Type | Aggregate ID |
|---|---|---|
| Student status | Student | studentId |
| Section published | Section | sectionId |
| Term prepared | CatalogTerm | termId |
| Term ready/opened/closed | EnrollmentTerm | termId |
| Enrollment created/cancelled | Registration | registrationId |
| Invoice issued/payment recorded | Invoice | invoiceId |
| Integration status | IntegrationTargetState | targetStateId |

PaymentRecorded uses invoiceId as aggregateId.

paymentId remains the Accounting idempotency key.

## 18.4. StudentStatusChanged.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000001",
  "eventType": "StudentStatusChanged.v1",
  "occurredAt": "2026-11-30T01:00:00Z",
  "correlationId": "90000000-0000-4000-8000-000000000001",
  "causationId": null,
  "aggregateType": "Student",
  "aggregateId": "10000000-0000-4000-8000-000000000001",
  "aggregateVersion": 1,
  "producer": "student-service",
  "data": {
    "studentId": "10000000-0000-4000-8000-000000000001",
    "status": "ACTIVE",
    "statusVersion": 1
  }
}
```

All data fields are required.

statusVersion equals aggregateVersion.

No student name, email, credential or Keycloak token is included.

## 18.5. SectionPublished.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000002",
  "eventType": "SectionPublished.v1",
  "occurredAt": "2026-11-30T02:00:00Z",
  "correlationId": "90000000-0000-4000-8000-000000000002",
  "causationId": null,
  "aggregateType": "Section",
  "aggregateId": "30000000-0000-4000-8000-000000000001",
  "aggregateVersion": 2,
  "producer": "catalog-service",
  "data": {
    "sectionId": "30000000-0000-4000-8000-000000000001",
    "termId": "20000000-0000-4000-8000-000000000001",
    "courseId": "40000000-0000-4000-8000-000000000001",
    "sectionCode": "DBI101-01",
    "courseCode": "DBI101",
    "courseName": "Database Systems",
    "credits": 3,
    "capacity": 40,
    "snapshotVersion": 2,
    "snapshotHash": "65d091c34c50605a46662932f7e79910a50b4b85aca8c48f83897eff716161b2",
    "publishedAt": "2026-11-30T02:00:00Z",
    "scheduleSlots": [
      {
        "dayOfWeek": 2,
        "startTime": "07:00:00",
        "endTime": "09:00:00"
      }
    ]
  }
}
```

All fields are required.

The example digest is computed from the displayed section snapshot under §11.3.

Executable contract fixtures MUST calculate snapshotHash from the specified canonical serialization.

## 18.6. TermRegistrationPrepared.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000003",
  "eventType": "TermRegistrationPrepared.v1",
  "occurredAt": "2026-11-30T08:00:00Z",
  "correlationId": "90000000-0000-4000-8000-000000000003",
  "causationId": null,
  "aggregateType": "CatalogTerm",
  "aggregateId": "20000000-0000-4000-8000-000000000001",
  "aggregateVersion": 3,
  "producer": "catalog-service",
  "data": {
    "termId": "20000000-0000-4000-8000-000000000001",
    "manifestVersion": 1,
    "manifestHash": "bccbf6dc2fdcf8cc0d3dcc352b8b534bd7a5bd91ee363f25236289e11d677ff9",
    "registrationOpenAt": "2026-12-01T01:00:00Z",
    "registrationCloseAt": "2026-12-15T10:00:00Z",
    "paymentDueAt": "2026-12-31T16:59:59Z",
    "expectedSections": [
      {
        "sectionId": "30000000-0000-4000-8000-000000000001",
        "snapshotVersion": 2,
        "snapshotHash": "65d091c34c50605a46662932f7e79910a50b4b85aca8c48f83897eff716161b2"
      }
    ],
    "feePolicy": {
      "feePolicyId": "61000000-0000-4000-8000-000000000001",
      "unitPriceVnd": 450000,
      "currency": "VND",
      "status": "FROZEN",
      "version": 2
    }
  }
}
```

All fields are required.

expectedSections contains between 1 and 1000 unique section IDs.

The manifest hash is computed under §11.4 with the referenced section hash from §18.5.

## 18.7. TermRegistrationReady.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000004",
  "eventType": "TermRegistrationReady.v1",
  "occurredAt": "2026-11-30T08:00:02Z",
  "correlationId": "90000000-0000-4000-8000-000000000003",
  "causationId": "a0000000-0000-4000-8000-000000000003",
  "aggregateType": "EnrollmentTerm",
  "aggregateId": "20000000-0000-4000-8000-000000000001",
  "aggregateVersion": 2,
  "producer": "enrollment-service",
  "data": {
    "termId": "20000000-0000-4000-8000-000000000001",
    "status": "READY",
    "termVersion": 2,
    "registrationOpenAt": "2026-12-01T01:00:00Z",
    "registrationCloseAt": "2026-12-15T10:00:00Z",
    "paymentDueAt": "2026-12-31T16:59:59Z",
    "feePolicyId": "61000000-0000-4000-8000-000000000001",
    "unitPriceVnd": 450000,
    "readyAt": "2026-11-30T08:00:02Z",
    "openedAt": null,
    "closedAt": null,
    "closureId": null,
    "registrationCount": null,
    "snapshotHash": null
  }
}
```

## 18.8. TermRegistrationOpened.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000005",
  "eventType": "TermRegistrationOpened.v1",
  "occurredAt": "2026-12-01T01:00:00Z",
  "correlationId": "90000000-0000-4000-8000-000000000004",
  "causationId": null,
  "aggregateType": "EnrollmentTerm",
  "aggregateId": "20000000-0000-4000-8000-000000000001",
  "aggregateVersion": 3,
  "producer": "enrollment-service",
  "data": {
    "termId": "20000000-0000-4000-8000-000000000001",
    "status": "OPEN",
    "termVersion": 3,
    "registrationOpenAt": "2026-12-01T01:00:00Z",
    "registrationCloseAt": "2026-12-15T10:00:00Z",
    "paymentDueAt": "2026-12-31T16:59:59Z",
    "feePolicyId": "61000000-0000-4000-8000-000000000001",
    "unitPriceVnd": 450000,
    "readyAt": "2026-11-30T08:00:02Z",
    "openedAt": "2026-12-01T01:00:00Z",
    "closedAt": null,
    "closureId": null,
    "registrationCount": null,
    "snapshotHash": null
  }
}
```

## 18.9. TermRegistrationClosed.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000006",
  "eventType": "TermRegistrationClosed.v1",
  "occurredAt": "2026-12-15T10:00:01Z",
  "correlationId": "90000000-0000-4000-8000-000000000005",
  "causationId": null,
  "aggregateType": "EnrollmentTerm",
  "aggregateId": "20000000-0000-4000-8000-000000000001",
  "aggregateVersion": 4,
  "producer": "enrollment-service",
  "data": {
    "termId": "20000000-0000-4000-8000-000000000001",
    "status": "CLOSED",
    "termVersion": 4,
    "registrationOpenAt": "2026-12-01T01:00:00Z",
    "registrationCloseAt": "2026-12-15T10:00:00Z",
    "paymentDueAt": "2026-12-31T16:59:59Z",
    "feePolicyId": "61000000-0000-4000-8000-000000000001",
    "unitPriceVnd": 450000,
    "readyAt": "2026-11-30T08:00:02Z",
    "openedAt": "2026-12-01T01:00:00Z",
    "closedAt": "2026-12-15T10:00:01Z",
    "closureId": "21000000-0000-4000-8000-000000000001",
    "registrationCount": 0,
    "snapshotHash": "4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945"
  }
}
```

Lifecycle events contain full lifecycle state.

All listed fields are required, including explicitly nullable fields.

Closed events require non-null closureId, closedAt, registrationCount and snapshotHash.

openedAt may be null if a term closed without opening.

## 18.10. EnrollmentCreated.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000007",
  "eventType": "EnrollmentCreated.v1",
  "occurredAt": "2026-12-02T03:00:00Z",
  "correlationId": "90000000-0000-4000-8000-000000000006",
  "causationId": null,
  "aggregateType": "Registration",
  "aggregateId": "50000000-0000-4000-8000-000000000001",
  "aggregateVersion": 1,
  "producer": "enrollment-service",
  "data": {
    "registrationId": "50000000-0000-4000-8000-000000000001",
    "studentId": "10000000-0000-4000-8000-000000000001",
    "termId": "20000000-0000-4000-8000-000000000001",
    "sectionId": "30000000-0000-4000-8000-000000000001",
    "courseId": "40000000-0000-4000-8000-000000000001",
    "courseCode": "DBI101",
    "credits": 3,
    "status": "ACTIVE",
    "enrollmentPairVersion": 1,
    "registeredAt": "2026-12-02T03:00:00Z",
    "cancelledAt": null
  }
}
```

## 18.11. EnrollmentCancelled.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000008",
  "eventType": "EnrollmentCancelled.v1",
  "occurredAt": "2026-12-03T03:00:00Z",
  "correlationId": "90000000-0000-4000-8000-000000000007",
  "causationId": null,
  "aggregateType": "Registration",
  "aggregateId": "50000000-0000-4000-8000-000000000001",
  "aggregateVersion": 2,
  "producer": "enrollment-service",
  "data": {
    "registrationId": "50000000-0000-4000-8000-000000000001",
    "studentId": "10000000-0000-4000-8000-000000000001",
    "termId": "20000000-0000-4000-8000-000000000001",
    "sectionId": "30000000-0000-4000-8000-000000000001",
    "courseId": "40000000-0000-4000-8000-000000000001",
    "courseCode": "DBI101",
    "credits": 3,
    "status": "CANCELLED",
    "enrollmentPairVersion": 2,
    "registeredAt": "2026-12-02T03:00:00Z",
    "cancelledAt": "2026-12-03T03:00:00Z"
  }
}
```

Create and Cancel carry the same full registration fields under their event-specific schemas. Each schema constrains event identity, version and state.

Cancel does not require the consumer to have processed Create.

Registration examples illustrate a registration that was later canceled.

Other invoice and payment examples are independent contract fixtures.

## 18.12. InvoiceIssued.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000009",
  "eventType": "InvoiceIssued.v1",
  "occurredAt": "2026-12-15T10:05:00Z",
  "correlationId": "90000000-0000-4000-8000-000000000008",
  "causationId": null,
  "aggregateType": "Invoice",
  "aggregateId": "60000000-0000-4000-8000-000000000001",
  "aggregateVersion": 2,
  "producer": "billing-service",
  "data": {
    "invoiceId": "60000000-0000-4000-8000-000000000001",
    "studentId": "10000000-0000-4000-8000-000000000001",
    "termId": "20000000-0000-4000-8000-000000000001",
    "closureId": "21000000-0000-4000-8000-000000000001",
    "feePolicyId": "61000000-0000-4000-8000-000000000001",
    "status": "ISSUED",
    "totalCredits": 3,
    "amountVnd": 1350000,
    "currency": "VND",
    "dueAt": "2026-12-31T16:59:59Z",
    "issuedAt": "2026-12-15T10:05:00Z",
    "paidAt": null,
    "paymentId": null
  }
}
```

## 18.13. PaymentRecorded.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000010",
  "eventType": "PaymentRecorded.v1",
  "occurredAt": "2026-12-16T02:00:00Z",
  "correlationId": "90000000-0000-4000-8000-000000000009",
  "causationId": null,
  "aggregateType": "Invoice",
  "aggregateId": "60000000-0000-4000-8000-000000000001",
  "aggregateVersion": 3,
  "producer": "billing-service",
  "data": {
    "invoiceId": "60000000-0000-4000-8000-000000000001",
    "paymentId": "70000000-0000-4000-8000-000000000001",
    "studentId": "10000000-0000-4000-8000-000000000001",
    "termId": "20000000-0000-4000-8000-000000000001",
    "closureId": "21000000-0000-4000-8000-000000000001",
    "feePolicyId": "61000000-0000-4000-8000-000000000001",
    "status": "PAID",
    "invoiceVersion": 3,
    "totalCredits": 3,
    "amountVnd": 1350000,
    "currency": "VND",
    "paymentMethod": "SIMULATED",
    "dueAt": "2026-12-31T16:59:59Z",
    "issuedAt": "2026-12-15T10:05:00Z",
    "paidAt": "2026-12-16T02:00:00Z"
  }
}
```

PaymentRecorded provides sufficient full invoice state for Analytics to process it before InvoiceIssued.

## 18.14. IntegrationStatusChanged.v1

```json
{
  "eventId": "a0000000-0000-4000-8000-000000000011",
  "eventType": "IntegrationStatusChanged.v1",
  "occurredAt": "2026-12-16T02:00:04Z",
  "correlationId": "90000000-0000-4000-8000-000000000009",
  "causationId": "a0000000-0000-4000-8000-000000000010",
  "aggregateType": "IntegrationTargetState",
  "aggregateId": "86000000-0000-4000-8000-000000000001",
  "aggregateVersion": 3,
  "producer": "integration-service",
  "data": {
    "taskId": "81000000-0000-4000-8000-000000000001",
    "target": "ACCOUNTING",
    "resourceKey": "70000000-0000-4000-8000-000000000001",
    "sourceAggregateId": "60000000-0000-4000-8000-000000000001",
    "studentId": "10000000-0000-4000-8000-000000000001",
    "termId": "20000000-0000-4000-8000-000000000001",
    "desiredVersion": 1,
    "statusVersion": 3,
    "syncStatus": "SUCCESS",
    "lastErrorCode": null,
    "updatedAt": "2026-12-16T02:00:04Z"
  }
}
```

statusVersion is monotonic per target_state resource.

statusVersion equals aggregateVersion.

Publishing historical task state MUST NOT overwrite latest target_state status.

## 18.15. Event Validation Rules

All event payload fields shown in the corresponding contract are required.

Nullable fields may contain null only where specified.

JSON Schema requirements:

- additionalProperties: false for event envelope and domain payload.
- UUID format for domain IDs.
- date-time format for timestamps.
- Positive integer versions.
- Integer credits between 1 and 6.
- Integer capacity between 1 and 1000.
- Integer monetary amounts.
- Enumerated statuses.
- Currency const VND.
- SHA-256 digest pattern of 64 lowercase hexadecimal characters.
- Array cardinality constraints.
- Cross-field semantic validation in application code.

JSON Schema validation is followed by business consistency validation.

Consumers MUST NOT silently accept unsupported event versions.

## 18.16. Consumer Ordering

For a full-state aggregate event:

- Incoming version greater than stored version: apply.
- Incoming version lower than the applied head: ignore as stale, after checking any retained fingerprint for that version under §20.3.
- Equal version and identical normalized state: idempotent no-op.
- Equal version and conflicting normalized state: quarantine.

EventId duplicates are checked independently of aggregate versions.

An ignored stale event is recorded in inbox before ACK.

Integration uses enrollmentPairVersion rather than registration aggregateVersion for Moodle desired state.

---

# 19. RabbitMQ Topology

## 19.1. Exchanges

| Name | Type | Durable |
|---|---|---|
| sdu.domain.events.v1 | topic | true |
| sdu.dead-letter.v1 | direct | true |

## 19.2. Main Queues

| Queue | Consumer |
|---|---|
| sdu.catalog.events.v1 | Catalog |
| sdu.enrollment.events.v1 | Enrollment |
| sdu.billing.events.v1 | Billing |
| sdu.analytics.events.v1 | Analytics |
| sdu.integration.events.v1 | Integration |

Each domain consumer receives its own queue.

Different domains MUST NOT compete for the same queue.

## 19.3. Queue Bindings

### sdu.catalog.events.v1

- university.enrollment.term-ready.v1
- university.enrollment.term-opened.v1
- university.enrollment.term-closed.v1

### sdu.enrollment.events.v1

- university.catalog.section-published.v1
- university.catalog.term-prepared.v1

### sdu.billing.events.v1

- university.enrollment.term-opened.v1
- university.enrollment.term-closed.v1
- university.enrollment.created.v1
- university.enrollment.cancelled.v1

### sdu.analytics.events.v1

- university.student.status-changed.v1
- university.catalog.section-published.v1
- university.enrollment.term-opened.v1
- university.enrollment.term-closed.v1
- university.enrollment.created.v1
- university.enrollment.cancelled.v1
- university.billing.invoice-issued.v1
- university.billing.payment-recorded.v1
- university.integration.status-changed.v1

### sdu.integration.events.v1

- university.enrollment.created.v1
- university.enrollment.cancelled.v1
- university.billing.payment-recorded.v1

## 19.4. Dead-letter Queues

| Source Queue | DLQ | Dead-letter Routing Key |
|---|---|---|
| sdu.catalog.events.v1 | sdu.catalog.dlq.v1 | dead.catalog |
| sdu.enrollment.events.v1 | sdu.enrollment.dlq.v1 | dead.enrollment |
| sdu.billing.events.v1 | sdu.billing.dlq.v1 | dead.billing |
| sdu.analytics.events.v1 | sdu.analytics.dlq.v1 | dead.analytics |
| sdu.integration.events.v1 | sdu.integration.dlq.v1 | dead.integration |

All main queues and DLQs use durable quorum queues.

Main queue policies:

- dead-letter-exchange: sdu.dead-letter.v1.
- dead-letter-strategy: at-least-once.
- overflow: reject-publish.
- delivery-limit: 20.
- dead-letter-routing-key: value defined in the table.

Do not configure queue TTL that silently discards pending domain events.

Do not auto-delete queues.

Do not use drop-head overflow for authoritative domain messages.

DLQs use `x-delivery-limit=-1`, have no TTL and have no automatic route back to source queues. Pause or back off on failures. Replay requires the controlled recovery process.

## 19.5. Message Properties

- content_type: application/json.
- content_encoding: UTF-8.
- delivery_mode: persistent.
- message_id: eventId.
- correlation_id: correlationId.
- type: eventType.
- mandatory: true.

## 19.6. Topology Provisioning

Topology is managed centrally in infra/rabbitmq.

Provisioning occurs before domain publishers start.

Application runtime accounts do not have unrestricted topology mutation permissions.

Required queues and bindings are validated:

- At startup.
- Periodically during operation.
- Before enabling publication after detected topology failure.

A missing required binding blocks affected publication and raises DEGRADED status.

Publisher confirms do not prove every intended consumer received the event.

A binding could be removed between validation and publishing.

The event archive and controlled recovery process remain mandatory for this residual failure mode.

## 19.7. Broker Failure

RabbitMQ unavailability does not invalidate committed domain transactions.

Pending outbox records remain durable.

Core readiness MUST NOT fail solely because RabbitMQ is unavailable.

Disk alarms and queue capacity failures raise operational alerts.

No unpublished event is automatically discarded.

---

# 20. Transactional Outbox and Inbox

## 20.1. Outbox Publisher

Outbox publishing is independent of the domain request transaction.

State machine:

PENDING -> PUBLISHING -> PUBLISHED.

Publisher workflow:

1. Poll eligible PENDING rows.
2. Claim a bounded batch using FOR UPDATE SKIP LOCKED.
3. Set PUBLISHING.
4. Assign claimToken.
5. Set leaseUntil.
6. Commit claim transaction.
7. Publish immutable event payload.
8. Await correlated publisher result.
9. Verify positive broker confirm.
10. Verify absence of mandatory return.
11. Update PUBLISHED using the current claimToken.
12. Set publishedAt.

No database transaction is held while waiting for broker confirmation.

## 20.2. Publisher Failure Handling

| Failure | Behavior |
|---|---|
| Negative confirm | Return to PENDING |
| Mandatory return | Return to PENDING |
| Confirm timeout | Return to PENDING |
| Connection closed | Return to PENDING |
| Process crash before publish | Reclaim after lease expiry |
| Process crash after publish | Publish same eventId again |
| Old worker confirm | Ignore if claimToken is no longer current |
| Missing topology | Preserve outbox and report DEGRADED |

Outbox retries are not permanently exhausted for committed domain events.

Backoff starts at one second and doubles to a maximum of 60 seconds.

Jitter is applied.

The eventId and payload remain unchanged.

## 20.3. Atomic Consumer Processing

Consumer workflow:

1. Receive message without automatic ACK.
2. Validate envelope and payload.
3. Validate event identity.
4. Begin database transaction.
5. Acquire the PostgreSQL transaction advisory lock for the consumer and eventId. Verify any existing inbox entry before locking the aggregate. An identical envelope is a duplicate. A conflicting envelope is quarantined and the original entry is retained.
6. Acquire the aggregate locks in the existing order, including the term advisory lock and term row where required. Use an aggregate-scope transaction advisory lock to cover an absent projection. All instances use the same lock keys.
7. Compare the version and SHA-256 of the complete canonical data. The highest applied version is the ordering head. Compare a previously observed version with its retained data hash, including when that version is now stale. Quarantine differing data for a known version.
8. Insert the final inbox outcome. An older version without a hash conflict records IGNORED_STALE. An identical version at the head records IGNORED_EQUAL. Only APPLIED performs the local business effect.
9. Apply the local effect and insert any required local outbox event or durable task in that same transaction.
10. Commit.
11. ACK.

Catalog and Enrollment retain ordering scope, version and canonical data hash with each new append-only inbox record. The envelope hash covers the complete canonical event. The data hash covers the complete data value. Canonical JSON sorts object keys and preserves array order, nulls and all fields. Runtime can insert and read inbox records.

If transaction fails:

- Roll back inbox.
- Roll back local effect.
- Do not ACK successful processing.

If consumer crashes after commit and before ACK:

- RabbitMQ may redeliver.
- Inbox detects duplicate.
- Existing local state remains unchanged.
- Consumer ACKs the duplicate.

Analytics also retains the separate envelope and full-data fingerprints under §10.8. Use the canonicalization in §11.1 and C-15. JSON property order and equivalent serialization do not change the fingerprint. Duplicate, concurrent and conflicting deliveries must preserve the original receipt, retained fingerprint and projection head. Apply Inbox, head and corresponding local effects atomically. Acknowledge after durable commit of the receipt/effect or of a durable quarantine record as applicable.

## 20.4. Malformed and Poison Events

Schema-invalid events are not endlessly retried.

Required behavior:

1. Create durable dead-message evidence.
2. Preserve payload hash and source metadata.
3. Store protected raw payload if operationally necessary.
4. Commit quarantine evidence.
5. ACK the original message.

For consumers without a local dead_messages table, quarantine evidence is retained through a confirmed publish to the integration quarantine path or the configured safe DLQ.

Original message acknowledgement must occur only after the selected durable quarantine path succeeds.

S1 Catalog and Enrollment store local quarantine evidence. When detecting a conflict requires rollback of partial processing, commit quarantine and any required integrity block in a separate local transaction before ACK.

If database or quarantine destination is unavailable:

- Do not ACK the original message.
- Pause or back off the consumer.
- Resume when dependency recovers.

No hot requeue loop is permitted.

## 20.5. Broker DLQ Recovery

Integration Layer has an operational DLQ inspection worker.

The worker:

- Reads DLQ messages with manual ACK.
- Persists dead_messages metadata.
- Preserves the original eventId when available.
- ACKs only after persistence.
- Does not automatically requeue messages.

Corrected business events must originate from an approved authoritative repair process.

Malformed historical payloads cannot be arbitrarily edited and replayed as authentic domain events.

## 20.6. Event Archive Recovery

Published outbox events remain archived.

If a consumer queue loses data or was incorrectly bound:

1. Stop affected consumer.
2. Repair topology.
3. Determine affected event range.
4. Republish original archived events with original IDs.
5. Resume consumer.
6. Verify projections against authoritative state.
7. Record recovery audit.

Duplicate processing is prevented by Inbox and aggregate versions.

---

# 21. Apache Camel Integration Architecture

## 21.1. Route Catalog

| Route ID | Responsibility |
|---|---|
| sdu-event-ingress | Consume domain events and persist tasks |
| sdu-moodle-enrol | Convert desired state into Moodle enrol request |
| sdu-moodle-unenrol | Convert desired state into Moodle unenrol request |
| sdu-moodle-readback | Query actual Moodle enrolment state |
| sdu-accounting-submit-payment | Convert payment event into SOAP request |
| sdu-accounting-payment-status | Query Legacy payment status |
| sdu-integration-worker | Dispatch durable tasks |
| sdu-integration-reconcile | Schedule and process reconciliation |
| sdu-dlq-ingress | Persist dead-message evidence |
| sdu-integration-status-outbox | Publish status change events |

Camel routes must perform meaningful routing and protocol mediation.

A controller directly calling both external systems without Camel routes does not satisfy ADR-03.

## 21.2. Ingestion Transaction

For every accepted domain event:

1. Validate event schema.
2. Begin integration_db transaction.
3. Insert inbox record.
4. Derive logical resource key.
5. Create or lock target_state.
6. Compare desiredVersion.
7. If newer, replace desired state.
8. Mark obsolete pending/retrying/failed tasks SUPERSEDED.
9. Create unique task for latest desired state.
10. Update synchronization status.
11. Insert IntegrationStatusChanged.v1 when latest target status changes.
12. Commit.
13. ACK RabbitMQ.

No external call occurs in the ingestion transaction.

## 21.3. Logical Resource Keys

Moodle:

studentId:sectionId.

Ordering version:

enrollmentPairVersion.

Remote serialization key:

moodleInstanceId:moodleUserId:moodleCourseId.

Accounting:

paymentId.

Ordering version:

1, because recorded payment payload is immutable.

Remote serialization key:

accountingInstanceId:paymentId.

## 21.4. Desired State Rules

EnrollmentCreated:

- Desired state ENROLLED.
- Operation ENROL.

EnrollmentCancelled:

- Desired state UNENROLLED.
- Operation UNENROL.

PaymentRecorded:

- Desired state POSTED.
- Operation SUBMIT_PAYMENT.

Older desired versions never replace newer desired versions.

Historical task completion does not override latest target_state. Successful historical tasks retain SUCCESS and their becoming stale does not itself emit a status event.

## 21.5. Re-enrollment Example

Sequence:

1. Registration R1 created.
2. Pair version becomes 1.
3. Registration R1 canceled.
4. Pair version becomes 2.
5. Registration R2 created.
6. Pair version becomes 3.
7. Cancel event for R1 arrives after event for R2.

Expected:

- Desired state remains ENROLLED.
- Latest pair version remains 3.
- Old version 2 task is ignored or SUPERSEDED.
- Moodle ultimately remains enrolled.

---

# 22. Moodle Integration Contract

## 22.1. Supported Protocol

Moodle 4.5 Web Services REST interface.

HTTP method:

POST.

Endpoint:

/webservice/rest/server.php

Content-Type:

application/x-www-form-urlencoded; charset=UTF-8

Response format:

JSON.

Moodle REST interface is not assumed to require JSON request bodies or XML responses.

## 22.2. External Configuration

Required runtime configuration keys:

- MOODLE_BASE_URL.
- MOODLE_WS_TOKEN.
- MOODLE_INSTANCE_ID.
- MOODLE_STUDENT_ROLE_ID.
- MOODLE_CONNECT_TIMEOUT_MS.
- MOODLE_RESPONSE_TIMEOUT_MS.

MOODLE_INSTANCE_ID default:

moodle-demo.

Timeout defaults:

- Connect: 3000 ms.
- Response: 10000 ms.

MOODLE_WS_TOKEN is a secret.

Token values and environment-specific IDs are injected at runtime, not embedded in source code.

## 22.3. Moodle Preconditions

The Moodle test instance MUST have:

- Web Services enabled.
- REST protocol enabled.
- Dedicated integration account.
- Dedicated external service.
- Valid service token.
- Required external functions enabled.
- Manual enrolment plugin enabled.
- Dedicated SDU test courses.
- Pre-created Moodle users.
- Verified student role ID.
- Verified course and user mappings.

The integration account requires the relevant capabilities for:

- Manual enrolment.
- Manual unenrolment.
- Role assignment.
- Viewing relevant courses.
- Viewing participants and required user information for read-back.

Read-back permissions MUST be tested for every supported course context.

Moodle active course queries may omit courses that the calling account cannot access.

Therefore permission-filtered results MUST NOT be treated as proof of absence without verified read-back capability.

## 22.4. Dedicated Moodle Resource Policy

Each SDU section maps to exactly one Moodle course.

Each SDU student maps to exactly one Moodle user.

Within the configured test instance:

- No conflicting self-enrolment.
- No guest enrollment used for mapped students.
- No unrelated manual enrolment management for mapped pairs.
- No scheduled suspension or expiration of mapped enrolments.
- One intended manual enrolment instance per SDU course.
- Mapped Moodle users remain valid and active.

External manual changes are considered drift.

Deleted, suspended or inaccessible external resources are integration failures requiring operator attention.

## 22.5. ENROL Request

Function:

enrol_manual_enrol_users.

Required form fields:

| Field | Value |
|---|---|
| wstoken | Configured Moodle token |
| wsfunction | enrol_manual_enrol_users |
| moodlewsrestformat | json |
| enrolments[0][userid] | Mapped Moodle user ID |
| enrolments[0][courseid] | Mapped Moodle course ID |
| enrolments[0][roleid] | Configured verified student role ID |
| enrolments[0][timestart] | 0 |
| enrolments[0][timeend] | 0 |
| enrolments[0][suspend] | 0 |

Example business form fields for user 17, course 42 and verified role 5:

```text
wsfunction=enrol_manual_enrol_users
moodlewsrestformat=json
enrolments[0][userid]=17
enrolments[0][courseid]=42
enrolments[0][roleid]=5
enrolments[0][timestart]=0
enrolments[0][timeend]=0
enrolments[0][suspend]=0
```

The configured wstoken field is added by the adapter.

Role 5 is only an example.

The actual role ID MUST be discovered and verified during Moodle bootstrap.

Bracketed parameter names must be URL-encoded by the form encoder.

Batch size is one enrollment per request.

## 22.6. UNENROL Request

Function:

enrol_manual_unenrol_users.

Form fields:

| Field | Value |
|---|---|
| wstoken | Configured token |
| wsfunction | enrol_manual_unenrol_users |
| moodlewsrestformat | json |
| enrolments[0][userid] | Mapped Moodle user ID |
| enrolments[0][courseid] | Mapped Moodle course ID |

Example business form fields:

```text
wsfunction=enrol_manual_unenrol_users
moodlewsrestformat=json
enrolments[0][userid]=17
enrolments[0][courseid]=42
```

The optional Moodle roleid field is not required for this MVP unenrol operation.

## 22.7. Moodle Mutation Success Response

The supported Moodle functions return no structured business result.

A JSON null response is valid for the selected functions:

```json
null
```

HTTP success and a valid mutation response do not by themselves authorize Integration SUCCESS.

A read-back check must confirm desired state.

## 22.8. Moodle Error Response

Example:

```json
{
  "exception": "invalid_parameter_exception",
  "errorcode": "invalidparameter",
  "message": "Invalid parameter value detected"
}
```

The adapter checks:

- HTTP status.
- JSON parsing.
- Exception fields.
- errorcode.
- Expected response structure.

HTTP 200 containing a Moodle exception is a failure.

## 22.9. Moodle Read-back API

Function:

core_enrol_get_users_courses.

Form fields:

```text
wsfunction=core_enrol_get_users_courses
moodlewsrestformat=json
userid=17
returnusercount=0
```

The configured token is added by the adapter.

The function returns an array of accessible courses with active enrollment for the requested user.

Illustrative response subset:

```json
[
  {
    "id": 42,
    "shortname": "DBI101-01",
    "fullname": "Database Systems"
  }
]
```

The actual response may contain additional Moodle-defined fields.

The response parser validates the top-level array and course identifiers while accepting documented additional response fields.

Desired state verification:

- ENROLLED: mapped courseId exists in returned active courses.
- UNENROLLED: mapped courseId does not exist, provided read-back permissions and external resource validity are established.

An empty response caused by permission failure or invalid resource conditions cannot be accepted as authoritative proof of unenrollment.

## 22.10. Mapping Verification

Bootstrap and mapping management use the approved Moodle instance documentation and read-only verification functions.

Permitted supplementary Moodle functions:

- core_user_get_users_by_field.
- core_course_get_courses_by_field.

User lookup form:

```text
wsfunction=core_user_get_users_by_field
moodlewsrestformat=json
field=id
values[0]=17
```

Course lookup form:

```text
wsfunction=core_course_get_courses_by_field
moodlewsrestformat=json
field=id
value=42
```

Verify:

- External user exists and is valid.
- External course exists.
- Course belongs to the dedicated demo configuration.
- Integration account has required access.
- Mapping uniqueness is satisfied.

The exact function availability and capability setup MUST be confirmed on the installed Moodle instance.

## 22.11. Moodle Reconciliation Algorithm

1. Claim target resource lease.
2. Read latest desired state.
3. Resolve VERIFIED mappings.
4. Verify task desiredVersion is current.
5. Read actual Moodle enrollment state.
6. If actual equals desired, do not send redundant mutation.
7. Otherwise freeze mapping usage before sending mutation.
8. Invoke ENROL or UNENROL.
9. Read actual state again.
10. Verify actual equals desired.
11. Recheck local desiredVersion and claimToken.
12. Mark SUCCESS if still current.
13. Otherwise preserve newer desired state and schedule reconciliation.

If remote timeout occurs, the outcome is ambiguous.

Retry begins with read-back. When executed by the durable task worker, pre-read-back, any mutation and post-read-back are components of one logical attempt. Periodic read-only reconciliation follows §24.9.

## 22.12. Moodle Error Classification

| Condition | Classification |
|---|---|
| Connection timeout | RETRYABLE |
| Response timeout | RETRYABLE |
| Network connection reset | RETRYABLE |
| HTTP 429 | RETRYABLE |
| HTTP 5xx | RETRYABLE |
| HTTP 401 or 403 | NONRETRYABLE |
| Invalid token | NONRETRYABLE |
| Missing capability | NONRETRYABLE |
| Missing mapping | NONRETRYABLE |
| Invalid external user/course | NONRETRYABLE |
| Invalid parameter | NONRETRYABLE |
| Unknown response schema | RETRYABLE with bounded attempts |
| Read-back unavailable | RETRYABLE |
| Stale desired version | SUPERSEDED |

HTTP 429 honors a valid Retry-After value.

No retry is scheduled earlier than the remote server's valid requested delay.

---

# 23. Legacy Accounting SOAP Contract

## 23.1. Protocol

SOAP version: 1.1.

WSDL version: 1.1.

XSD version: 1.0.

Style:

document/literal wrapped.

Namespace:

urn:sdu:legacy:accounting:v1

Operations:

- SubmitPayment.
- GetPaymentStatus.

Internal endpoint:

http://legacy-accounting-soap:8080/ws/accounting

The endpoint is accessible only within the configured internal environment.

Production deployment is outside MVP scope.

## 23.2. SubmitPayment Business Request

Required fields:

- paymentId: UUID.
- invoiceId: UUID.
- amountVnd: positive signed 64-bit integer.
- paidAt: UTC date-time.

No client-generated acceptedReference is allowed.

## 23.3. SubmitPayment SOAP Example

```xml
<?xml version="1.0" encoding="UTF-8"?>
<soap:Envelope
    xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
    xmlns:acc="urn:sdu:legacy:accounting:v1">
    <soap:Header/>
    <soap:Body>
        <acc:SubmitPayment>
            <acc:paymentId>70000000-0000-4000-8000-000000000001</acc:paymentId>
            <acc:invoiceId>60000000-0000-4000-8000-000000000001</acc:invoiceId>
            <acc:amountVnd>1350000</acc:amountVnd>
            <acc:paidAt>2026-12-16T02:00:00Z</acc:paidAt>
        </acc:SubmitPayment>
    </soap:Body>
</soap:Envelope>
```

HTTP headers:

```text
Content-Type: text/xml; charset=UTF-8
SOAPAction: "urn:sdu:legacy:accounting:v1/SubmitPayment"
```

## 23.4. SubmitPayment Response

```xml
<?xml version="1.0" encoding="UTF-8"?>
<soap:Envelope
    xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
    xmlns:acc="urn:sdu:legacy:accounting:v1">
    <soap:Body>
        <acc:SubmitPaymentResponse>
            <acc:paymentId>70000000-0000-4000-8000-000000000001</acc:paymentId>
            <acc:acceptedReference>ACC-70000000-0000-4000-8000-000000000001</acc:acceptedReference>
            <acc:acceptedAt>2026-12-16T02:00:02Z</acc:acceptedAt>
        </acc:SubmitPaymentResponse>
    </soap:Body>
</soap:Envelope>
```

Duplicate identical requests return the original acceptedReference and acceptedAt.

## 23.5. GetPaymentStatus Request

```xml
<?xml version="1.0" encoding="UTF-8"?>
<soap:Envelope
    xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
    xmlns:acc="urn:sdu:legacy:accounting:v1">
    <soap:Body>
        <acc:GetPaymentStatus>
            <acc:paymentId>70000000-0000-4000-8000-000000000001</acc:paymentId>
        </acc:GetPaymentStatus>
    </soap:Body>
</soap:Envelope>
```

SOAPAction:

urn:sdu:legacy:accounting:v1/GetPaymentStatus.

## 23.6. GetPaymentStatus Response

Existing payment:

```xml
<acc:GetPaymentStatusResponse
    xmlns:acc="urn:sdu:legacy:accounting:v1">
    <acc:paymentId>70000000-0000-4000-8000-000000000001</acc:paymentId>
    <acc:status>POSTED</acc:status>
    <acc:invoiceId>60000000-0000-4000-8000-000000000001</acc:invoiceId>
    <acc:amountVnd>1350000</acc:amountVnd>
    <acc:paidAt>2026-12-16T02:00:00Z</acc:paidAt>
    <acc:acceptedReference>ACC-70000000-0000-4000-8000-000000000001</acc:acceptedReference>
    <acc:acceptedAt>2026-12-16T02:00:02Z</acc:acceptedAt>
</acc:GetPaymentStatusResponse>
```

Missing payment:

```xml
<acc:GetPaymentStatusResponse
    xmlns:acc="urn:sdu:legacy:accounting:v1">
    <acc:paymentId>70000000-0000-4000-8000-000000000001</acc:paymentId>
    <acc:status>NOT_FOUND</acc:status>
</acc:GetPaymentStatusResponse>
```

## 23.7. SOAP Fault Example

```xml
<soap:Envelope
    xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
    xmlns:acc="urn:sdu:legacy:accounting:v1">
    <soap:Body>
        <soap:Fault>
            <faultcode>soap:Client</faultcode>
            <faultstring>Payment payload conflict</faultstring>
            <detail>
                <acc:AccountingFault>
                    <acc:code>IDEMPOTENCY_CONFLICT</acc:code>
                    <acc:message>Existing paymentId has different business data</acc:message>
                </acc:AccountingFault>
            </detail>
        </soap:Fault>
    </soap:Body>
</soap:Envelope>
```

## 23.8. Complete Accounting XSD

File:

contracts/xsd/accounting-v1.xsd

```xml
<?xml version="1.0" encoding="UTF-8"?>
<xs:schema
    xmlns:xs="http://www.w3.org/2001/XMLSchema"
    xmlns:acc="urn:sdu:legacy:accounting:v1"
    targetNamespace="urn:sdu:legacy:accounting:v1"
    elementFormDefault="qualified">

    <xs:simpleType name="UuidType">
        <xs:restriction base="xs:string">
            <xs:pattern value="[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"/>
        </xs:restriction>
    </xs:simpleType>

    <xs:simpleType name="PositiveAmountType">
        <xs:restriction base="xs:long">
            <xs:minInclusive value="1"/>
        </xs:restriction>
    </xs:simpleType>

    <xs:simpleType name="UtcDateTimeType">
        <xs:restriction base="xs:dateTime">
            <xs:pattern value="[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]{1,6})?Z"/>
        </xs:restriction>
    </xs:simpleType>

    <xs:simpleType name="ReferenceType">
        <xs:restriction base="xs:string">
            <xs:minLength value="1"/>
            <xs:maxLength value="100"/>
        </xs:restriction>
    </xs:simpleType>

    <xs:simpleType name="PaymentStatusType">
        <xs:restriction base="xs:string">
            <xs:enumeration value="POSTED"/>
            <xs:enumeration value="NOT_FOUND"/>
        </xs:restriction>
    </xs:simpleType>

    <xs:simpleType name="FaultCodeType">
        <xs:restriction base="xs:string">
            <xs:enumeration value="INVALID_REQUEST"/>
            <xs:enumeration value="SCHEMA_VALIDATION_FAILED"/>
            <xs:enumeration value="IDEMPOTENCY_CONFLICT"/>
            <xs:enumeration value="INVOICE_ALREADY_POSTED"/>
            <xs:enumeration value="TEMPORARY_UNAVAILABLE"/>
            <xs:enumeration value="INTERNAL_ERROR"/>
        </xs:restriction>
    </xs:simpleType>

    <xs:element name="SubmitPayment">
        <xs:complexType>
            <xs:sequence>
                <xs:element name="paymentId" type="acc:UuidType"/>
                <xs:element name="invoiceId" type="acc:UuidType"/>
                <xs:element name="amountVnd" type="acc:PositiveAmountType"/>
                <xs:element name="paidAt" type="acc:UtcDateTimeType"/>
            </xs:sequence>
        </xs:complexType>
    </xs:element>

    <xs:element name="SubmitPaymentResponse">
        <xs:complexType>
            <xs:sequence>
                <xs:element name="paymentId" type="acc:UuidType"/>
                <xs:element name="acceptedReference" type="acc:ReferenceType"/>
                <xs:element name="acceptedAt" type="acc:UtcDateTimeType"/>
            </xs:sequence>
        </xs:complexType>
    </xs:element>

    <xs:element name="GetPaymentStatus">
        <xs:complexType>
            <xs:sequence>
                <xs:element name="paymentId" type="acc:UuidType"/>
            </xs:sequence>
        </xs:complexType>
    </xs:element>

    <xs:element name="GetPaymentStatusResponse">
        <xs:complexType>
            <xs:sequence>
                <xs:element name="paymentId" type="acc:UuidType"/>
                <xs:element name="status" type="acc:PaymentStatusType"/>
                <xs:element name="invoiceId" type="acc:UuidType" minOccurs="0"/>
                <xs:element name="amountVnd" type="acc:PositiveAmountType" minOccurs="0"/>
                <xs:element name="paidAt" type="acc:UtcDateTimeType" minOccurs="0"/>
                <xs:element name="acceptedReference" type="acc:ReferenceType" minOccurs="0"/>
                <xs:element name="acceptedAt" type="acc:UtcDateTimeType" minOccurs="0"/>
            </xs:sequence>
        </xs:complexType>
    </xs:element>

    <xs:element name="AccountingFault">
        <xs:complexType>
            <xs:sequence>
                <xs:element name="code" type="acc:FaultCodeType"/>
                <xs:element name="message">
                    <xs:simpleType>
                        <xs:restriction base="xs:string">
                            <xs:minLength value="1"/>
                            <xs:maxLength value="500"/>
                        </xs:restriction>
                    </xs:simpleType>
                </xs:element>
            </xs:sequence>
        </xs:complexType>
    </xs:element>

</xs:schema>
```

For GetPaymentStatusResponse:

- POSTED requires every ledger metadata field.
- NOT_FOUND forbids ledger metadata fields.

This conditional requirement is enforced by semantic validation in addition to XSD 1.0.

## 23.9. Complete Accounting WSDL

File:

contracts/wsdl/accounting-v1.wsdl

```xml
<?xml version="1.0" encoding="UTF-8"?>
<wsdl:definitions
    xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
    xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
    xmlns:xs="http://www.w3.org/2001/XMLSchema"
    xmlns:acc="urn:sdu:legacy:accounting:v1"
    targetNamespace="urn:sdu:legacy:accounting:v1"
    name="LegacyAccountingService">

    <wsdl:types>
        <xs:schema>
            <xs:import
                namespace="urn:sdu:legacy:accounting:v1"
                schemaLocation="../xsd/accounting-v1.xsd"/>
        </xs:schema>
    </wsdl:types>

    <wsdl:message name="SubmitPaymentRequest">
        <wsdl:part name="parameters" element="acc:SubmitPayment"/>
    </wsdl:message>

    <wsdl:message name="SubmitPaymentResponse">
        <wsdl:part name="parameters" element="acc:SubmitPaymentResponse"/>
    </wsdl:message>

    <wsdl:message name="GetPaymentStatusRequest">
        <wsdl:part name="parameters" element="acc:GetPaymentStatus"/>
    </wsdl:message>

    <wsdl:message name="GetPaymentStatusResponse">
        <wsdl:part name="parameters" element="acc:GetPaymentStatusResponse"/>
    </wsdl:message>

    <wsdl:message name="AccountingFaultMessage">
        <wsdl:part name="fault" element="acc:AccountingFault"/>
    </wsdl:message>

    <wsdl:portType name="LegacyAccountingPortType">

        <wsdl:operation name="SubmitPayment">
            <wsdl:input message="acc:SubmitPaymentRequest"/>
            <wsdl:output message="acc:SubmitPaymentResponse"/>
            <wsdl:fault
                name="AccountingFault"
                message="acc:AccountingFaultMessage"/>
        </wsdl:operation>

        <wsdl:operation name="GetPaymentStatus">
            <wsdl:input message="acc:GetPaymentStatusRequest"/>
            <wsdl:output message="acc:GetPaymentStatusResponse"/>
            <wsdl:fault
                name="AccountingFault"
                message="acc:AccountingFaultMessage"/>
        </wsdl:operation>

    </wsdl:portType>

    <wsdl:binding
        name="LegacyAccountingSoapBinding"
        type="acc:LegacyAccountingPortType">

        <soap:binding
            style="document"
            transport="http://schemas.xmlsoap.org/soap/http"/>

        <wsdl:operation name="SubmitPayment">

            <soap:operation
                soapAction="urn:sdu:legacy:accounting:v1/SubmitPayment"/>

            <wsdl:input>
                <soap:body use="literal"/>
            </wsdl:input>

            <wsdl:output>
                <soap:body use="literal"/>
            </wsdl:output>

            <wsdl:fault name="AccountingFault">
                <soap:fault name="AccountingFault" use="literal"/>
            </wsdl:fault>

        </wsdl:operation>

        <wsdl:operation name="GetPaymentStatus">

            <soap:operation
                soapAction="urn:sdu:legacy:accounting:v1/GetPaymentStatus"/>

            <wsdl:input>
                <soap:body use="literal"/>
            </wsdl:input>

            <wsdl:output>
                <soap:body use="literal"/>
            </wsdl:output>

            <wsdl:fault name="AccountingFault">
                <soap:fault name="AccountingFault" use="literal"/>
            </wsdl:fault>

        </wsdl:operation>

    </wsdl:binding>

    <wsdl:service name="LegacyAccountingService">

        <wsdl:port
            name="LegacyAccountingSoapPort"
            binding="acc:LegacyAccountingSoapBinding">

            <soap:address
                location="http://legacy-accounting-soap:8080/ws/accounting"/>

        </wsdl:port>

    </wsdl:service>

</wsdl:definitions>
```

Both simulator and adapter MUST use this contract.

Generated Java classes must originate from the same WSDL/XSD.

No independently invented SOAP model is allowed.

## 23.10. Accounting Idempotency

Simulator processing:

1. Authenticate integration account.
2. Validate XML security restrictions.
3. Validate XSD.
4. Normalize payment payload.
5. Compute canonical request hash.
6. Begin database transaction.
7. Locate existing paymentId.
8. If exists and hash matches, return original acceptance.
9. If exists and hash differs, return IDEMPOTENCY_CONFLICT.
10. If another paymentId already uses invoiceId, return INVOICE_ALREADY_POSTED.
11. Insert immutable ledger record.
12. Generate acceptedReference.
13. Store acceptedAt.
14. Commit.
15. Return response.

Concurrent duplicate inserts are resolved by unique constraints and re-reading the committed record.

No duplicate ledger row is permitted.

## 23.11. Accounting Reconciliation

Worker behavior:

1. Query GetPaymentStatus using paymentId.
2. If POSTED, verify returned invoiceId, amountVnd and paidAt.
3. If all fields match, accept existing remote reference.
4. Handle a definitive conflict through the completion and integrity incident rules in §§24.3 and 24.10.
5. If NOT_FOUND, invoke SubmitPayment only for a current task execution with a permitted retry budget.
6. Validate response paymentId.
7. Validate acceptedReference.
8. Persist success using current claimToken.

Retry always uses the same paymentId and original paidAt.

## 23.12. SOAP Fault Classification

| Fault | Classification |
|---|---|
| TEMPORARY_UNAVAILABLE | RETRYABLE |
| INTERNAL_ERROR | RETRYABLE with bounded attempts |
| INVALID_REQUEST | NONRETRYABLE |
| SCHEMA_VALIDATION_FAILED | NONRETRYABLE |
| IDEMPOTENCY_CONFLICT | NONRETRYABLE integrity failure |
| INVOICE_ALREADY_POSTED | NONRETRYABLE integrity failure |
| Network timeout | RETRYABLE ambiguous outcome |
| Invalid SOAP response | RETRYABLE with bounded attempts |
| Conflicting response identity | NONRETRYABLE integrity failure |

SOAP Fault is evaluated independently of HTTP transport status.

## 23.13. XML Security

Mandatory:

- Disable DTD.
- Disable external general entities.
- Disable external parameter entities.
- Disable XInclude.
- Disable uncontrolled external schema resolution.
- Disable arbitrary remote WSDL loading.
- Validate request and response schemas.
- Restrict SOAP body size to 65536 bytes.
- Use generated serializers.
- Use packaged local XSD/WSDL resources.
- Reject malformed XML.
- Reject unexpected namespaces.
- Disable uncontrolled HTTP redirects.

The expected WSDL and XSD import are resolved from approved packaged resources.

Accounting credentials are injected through runtime secrets.

The simulator uses dedicated service authentication, such as HTTP Basic over the restricted demo network.

Credentials MUST NOT appear inside business SOAP XML.

---

# 24. Durable Integration Worker

## 24.1. Task Claim

Workers poll eligible tasks.

Eligible:

- PENDING.
- RETRYING with nextAttemptAt reached.
- PROCESSING with expired lease.

Claim transaction:

1. Lock target_state and eligible task.
2. Verify task desiredVersion equals current desiredVersion.
3. Verify no active valid resource lease.
4. Set PROCESSING.
5. Set leaseOwner.
6. Generate claimToken.
7. Set leaseUntil.
8. Commit.

Work on different resources may run concurrently.

Work for the same logical or remote resource is serialized while a valid lease exists.

## 24.2. Remote Calls

Remote calls execute outside database transactions.

Before a mutation:

- Recheck latest desired version.
- Verify lease ownership.
- Verify mapping.
- Freeze mapping usage.

Lease renewal is permitted.

After circuit admission and before the first remote request, commit one logical attempt debit under the current lease, claimToken and desiredVersion. Increment attempts and totalAttempts once for the logical execution, including any pre-read-back, mutation and post-read-back. Complete the required mapping freeze in a local transaction before sending a mutation. Individual requests within the same execution share the one debit. A HALF_OPEN task probe uses the same retry budget. A circuit-breaker rejection before any remote execution consumes no attempt. A turn that sent any remote request remains counted.

Crash recovery preserves the committed debit. Before the debit commit, a crash consumes no attempt. After that commit, the worker may have sent a request even when no result was persisted. The recovery worker must neither refund the debit nor reuse it to authorize another mutation after claim loss. Recover a lost claim using read-back first, within the next budgeted execution if one remains, or through read-only reconciliation if the budget is exhausted. An exhausted cycle never issues another automatic mutation.

## 24.3. Completion

Completion transaction:

1. Lock target_state.
2. Lock task.
3. Verify claimToken.
4. Verify current desiredVersion.
5. Verify remote result.
6. Update task state.
7. Update latest target state if still current.
8. Increment statusVersion when latest sync status changes.
9. Insert IntegrationStatusChanged.v1.
10. Insert audit evidence.
11. Release resource lease.
12. Commit.

An expired or replaced claimToken cannot update current target state. For FAILED → SUCCESS, read-back must be authoritative and permitted, and must prove the current desired state and exact remote identity and applicable mapping/business data. It cannot perform a mutation to prove success. Under the same completion fence, commit the task update, latest target_state, incremented statusVersion, IntegrationStatusChanged.v1 and audit together. Preserve prior failure evidence, attempts, totalAttempts and retryCycle. Apply the same completion fence and atomic writes to the verified Accounting FAILED → FAILED_NONRETRYABLE transition in §24.10, including integrity incident evidence and unchanged retry accounting.

## 24.4. Retry Schedule

One initial logical execution plus at most five automatic retries per retryCycle (§24.2). A crash after the final debit can exhaust the budget even if the remote result is unknown.

| Attempt | Delay From Previous Failure |
|---|---|
| 1 | Immediate |
| 2 | 10 seconds |
| 3 | 30 seconds |
| 4 | 90 seconds |
| 5 | 300 seconds |
| 6 | 900 seconds |

Add jitter of plus or minus 10 percent.

After attempt six fails:

- Set FAILED.
- Preserve error evidence.
- Publish latest integration failure status.
- Stop automatic mutation retries for that retry cycle.

No in-memory sleep is used for durable scheduling.

nextAttemptAt is persisted.

## 24.5. Circuit Breaker

Separate circuit breaker per external target.

States:

- CLOSED.
- OPEN.
- HALF_OPEN.

Rules:

- Open after five consecutive transient connectivity failures.
- Remain OPEN for 60 seconds.
- Allow one HALF_OPEN probe. A probe that executes a task honors the task's available attempt budget and records the debit before its first request.
- Successful probe closes circuit.
- Failed probe reopens circuit.

Circuit state is an operational protection mechanism, not source-of-truth.

Task durability remains in the database.

## 24.6. Retry Ownership

Only the durable task worker owns external mutation retries.

Disable implicit HTTP retries.

Disable overlapping Camel redelivery for external mutations.

RabbitMQ redelivery is used only for event ingestion and durable persistence.

## 24.7. Replay

Replay requires:

- SYSTEM_ADMIN.
- Idempotency-Key.
- Non-empty reason.
- Existing task FAILED or FAILED_NONRETRYABLE.
- Current desiredVersion.
- Valid corrected preconditions.

Replay transaction:

1. Claim replay idempotency key.
2. Lock target_state.
3. Lock integration task.
4. Verify replay eligibility.
5. Increment retryCycle.
6. Reset attempts to zero.
7. Preserve totalAttempts.
8. Set PENDING.
9. Set nextAttemptAt to current time.
10. Update statusVersion.
11. Insert audit.
12. Insert IntegrationStatusChanged.v1.
13. Persist idempotent response.
14. Commit.

Concurrent replay requests must not create two active retry cycles.

## 24.8. Stale Task Handling

If task desiredVersion is older than target_state desiredVersion:

- Mark SUPERSEDED only for tasks that have not completed successfully, using the allowed transitions in §9.7. An already SUPERSEDED task remains unchanged.
- Retain SUCCESS on a historically successful task. Its obsolescence alone changes neither latest target_state nor its statusVersion and emits no latest status event.
- Do not execute a remote mutation. Reject replay with 409 STALE_INTEGRATION_TASK regardless of historical task status.
- Limit drift reconciliation and the verified drift transition SUCCESS → PENDING to the current desired version.
- Use SUPERSEDED for the historical registration synchronization view under §16.12. Task list and detail continue to expose the stored historical SUCCESS.

If an old remote call is already in flight, it may still finish.

Local version checks cannot cancel a request already accepted by an external system.

Periodic reconciliation is required to correct remote drift.

## 24.9. Periodic Moodle Reconciliation

Every 30 seconds:

- Scan due Moodle target_state records.
- Query actual remote state using verified mappings.
- Compare with latest desired state.
- Record lastVerifiedAt.
- Schedule corrective work when actual state differs.

SUCCESS resources are included.

A failed task that has exhausted mutation retries is not silently granted unlimited new retry cycles.

Periodic read-only reconciliation consumes no mutation retry budget and never starts a retry cycle by itself. It MAY resolve a current FAILED task to SUCCESS only under the fenced verified read-back conditions in §24.3. If read-back does not confirm the desired state, retain FAILED and require authorized replay to start a new mutation retry cycle. The separate SUCCESS → PENDING drift path uses verified drift and a new cycle under §9.7.

## 24.10. Accounting Reconciliation

Accounting reconciliation uses GetPaymentStatus.

Matching existing payment:

- Mark SUCCESS when eligible under the task state machine. A current FAILED task may transition to SUCCESS without a new mutation only under §24.3, validating the returned paymentId, invoiceId, amountVnd and paidAt. Use the validated acceptance reference returned by the ledger and require it to agree with any previously stored reference. Periodic read-only probes do not debit or reset the task's retry budget.

Missing payment:

- Continue current permitted retry cycle.

Conflicting payment:

- Raise an integrity incident for a verified conflict. A current FAILED task may become FAILED_NONRETRYABLE only when authoritative canonical read-back verifies remote and payment identity and establishes a definitive data conflict. Timeout, connectivity error and incomplete or otherwise unverified responses do not establish this transition.
- Follow §24.3: lock target_state then task and verify the current desired version and valid lease and claimToken at completion. Commit the task, latest target_state, incremented statusVersion, IntegrationStatusChanged.v1 and audit with integrity incident evidence atomically. Preserve error history, attempts, totalAttempts and retryCycle.
- The read-back issues no mutation and grants no retry cycle. Replay requires verified corrected preconditions and the full authorization, idempotency and audit protocol in §24.7. Invoice PAID and the committed Billing effect remain intact.

After retry exhaustion, an operator must authorize replay if payment is still missing.

## 24.11. Consistency Guarantee

The system guarantees local transactional consistency and idempotent intended business effects.

It does not guarantee:

- Remote exactly-once HTTP invocation.
- Linearizable Moodle state.
- Atomic transactions across PostgreSQL and Moodle.
- Atomic transactions across PostgreSQL and Legacy Accounting.

Remote convergence requires:

- Dependencies recover.
- Remote requests eventually complete.
- Mapping remains valid.
- Required permissions remain available.
- Pending or failed tasks receive permitted retry/replay.
- Reconciliation continues.

---

# 25. Analytics Design

## 25.1. Projection Processing

Analytics consumes full-state events.

The consumer:

- Validates event schema.
- Inserts inbox record atomically.
- Compares versions.
- Replaces projection state.
- Recalculates or updates derived metrics.
- Commits.
- ACKs.

Analytics MUST NOT blindly increment or decrement counters for every delivered event.

Duplicate and stale events must not inflate statistics.

## 25.2. Cohort Definition

For LOW_CREDITS evaluation, cohort consists of all students ACTIVE at the first successfully captured evaluation snapshot after term closing.

Analytics:

1. Receives TermRegistrationClosed.
2. Persists term projection.
3. Loads authoritative final registration snapshot.
4. Verifies registration count and hash.
5. Requests ACTIVE student cohort.
6. Persists cohort and cohortAsOf.
7. Calculates per-student credits.
8. Creates or resolves applicable alerts.

Students with no registration receive zero credits.

The first valid complete capture that commits for the closure is authoritative. It is immutable after successful capture unless an explicitly audited maintenance correction is approved. Snapshot and cohort API calls take place outside write transactions. Publish the final snapshot as VERIFIED only after closure identity, count and canonical hash are all verified.

A temporary Student outage delays evaluation.

Analytics must not substitute an incomplete cohort.

## 25.3. LOW_CREDITS Rule

Rule code:

LOW_CREDITS.

Rule version:

1.

Conditions:

- Term CLOSED.
- Final registration snapshot VERIFIED.
- Cohort complete.
- Student belongs to cohort.
- Active credits less than 12.

Severity:

WARNING.

Evidence:

- `studentId`, `termId` and `closureId` are UUIDs.
- `activeCredits` is an integer from 0 through 24.
- `threshold` is the constant integer 12.
- `cohortAsOf` is a UTC date-time.

A student with exactly 12 credits does not trigger the rule.

Rule resolution requires a valid audited re-evaluation when approved cohort or snapshot evidence has been corrected.

## 25.4. OVERDUE_PAYMENT Rule

Rule code:

OVERDUE_PAYMENT.

Rule version:

1.

Conditions:

- Invoice status ISSUED.
- Current UTC time greater than or equal to dueAt.
- Invoice is not PAID.

Severity:

WARNING.

Evaluation:

- On invoice event.
- On scheduler every 60 seconds.

Resolution:

- Invoice becomes PAID.

DRAFT and VOID invoices cannot trigger overdue alerts.

Evidence requires `invoiceId`, `studentId` and `termId` UUIDs, `amountVnd` as a positive safe integer, `currency` equal to VND, `invoiceStatus` equal to ISSUED, and `dueAt` and `evaluatedAt` as UTC date-times.

## 25.5. INTEGRATION_FAILURE Rule

Rule code:

INTEGRATION_FAILURE.

Rule version:

1.

Conditions:

- Latest target synchronization status FAILED.
- Or latest target synchronization status FAILED_NONRETRYABLE.

Severity:

For either applicable failure status, use CRITICAL when target is ACCOUNTING and lastErrorCode equals ACCOUNTING_IDENTITY_CONFLICT, ACCOUNTING_ACCEPTANCE_CONFLICT, IDEMPOTENCY_CONFLICT or INVOICE_ALREADY_POSTED. Use WARNING for all other failures, including a null or unmapped code. Keep the original error code in evidence. This rule uses the current status event contract (S4-D02).

Resolution:

- Latest desired state verified SUCCESS.
- Or failed desired state becomes obsolete and no latest failure remains.

Historical failed tasks do not independently generate active alerts once superseded.

Evidence requires `taskId` and `sourceAggregateId` UUIDs, `target` equal to MOODLE or ACCOUNTING, a nonempty `resourceKey`, positive integers `desiredVersion` and `statusVersion`, `syncStatus` equal to FAILED or FAILED_NONRETRYABLE, nullable string `lastErrorCode`, and `updatedAt` as a UTC date-time.

## 25.6. Alert Deduplication

Alerts are unique by:

(ruleCode, resourceKey).

Concurrent evaluations use atomic insert/update.

OPEN alert receives updated evidence.

RESOLVED alert may reopen if the same rule becomes applicable again.

No duplicate OPEN alert is permitted for the same business key.

## 25.7. Dashboard Freshness

Apply INCOMPLETE, then STALE, then FRESH in that priority order.

- INCOMPLETE if the term lifecycle has not been observed, its baseline is not established or required closing inputs are absent. From registration close time require CLOSED, the corresponding final VERIFIED snapshot and complete cohort. Before an OPEN or CLOSED event has been observed, use the unobserved-term response in §16.14. The contract assigns no separate pre-OPEN metric population.
- STALE if a previously established baseline has an unresolved queue/archive/processing integrity gap, a failed or expired operational check, an unavailable broker or dependency needed for current processing, or an age bound of at least 60 seconds or unknown for nonempty backlog.
- FRESH if required inputs and baseline exist and a current operational check succeeds without the preceding conditions. A quiet term's last business event age does not determine freshness.

snapshotComplete is true only for the verified final snapshot of the observed closure. It is independent of cohort completeness. asOf is an observation timestamp. The frontend distinguishes zero, INCOMPLETE and STALE, including omitted sections.

Establish baseline with a bounded inventory from the producer-owned archives and required queue routes under §20.6. Verify the nine required bindings and account for pre-boundary pending publications. Prove completion by comparing expected original IDs and hashes with durable consumer receipts and authority-reconciled projections. Record the boundary, inventory digest, reconciliation and topology evidence, unresolved gaps and recovery audit durably. Establish a new baseline or clear a known gap only with that evidence. A queue drain or restart alone does not complete recovery. If archive or cut coverage cannot be proved using existing contracts and infrastructure, leave baseline certification blocked.

An operational sample includes successful topology/binding, processing and dependency checks and observed ready plus unacknowledged delivery depth. A sample expires after 60 seconds. For nonempty backlog, use the last verified empty-queue observation to bound backlog age conservatively. Missing or untrustworthy age evidence is insufficient. Preserve baseline, gap and observation evidence across restart. [S4-D04 operational oracle](../adr/sdd-v2.0-s4-analytics-frontend-decisions.md#s4-d04--freshness-and-auditable-baseline)

Under S4-D04-A on the pinned RabbitMQ 4.4.2-management image with Ra 3.2.0, read both counts from one bounded Ra consistent query on the allowlisted Analytics quorum queue. Authenticate the private observer and validate the response identity and request interval. Use the UTC lower bound of a verified empty measurement for backlog age. Failed, expired or unverifiable measurements leave the durable empty boundary untouched. Archive coverage requires the separate reconciliation above.

S4-D04-B applies the archive procedure to operational recovery with the Analytics store intact. Destructive loss of Analytics-owned evidence requires the verified Analytics restore point under §30.6. If a committed required cohort cannot be verified after restore, keep the affected term INCOMPLETE and omit academic metrics. Evaluate snapshotComplete independently. Record the blocker and prohibit replacement capture for that closure.

---

# 26. Frontend Architecture

## 26.1. Technology

React, TypeScript and Vite.

REST calls go through API Gateway.

The frontend does not connect directly to:

- PostgreSQL.
- RabbitMQ.
- Moodle service token endpoint.
- Legacy Accounting SOAP endpoint.

## 26.2. Student Screens

- Login.
- Profile.
- Term list.
- Section list.
- Section availability.
- Registration confirmation.
- My registrations.
- My invoices.
- Moodle synchronization status.

## 26.3. Academic Admin Screens

- Term management.
- Course management.
- Section management.
- Publish section.
- Prepare term.
- Registration readiness.
- Open and close registration.
- Academic dashboard.
- LOW_CREDITS alerts.

## 26.4. Finance Admin Screens

- Fee policy configuration.
- Finalization request.
- Finalization progress.
- Invoice list.
- Simulated payment confirmation.
- Accounting synchronization status.
- Financial dashboard.
- OVERDUE_PAYMENT alerts.

## 26.5. System Admin Screens

- Integration task list.
- Integration task details.
- Mapping management.
- Retry and replay.
- Reconciliation.
- Dead-message metadata.
- Integration dashboard.
- Integration failure alerts.

The read-only audit workflow uses the Integration audit API and operator runbook under S4-D07.

## 26.6. UI State Rules

Core state and sync state are displayed independently.

Examples:

Registration: ACTIVE.

Moodle synchronization: PENDING.

Invoice: PAID.

Accounting synchronization: FAILED.

External failure is never displayed as a failed core registration or failed payment when the core transaction committed.

If a mutation request times out:

- Display outcome unknown.
- Preserve the original idempotency key.
- Retry using the same key or query authoritative state.

Do not automatically generate another idempotency key for an ambiguous previous command.

Frontend button disabling is a usability feature, not a concurrency guarantee.

---

# 27. Security Requirements

## 27.1. Network

Public entrypoints:

- Web UI.
- API Gateway.
- Keycloak endpoints required by OIDC login.

Internal services are not directly public.

PostgreSQL, RabbitMQ management, Legacy SOAP and internal APIs are restricted.

Moodle browser UI may be separately exposed to authorized demo users for proving enrolment, while Web Service credentials remain server-side.

HTTPS is mandatory at public entrypoints.

## 27.2. CORS

Allow only configured frontend origins.

Do not combine wildcard origins with credentials.

Methods and headers are explicitly allowed.

## 27.3. Rate Limiting

Gateway baseline:

- Registration mutations: 10 requests per minute per principal.
- Administrative mutations: 30 requests per minute per principal.
- Read APIs: 120 requests per minute per principal.

Rate limiter is local to the single-node Gateway in MVP.

Performance tests use sufficient distinct principals or documented test configuration.

Rate limiting cannot replace database concurrency control.

## 27.4. Secret Management

Required secret categories:

- PostgreSQL passwords.
- RabbitMQ passwords.
- Keycloak client secrets.
- Moodle token.
- Legacy SOAP credentials.

Secrets are injected via environment or secret mounts.

No secrets are committed to Git.

No credentials are included in frontend build variables.

## 27.5. Logging

Structured JSON logging includes:

- timestamp.
- level.
- service.
- correlationId.
- eventId when applicable.
- resourceId.
- errorCode.
- outcome.

Must redact:

- Authorization headers.
- Access and refresh tokens.
- wstoken.
- Passwords.
- Cookies.
- SOAP authentication credentials.
- Unnecessary student PII.

## 27.6. SSRF Prevention

External target base URLs originate from approved runtime configuration.

User requests and domain events cannot supply arbitrary external URLs.

Redirects are disabled or constrained to approved hosts.

No runtime WSDL fetching from untrusted endpoints.

## 27.7. Database Security

Runtime credentials have access only to their owned database.

PUBLIC database connection permissions are revoked where necessary.

Schema migration credentials are separate.

Database ownership isolation is verified using actual connection attempts.

## 27.8. RabbitMQ Security

Distinct service credentials.

Permissions are restricted to required exchanges and queues.

Publishers may publish only approved routing namespaces.

Consumers may read only assigned queues.

Topology administration is separated from runtime credentials.

## 27.9. Audit

Administrative and sensitive operations record:

- Actor issuer and subject.
- Action.
- Resource ID when known.
- Correlation ID.
- Timestamp.
- Outcome.
- Reason where required.

Audit records are retained throughout MVP lifecycle.

A successful administrative or sensitive mutation and its mandatory audit commit in the same service-owned transaction. A failed mandatory audit insert rolls back that local mutation. Record business rejection in a separate transaction after rollback if the database is available. If the database is unavailable, return the appropriate error and emit a structured operational error. An audit SUCCESS requires a successful local outcome and persisted audit record.

For cross-service lifecycle administration, Catalog records the original authenticated human principal. Enrollment records its authenticated service principal or scheduler identity. The same correlation ID links the records. Derive actor identity from verified authentication or trusted local scheduler configuration. Client-supplied identity headers are untrusted.

---

# 28. Observability and Health

## 28.1. Health Endpoints

Use Spring Boot Actuator.

Expose internally:

- /actuator/health/liveness.
- /actuator/health/readiness.
- Approved metrics endpoints.

Liveness detects process health.

Readiness verifies the dependencies necessary for the service's core responsibilities.

## 28.2. Dependency Degradation

Enrollment database unavailable:

- Readiness DOWN.

RabbitMQ unavailable:

- Enrollment core readiness remains available if local DB and required core configuration are healthy.
- Messaging health DEGRADED.

Moodle unavailable:

- Integration remote target DEGRADED.
- Enrollment unaffected.

Legacy Accounting unavailable:

- Accounting integration DEGRADED.
- Billing core payment operations remain available.

Student eligibility unavailable:

- New registration returns 503.
- Existing committed idempotent responses remain recoverable.

## 28.3. Required Metrics

- HTTP request count.
- HTTP error count.
- HTTP latency.
- Registration accepted count.
- Registration rejected count by error code.
- Database lock timeout count.
- Deadlock count.
- Outbox pending count.
- Outbox oldest unpublished age.
- Publisher confirm failure count.
- Mandatory return count.
- Consumer processing failure count.
- Inbox duplicate count.
- Quarantine count.
- Queue depth.
- Integration tasks by state.
- Integration retry count.
- Expired worker lease count.
- Circuit breaker state.
- Reconciliation drift count.
- External synchronization latency.
- Finalization run status.
- Counter integrity discrepancy count.

Record the S1 metrics and alert evidence from application behavior under the scenarios in the S1 task list. Capture broker degradation independently of core readiness. The quality gate uses observed values and outcomes.

## 28.4. Operational Alerts

Initial thresholds:

- Outbox oldest unpublished event exceeds 60 seconds.
- Integration task exhausted automatic retries.
- Any immutable snapshot hash conflict.
- Any counter discrepancy.
- Any Accounting idempotency conflict.
- Missing required RabbitMQ binding.
- Persistent database storage failure.

Thresholds are operational monitoring values and do not change business rules.

---

# 29. Non-functional Requirements

## NFR-01 — Registration Performance

Healthy workload target:

- 50 concurrent registration requests.
- p95 latency below two seconds.

The measured duration includes core authentication, eligibility and registration transaction.

It excludes asynchronous external synchronization.

The target does not guarantee requests with dependency timeouts finish within two seconds.

Performance reports include:

- Machine configuration.
- Container configuration.
- Seed dataset.
- Workload.
- Request counts.
- Successful requests.
- Expected business rejections.
- Unexpected errors.
- p50.
- p95.
- p99.

Unexpected failures cannot be excluded to improve reported metrics.

## NFR-02 — Capacity Concurrency

Under 100 concurrent eligible requests for one available seat:

- Exactly one registration succeeds.
- Exactly one additional ACTIVE registration exists.
- Seat counter increases exactly once.

The scenario must control unrelated rate limits and dependencies.

## NFR-03 — Eventual Consistency

Healthy workload target:

At least 95 percent of valid integration tasks reach SUCCESS within 60 seconds of corresponding core commit.

Failures caused by intentionally unavailable external dependencies are measured separately.

## NFR-04 — Recoverability

After ordinary process restart:

- Committed domain state is preserved.
- Pending outbox is preserved.
- Inbox is preserved.
- Pending integration tasks are preserved.
- Expired leases can be reclaimed.
- Finalization can resume.

## NFR-05 — Deployment Reproducibility

Docker Compose deployment must be reproducible from:

- Pinned dependencies.
- Pinned images.
- Flyway migrations.
- RabbitMQ topology.
- Keycloak realm configuration.
- Seed scripts.
- Documented Moodle setup.

## NFR-06 — Data Integrity

All acceptance tests related to invariants must pass.

Performance optimization cannot remove mandatory locks or constraints.

## NFR-07 — Maintainability

Each domain service maintains:

- API layer.
- Application layer.
- Domain logic.
- Persistence adapter.
- Messaging adapter.
- Security configuration.
- Automated tests.

Integration Layer additionally maintains Camel routes and external adapters.

No shared persistence domain model between services.

## NFR-08 — Backup and Restore

MVP supports documented backup and restore procedures.

Recovery does not claim zero data loss under permanent storage loss.

## NFR-09 — Resource Usage

Docker Compose resource settings must be measured on the demo machine.

S0 documents:

- Available RAM.
- Available CPU.
- Container memory limits.
- JVM heap configuration.
- Database connection pool sizes.
- Worker concurrency.

Resource exhaustion must cause observable failure rather than silent data corruption.

---

# 30. Deployment Architecture

## 30.1. Monorepo Structure

```text
sdu/
├── AGENTS.md
├── pom.xml
├── mvnw
├── mvnw.cmd
├── .mvn/
├── .specify/
│   └── memory/
│       └── constitution.md
├── apps/
│   ├── web/
│   └── gateway/
├── services/
│   ├── student/
│   ├── catalog/
│   ├── enrollment/
│   ├── billing/
│   └── analytics/
├── integrations/
│   └── camel-esb/
├── external/
│   └── legacy-accounting-soap/
├── infra/
│   ├── compose/
│   ├── keycloak/
│   ├── rabbitmq/
│   └── sql/
├── contracts/
│   ├── openapi/
│   ├── asyncapi/
│   ├── json-schema/
│   ├── wsdl/
│   │   └── accounting-v1.wsdl
│   └── xsd/
│       └── accounting-v1.xsd
├── docs/
│   ├── srs/
│   │   └── SRS.md
│   ├── sdd/
│   │   └── SDD-v2.0.md
│   ├── adr/
│   ├── business-invariants.md
│   ├── state-machines.md
│   ├── data-dictionary.md
│   ├── final-decisions.md
│   ├── acceptance-tests.md
│   └── runbooks/
├── specs/
└── tests/
    ├── contract/
    ├── integration/
    ├── e2e/
    └── performance/
```

## 30.2. Compose Services

- web.
- gateway.
- student-service.
- catalog-service.
- enrollment-service.
- billing-service.
- analytics-service.
- camel-esb.
- legacy-accounting-soap.
- postgres.
- rabbitmq.
- keycloak.
- Moodle test instance or documented external Moodle test connection.

Moodle may require additional runtime components depending on the approved deployment package.

Moodle remains an external system relative to SDU service ownership.

## 30.3. Bootstrap Sequence

1. Start PostgreSQL.
2. Provision databases and credentials.
3. Start RabbitMQ.
4. Provision exchanges, queues, bindings and policies.
5. Initialize or migrate `keycloak_db` using bundled Keycloak Liquibase migrations with `keycloak_migration`. Import the realm and clients idempotently and grant the runtime role its required privileges.
6. Start Keycloak with `keycloak_runtime` and migration strategy `validate`.
7. Run Flyway migrations for SDU application databases.
8. Seed Student identity mappings.
9. Start domain services.
10. Start Legacy Accounting Simulator.
11. Start Integration Layer.
12. Configure Moodle external service.
13. Verify Moodle mappings.
14. Start Gateway.
15. Start Web UI.
16. Execute smoke tests.

Bootstrap scripts are idempotent.

Restarting the environment must not reset existing domain data.

## 30.4. Persistent Volumes

Persistent storage is required for:

- PostgreSQL.
- RabbitMQ.
- Moodle database.
- Moodle application data where applicable.

Do not use docker compose down -v as an ordinary restart procedure.

Data deletion is permitted only through an explicit documented development reset operation.

## 30.5. Backup Procedure

For a coordinated MVP backup:

1. Stop new mutation traffic.
2. Pause background publishers and consumers.
3. Stop or quiesce external integration workers.
4. Ensure active local transactions complete.
5. Record checkpoint metadata.
6. Back up owned PostgreSQL databases.
7. Preserve RabbitMQ durable state using supported procedure.
8. Record external payment and Moodle reconciliation evidence.
9. Resume processing.

Database backups and broker backups are not assumed to be atomic across systems.

## 30.6. Restore Procedure

1. Stop application processing.
2. Restore verified database backups.
3. Restore or reprovision RabbitMQ.
4. Restore Keycloak configuration and identity mapping consistency.
5. Rebuild affected event delivery using archived events.
6. Verify inbox and outbox state.
7. Reconcile Enrollment counters.
8. Reconcile Billing against immutable closing snapshots.
9. Reconcile Moodle desired state.
10. Reconcile Legacy Accounting by paymentId.
11. Investigate external records not represented in restored core data.
12. Resume traffic only after integrity verification.

Never automatically delete an external Accounting ledger entry because a restored local database does not contain its payment.

Such discrepancies require operator investigation.

For destructive Analytics recovery, verify the restore point's integrity and reconcile the original committed cohort identity, capture time, membership, closure and linked effects. Require positive evidence of first deployment before allowing bootstrap capture on an empty database. Recheck archive coverage, bindings, receipt and fingerprint equivalence, replay completion and a current operational sample before certifying the restored system. The original evidence remains authoritative if Student membership has since changed.

---

# 31. Acceptance Test Specification

## 31.1. General Test Rules

Every acceptance test has:

- A stable test ID.
- Controlled preconditions.
- Explicit action.
- Observable expected result.
- Database assertions when relevant.
- Event assertions when relevant.

Functional and failure tests may use parameterized implementations.

Concurrency tests MUST use:

- PostgreSQL.
- Controlled thread barriers or latches.
- Explicit competing transaction execution.
- Database assertions after completion.

Messaging tests MUST use RabbitMQ.

H2 is not sufficient for PostgreSQL-specific concurrency acceptance.

Moodle contract tests may use controlled HTTP stubs, but real Moodle acceptance tests MUST run against Moodle.

SOAP acceptance tests MUST run against the independent Legacy Accounting Simulator.

## 31.2. Original Acceptance Tests — Revised Baseline

| ID | Scenario | Expected Result |
|---|---|---|
| AT-01 | ACTIVE student registers an available section | 201; one ACTIVE registration; correct counters; one outbox event |
| AT-02 | 100 eligible concurrent requests compete for one seat | Exactly one succeeds; capacity invariant holds |
| AT-03 | Two concurrent registrations would exceed 24 credits | No committed total above 24 |
| AT-04 | Duplicate section, duplicate course or overlapping schedule | Correct 409 error; no additional business effect |
| AT-05 | Retry successful registration with same key and body | Original response; no duplicate registration |
| AT-06 | Reuse successful key with different body | 409 IDEMPOTENCY_KEY_REUSED |
| AT-07 | Student eligibility timeout | 503; registration and counters unchanged |
| AT-08 | Cancel ACTIVE registration before close | 204; seats and credits decrease once; Cancel event; draft reconciles |
| AT-09 | Cancel ACTIVE registration after close | 409 REGISTRATION_CLOSED |
| AT-10 | Finalize invoices after closing | Verified snapshot; correct lines and totals; ISSUED |
| AT-11 | Pay DRAFT or repeat payment using another key | Reject invalid state; no duplicate payment |
| AT-12 | Stop RabbitMQ before outbox publication | Core commits; event retained; publication resumes after recovery |
| AT-13 | Crash after publish before marking PUBLISHED | Duplicate delivery allowed; Billing and Integration effects remain idempotent |
| AT-14 | Register and synchronize with real Moodle | Moodle shows correct active enrolment |
| AT-15 | Cancel after successful Moodle enrolment | Moodle converges to unenrolled |
| AT-16 | Deliver Cancel version 2 before Create version 1 | No stale reenrollment; cancellation tombstone retained |
| AT-17 | Moodle unavailable then recovers during retry cycle | Registration remains committed; integration becomes SUCCESS |
| AT-18 | Simulated payment synchronized to SOAP simulator | Exactly one ledger record; valid SOAP acceptance |
| AT-19 | Duplicate PaymentRecorded event | Exactly one external ledger record |
| AT-20 | Invalid XSD or missing Moodle mapping | Observable permanent failure; no false SUCCESS |
| AT-21 | SYSTEM_ADMIN replays corrected eligible task | Audit recorded; stable business identity; no duplicate payment |
| AT-22 | Student attempts to access another student's resource | 404; no PII leakage |
| AT-23 | Expired token or incorrect role | Correct 401/403; no unauthorized effect |
| AT-24 | Evaluate low credits and overdue tuition | Correct rule evidence and freshness information |
| AT-25 | Healthy 50-concurrent registration workload | p95 below two seconds; invariants hold |
| AT-26 | Stop and restart Camel during pending work | Tasks retained; recovery resumes |

## 31.3. Enrollment and Concurrency Tests

| ID | Scenario | Expected Result |
|---|---|---|
| AT-27 | Two first registrations for same student and term | One student_term_state row; no lost credit update |
| AT-28 | Concurrent requests with same idempotency key | One registration and one event |
| AT-29 | Commit succeeds but HTTP response is lost | Retry returns stored response |
| AT-30 | Retry successful registration while Student Service is down | Stored response returned without new eligibility decision |
| AT-31 | Two DELETE requests target same registration | Counter decrement occurs once |
| AT-32 | Create and Cancel compete for same student/section | Valid final state; no negative counters |
| AT-33 | Registration decision exactly at openAt with OPEN state | Registration permitted |
| AT-34 | Registration decision exactly at closeAt | 409 REGISTRATION_CLOSED |
| AT-35 | Request starts before deadline but waits for lock until after deadline | Rejected; no mutation |
| AT-36 | Accepted registration commits after closeAt | Closing waits and final snapshot includes it |
| AT-37 | Cancellation holds shared term lock while closing starts | Final snapshot reflects cancellation outcome |
| AT-38 | Open with missing expected section snapshot | 409 TERM_NOT_READY |
| AT-39 | Modify capacity after section publication | 409 IMMUTABLE_RESOURCE |
| AT-40 | Concurrent repeated open or close commands | One lifecycle transition and one corresponding event |
| AT-41 | Adjacent schedule slots | No schedule conflict |
| AT-42 | Schedule overlap by one minute | 409 SCHEDULE_CONFLICT |
| AT-43 | One of several weekly slots overlaps | 409 SCHEDULE_CONFLICT |
| AT-44 | Re-register after cancellation | New registrationId; pairVersion increases |
| AT-45 | Eligibility expires while waiting for lock | No registration; 503 ELIGIBILITY_EXPIRED |
| AT-46 | Inject deadlock or lock timeout | Transaction rollback; bounded retry |
| AT-47 | Outbox insertion fails after counter update | Complete rollback |

## 31.4. Billing and Payment Tests

| ID | Scenario | Expected Result |
|---|---|---|
| AT-48 | Finalization requested before term CLOSED | 409 TERM_NOT_CLOSED |
| AT-49 | Create event arrives after invoice ISSUED | Invoice remains unchanged |
| AT-50 | Cancel event arrives after invoice PAID | Invoice and payment remain unchanged |
| AT-51 | Draft and authoritative snapshot have equal totals but different registration IDs | Exact mismatch detected; authoritative lines used |
| AT-52 | Finalization crashes after processing part of student set | Resume unfinished students; no duplicated issuance |
| AT-53 | Two admins request finalization concurrently | One run per closureId |
| AT-54 | Two finance admins pay same invoice with distinct keys | One payment; one PaymentRecorded event |
| AT-55 | Payment commits but response is lost | Same-key retry returns original paymentId |
| AT-56 | Change frozen fee policy | 409 IMMUTABLE_RESOURCE |
| AT-57 | Student cancels all courses | Existing empty DRAFT becomes VOID; no payable invoice |
| AT-58 | Client submits payment amount | 400 INVALID_REQUEST |
| AT-59 | Pay overdue ISSUED invoice | Payment succeeds; overdue alert resolves |
| AT-60 | Enrollment event processing races with invoice finalization | Issued invoice matches authoritative snapshot |

## 31.5. Messaging Tests

| ID | Scenario | Expected Result |
|---|---|---|
| AT-61 | Publish with no matching queue | Outbox not PUBLISHED |
| AT-62 | Remove one required consumer binding | Topology validation detects failure and blocks affected publication |
| AT-63 | Unroutable publish receives positive confirm and mandatory return | Delivery not marked PUBLISHED |
| AT-64 | Publisher confirm timeout | Retry same eventId |
| AT-65 | Publisher crashes after claiming outbox rows | Lease expiry permits recovery |
| AT-66 | Consumer crashes before DB commit | Redelivery; no lost effect |
| AT-67 | Consumer crashes after commit before ACK | No duplicate local effect |
| AT-68 | Inbox insert succeeds but projection operation fails | Both roll back |
| AT-69 | Billing receives Cancel before Create | CANCELLED tombstone blocks stale Create |
| AT-70 | Newer full-state event arrives before older event | Latest state preserved |
| AT-71 | Duplicate eventId carries different payload | Quarantine; original state preserved |
| AT-72 | Unsupported schema or event version | Durable quarantine; no domain mutation |
| AT-73 | Consumer database unavailable | No premature ACK; bounded backoff |
| AT-74 | Dead-letter destination temporarily unavailable | Safe configured dead-letter processing retains recoverable message |
| AT-75 | Concurrent processing for same aggregate | Atomic version check prevents regression |
| AT-76 | RabbitMQ restarts using durable volumes | Pending persistent messages recover |

## 31.6. Integration Tests

| ID | Scenario | Expected Result |
|---|---|---|
| AT-77 | Moodle returns HTTP 200 with exception body | Task does not become SUCCESS |
| AT-78 | Moodle returns valid JSON null | Mutation accepted; read-back determines success |
| AT-79 | Moodle token invalid or expired | FAILED_NONRETRYABLE |
| AT-80 | Moodle returns HTTP 429 | Retry policy honors valid Retry-After |
| AT-81 | Moodle user or course missing | Mapping invalid; no false success |
| AT-82 | Two internal entities map to same external identity | Unique constraint rejects conflict |
| AT-83 | Cancel R1 arrives after re-enrollment R2 | Latest Moodle desired state remains ENROLLED |
| AT-84 | Replay obsolete ENROL task including after historical SUCCESS | 409 STALE_INTEGRATION_TASK and no remote mutation. Task list retains historical SUCCESS, historical registration sync-status is SUPERSEDED, and obsolescence alone causes no target status update or event |
| AT-85 | Camel crashes after successful remote mutation | Read-back recovery avoids incorrect duplicate effect |
| AT-86 | Old worker responds after lease loss | Cannot overwrite latest local state |
| AT-87 | Old remote request executes after newer request | Reconciliation restores latest desired state after remote requests settle |
| AT-88 | Concurrent replay of same task | One active retry cycle; audit retained |
| AT-89 | All six logical attempts in one cycle fail or the last committed debit is recovered after a crash | FAILED when read-back cannot verify success; exactly six durable debits, no seventh automatic mutation; component requests are counted once per logical execution |
| AT-90 | Circuit breaker rejects before execution or admits a HALF_OPEN task probe | OPEN rejection debits zero; admitted execution with available budget debits once before its first request, including at HALF_OPEN; no extra debit for component requests |
| AT-91 | SOAP request missing paidAt | Schema validation failure |
| AT-92 | SOAP request uses incorrect namespace | Rejected |
| AT-93 | Same paymentId with changed amount, including definitive Accounting read-back of a conflict after exhaustion | Simulator rejects inconsistent SubmitPayment with IDEMPOTENCY_CONFLICT. An authoritative, identity-verified read-back may move current FAILED to FAILED_NONRETRYABLE with fenced atomic status and incident audit. Preserve history, counters, ledger and PAID invoice. An incomplete or unavailable response cannot establish this transition. No new mutation or cycle. Replay requires verified correction and full authorization, idempotency and audit |
| AT-94 | Same invoiceId with different paymentId | INVOICE_ALREADY_POSTED |
| AT-95 | Legacy commits ledger then response is lost | Retry returns original acceptance reference |
| AT-96 | SOAP response contains wrong paymentId | Not SUCCESS; integrity incident |
| AT-97 | SOAP XML contains external entity | Rejected without external entity resolution |

## 31.7. Security, Analytics and Operations Tests

| ID | Scenario | Expected Result |
|---|---|---|
| AT-98 | Valid JWT signature but incorrect audience | 401 |
| AT-99 | Student token accesses internal API | Denied; 403 for valid authenticated token lacking internal authorization |
| AT-100 | Registration body contains another student's studentId | 400 INVALID_REQUEST |
| AT-101 | Student queries another student's integration status | 404 and no status disclosure, including before Integration ingests the corresponding event |
| AT-102 | Billing runtime DB user connects to Enrollment DB | Database access denied |
| AT-103 | ACTIVE cohort student has zero registrations | LOW_CREDITS with activeCredits zero |
| AT-104 | Invoice reaches dueAt without a new domain event | Scheduler creates overdue alert |
| AT-105 | PaymentRecorded arrives before InvoiceIssued | Analytics remains PAID after stale issuance event |
| AT-106 | Concurrent analytics scheduler evaluation | No duplicate alert |
| AT-107 | Analytics required snapshot is incomplete or processing delayed | INCOMPLETE or STALE displayed |
| AT-108 | Mapping request contains arbitrary external URL | Rejected |
| AT-109 | Inspect application logs | No access tokens, passwords or Moodle tokens |
| AT-110 | Restart Compose without deleting volumes | Persistent state retained |
| AT-111 | Restore coordinated backup and replay archived events | Reconciliation succeeds without duplicate ledger |
| AT-112 | Healthy workload with 50 concurrent registrations | p95 below two seconds |
| AT-113 | Healthy asynchronous integration workload | At least 95 percent complete within 60 seconds |
| AT-114 | RabbitMQ or Moodle unavailable during valid registration | Core registration commits when required core dependencies remain healthy |
| AT-115 | Enrollment database cannot commit | Error response; no false success |

## 31.8. Additional Baseline Consistency Tests

| ID | Scenario | Expected Result |
|---|---|---|
| AT-116 | Catalog crashes after Billing freezes policy | Preparation resumes using same frozen policy |
| AT-117 | Prepared manifest arrives before section snapshots | PREPARING until all expected snapshots exist |
| AT-118 | Section snapshots arrive before manifest | Stored safely; READY only after manifest verification |
| AT-119 | Same immutable section version arrives with different hash | Quarantine and block readiness |
| AT-120 | Admin attempts to add section after manifest lock | 409 IMMUTABLE_RESOURCE |
| AT-121 | Admin attempts early closing | 409 CLOSING_NOT_ALLOWED_YET |
| AT-122 | Term reaches closeAt without ever opening | CLOSED with empty final snapshot |
| AT-123 | Preparation completes after registration deadline | Term cannot OPEN; eligible for immediate close |
| AT-124 | Student becomes INACTIVE after valid eligibility decision | Accepted operation follows documented snapshot semantics |
| AT-125 | INACTIVE student cancels own ACTIVE registration before close | Cancellation succeeds |
| AT-126 | Already CANCELLED registration retried after closing | 204; no counter or event duplication |
| AT-127 | Finalize term with no registrations and no drafts | SUCCESS; no invoices |
| AT-128 | Cancel-before-Create arrives after finalization of empty term | No new payable DRAFT or issued invoice |
| AT-129 | Final snapshot cursor belongs to another closure | Rejected |
| AT-130 | Snapshot page contains duplicate registrationId with conflicting row | Finalization blocked |
| AT-131 | Snapshot download interrupted halfway | Resume from persisted cursor; no issuance before verification |
| AT-132 | Frozen fee policy absent during readiness evaluation | READY forbidden |
| AT-133 | Finance Admin and freeze operation race | One final frozen policy; no post-freeze modification |
| AT-134 | Moodle mapping is edited after an ambiguous remote timeout | Modification rejected |
| AT-135 | Moodle read-back lacks permission to see a target course | No false UNENROLLED confirmation |
| AT-136 | Moodle drifts after SUCCESS | Verified drift on the latest version permits audited SUCCESS → PENDING and one new corrective cycle with prior attempts retained in history. Historical SUCCESS remains unchanged and cannot trigger a corrective cycle |
| AT-137 | Exhausted FAILED task still differs remotely | Read-only reconciliation preserves FAILED and counters; another mutation cycle requires authorized replay |
| AT-138 | Moodle or Accounting already matches the current FAILED task | Authoritative exact read-back permits fenced FAILED → SUCCESS, with atomic task, target status/version, status event and audit; no remote mutation, counter reset or retry cycle; reject stale claims and unverified results |
| AT-139 | Billing receives registration event before term-opened event | Durable processing recovers without losing registration projection |
| AT-140 | Term-closed event arrives before term-opened event | Lifecycle remains CLOSED |
| AT-141 | Older Integration status event arrives after latest SUCCESS | Analytics does not regress to old failure |
| AT-142 | Alert evaluation occurs while cohort unavailable | INCOMPLETE; no fabricated cohort |
| AT-143 | Student has exactly 12 credits | No LOW_CREDITS alert |
| AT-144 | VOID invoice passes dueAt | No OVERDUE_PAYMENT alert |
| AT-145 | Oversized JSON command | HTTP 413; no mutation |
| AT-146 | Optimistic admin update uses stale ETag | HTTP 412 |
| AT-147 | Required If-Match missing | HTTP 428 |
| AT-148 | Queue binding removed after successful validation | Archive recovery restores missing consumer data |
| AT-149 | Archived event is replayed with original eventId | No duplicate business effect |
| AT-150 | Counter reconciliation detects discrepancy | Affected resource blocked; audit evidence retained |
| AT-151 | Legacy status response has POSTED but omits required ledger fields | Response rejected |
| AT-152 | Existing legacy payment has same ID but different paidAt | IDEMPOTENCY_CONFLICT |
| AT-153 | Mapping update races with first remote mutation | Mapping freeze prevents changed target identity |
| AT-154 | Replay response is lost after commit | Same-key retry returns existing replay result |
| AT-155 | Finalization resumes after previously issued invoice is already PAID | Invoice not modified or reissued |
| AT-156 | One or more outbox claims remain expired after service restart | Rows reclaimed safely |
| AT-157 | Broker unavailable during core readiness check | Core APIs remain available when core dependencies are healthy |
| AT-158 | Accounting unavailable while payment is recorded | Invoice remains PAID; sync status independent |
| AT-159 | Invalid aggregate equal-version content | Quarantine; no projection overwrite |
| AT-160 | Restored database lacks a payment already posted remotely | Integrity incident; remote ledger not automatically deleted |

Total acceptance scenarios: 160.

## 31.9. Test Classification

Unit tests:

- Pure business validation.
- Schedule overlap.
- Fee arithmetic.
- State transitions.
- Payload mapping.
- Error classification.
- Canonical hashing.
- Analytics rules.

Database integration tests:

- PostgreSQL constraints.
- Row locking.
- Idempotency.
- Counter consistency.
- Closing barrier.
- Finalization.
- Payment uniqueness.

Broker integration tests:

- Publisher confirms.
- Mandatory returns.
- Outbox recovery.
- Inbox atomicity.
- Duplicate delivery.
- Out-of-order delivery.
- Dead-letter recovery.

Contract tests:

- OpenAPI.
- AsyncAPI.
- JSON Schema.
- Moodle adapter request encoding.
- WSDL/XSD.
- SOAP faults.

End-to-end tests:

- Student registration.
- Cancellation.
- Invoice finalization.
- Simulated payment.
- Real Moodle integration.
- Accounting integration.
- Admin replay.
- Role authorization.

Performance tests:

- Concurrent registration.
- Last-seat contention.
- Asynchronous integration latency.

## 31.10. Test Fixture Rules

Fixtures MUST NOT:

- Bypass production database constraints.
- Disable idempotency.
- Replace real lock implementation.
- Use fake publisher confirmations for broker acceptance tests.
- Use fabricated Moodle success for real integration acceptance.
- Hardcode success responses to satisfy tests.

Tests that inject failures must explicitly assert absence of partial business effects.

---

# 32. Implementation Roadmap

## S0 — Foundation and Contracts

Deliverables:

- Monorepo.
- Maven Wrapper.
- Java 21 configuration.
- Frontend package lock.
- Docker Compose.
- PostgreSQL databases and users.
- Flyway infrastructure.
- RabbitMQ topology.
- Keycloak realm and clients.
- Exact dependency version matrix.
- OpenAPI contracts.
- AsyncAPI contract.
- JSON Schemas.
- Accounting XSD.
- Accounting WSDL.
- Testcontainers configuration.
- CI smoke pipeline.
- Offline Moodle REST contract verification against official Moodle 4.5 documentation and source.
- Baseline seed data.

Required contract files:

- contracts/openapi/student-v1.yaml
- contracts/openapi/catalog-v1.yaml
- contracts/openapi/enrollment-v1.yaml
- contracts/openapi/billing-v1.yaml
- contracts/openapi/analytics-v1.yaml
- contracts/openapi/integration-v1.yaml
- contracts/asyncapi/university-events-v1.yaml
- contracts/json-schema/event-envelope-v1.json
- contracts/json-schema/student-status-changed-v1.json
- contracts/json-schema/section-published-v1.json
- contracts/json-schema/term-registration-prepared-v1.json
- contracts/json-schema/term-registration-ready-v1.json
- contracts/json-schema/term-registration-opened-v1.json
- contracts/json-schema/term-registration-closed-v1.json
- contracts/json-schema/enrollment-created-v1.json
- contracts/json-schema/enrollment-cancelled-v1.json
- contracts/json-schema/invoice-issued-v1.json
- contracts/json-schema/payment-recorded-v1.json
- contracts/json-schema/integration-status-changed-v1.json
- contracts/wsdl/accounting-v1.wsdl
- contracts/xsd/accounting-v1.xsd

Gate:

- Contract syntax valid.
- Exactly the twelve listed JSON Schema files, with verified event identity, exact references, validation semantics and executable canonical hashes.
- Cross-contract field semantics consistent.
- SOAP schema and WSDL validate with CXF.
- Moodle REST contract and offline tests verified. Actual Moodle runtime verification is DEFERRED TO S3.
- Dependency versions locked.
- Environment bootstrap works.
- Smoke tests pass.

No domain implementation is accepted before contract validation.

## S1 — Student, Catalog and Enrollment

Deliverables:

- Student profile and identity mapping.
- Student eligibility.
- Catalog terms, courses and sections.
- Immutable section publishing.
- Term manifest.
- Preparation orchestration.
- Minimal Billing fee-policy component.
- Fee-policy freeze internal API.
- Enrollment snapshots.
- Term readiness.
- Term opening and closing.
- Closing barrier.
- Seat ledger.
- Credit counter.
- Registration.
- Cancellation.
- Idempotency.
- Transactional outbox.
- Enrollment inbox.
- Concurrency tests.

The minimal Billing fee-policy component is implemented during S1 because term preparation depends on authoritative fee-policy freeze.

This does not require early implementation of invoices or payments.

Gate:

- Core Enrollment invariants pass.
- Term preparation and closing tests pass.
- Fee-policy freeze dependency works.
- Registration and cancellation database effects pass.
- Event contracts validate.

AT-08 is initially verified for Enrollment effects only.

Full draft invoice assertions become required after S2.

## S2 — Billing

Deliverables:

- Billing enrollment projection.
- Draft invoice.
- Cancellation tombstones.
- Final registration snapshot loader.
- Durable finalization runs.
- Invoice reconciliation.
- VOID handling.
- Invoice issuance.
- Simulated payment.
- Billing outbox and inbox.
- Late-event protection.

Gate:

- AT-08 full flow passes.
- AT-10 through AT-13 Billing assertions pass.
- Billing and payment edge cases pass.
- No mutation of issued invoices.
- Finalization resumes after crashes.
- Pending DRAFT reconciliation survives out-of-order delivery and restart, and the verified snapshot supersedes pending work without weakening invoice limits.

Integration portions of AT-13 are completed during S3.

## S3 — Apache Camel ESB

Deliverables:

- Integration event ingress.
- Durable tasks.
- Latest target state.
- Resource versioning.
- Moodle REST adapter.
- Moodle read-back.
- Real Moodle test setup. Verify the actual function list, token access and course-context read-back capabilities under §22 before implementing the Moodle adapter.
- Legacy Accounting Simulator.
- SOAP adapter.
- XSD validation.
- Worker lease recovery.
- Retry.
- Circuit breaker.
- Mapping.
- Replay.
- DLQ management.
- Reconciliation.
- Integration status events.

Gate:

- AT-14 through AT-21 pass where their components are available.
- All core remote integration failure scenarios pass.
- Moodle integration verified against actual test instance.
- SOAP simulator persists idempotent ledger.

## S4 — Analytics and Frontend

Deliverables:

- Student UI.
- Academic Admin UI.
- Finance Admin UI.
- System Admin UI.
- Analytics projections.
- Cohort capture.
- Final-term snapshot evaluation.
- LOW_CREDITS.
- OVERDUE_PAYMENT.
- INTEGRATION_FAILURE.
- Dashboard freshness.
- Role-specific frontend navigation.
- User journey tests.

Gate:

- User journeys pass.
- Authorization tests pass.
- Analytics tests pass.
- Sync status remains independent of core state.

## S5 — System Verification

Deliverables:

- Full acceptance suite.
- Security review.
- Performance tests.
- Fault injection.
- Backup and restore tests.
- Operational runbooks.
- Demo scripts.
- Demo recordings.
- Release report.

Gate:

- All applicable acceptance scenarios pass.
- No unresolved P0 or P1 integrity issue.
- Required contracts match implementation.
- No undocumented architecture deviation.
- Performance reports available.
- Recovery verified.

---

# 33. Coding Agent Governance

## 33.1. Required Constitution Principles

### Service Boundaries

Exactly five domain microservices.

Apache Camel remains Integration Layer.

### Data Ownership

No cross-service database access.

### Contract First

Approved contracts are authoritative.

### Transaction Integrity

Domain mutation and outbox commit together.

Inbox and local effects commit together.

### Concurrency Safety

Approved lock order and database constraints are mandatory.

### Idempotency

Retries and duplicate messages cannot duplicate business effects.

### Integration Independence

Remote failure cannot roll back committed core transactions.

### Security

Every service enforces authentication and authorization.

### Verification

Infrastructure behavior is verified with real infrastructure.

### Scope Control

No new component or feature without approved architecture decision.

## 33.2. AGENTS.md Requirements

The coding agent instructions MUST require:

1. Read applicable SDD and ADR before implementation.
2. Read relevant API and event contracts.
3. Identify impacted business invariants.
4. Identify applicable acceptance tests.
5. Implement only the approved feature scope.
6. Preserve service ownership.
7. Use explicit database migrations.
8. Run relevant tests.
9. Report failures and limitations.
10. Update documentation when an approved change occurs.
11. Do not claim success without verification.
12. Do not introduce placeholder business logic.
13. Do not suppress failing tests.
14. Do not weaken validations to satisfy implementation shortcuts.

## 33.3. Spec-driven Development Workflow

Each feature follows:

1. Specification.
2. Architecture and contract consistency review.
3. Technical plan.
4. Task decomposition.
5. Acceptance test mapping.
6. Implementation.
7. Automated verification.
8. Documentation synchronization.

Each feature must identify:

- Owning service.
- Relevant APIs.
- Relevant events.
- Database tables.
- State transitions.
- Transaction boundaries.
- Authorization.
- Failure modes.
- Acceptance tests.
- Out-of-scope behaviors.

Implementation is prohibited when a required business decision remains undefined.

## 33.4. Definition of Done

A feature is done only if:

- Implementation follows approved architecture.
- Database migration exists.
- API contracts validate.
- Event contracts validate.
- State machines are enforced.
- Business invariants hold.
- Authorization is tested.
- Failure modes are tested.
- Automated tests pass.
- No hidden partial implementation remains.
- Relevant documentation is updated.
- No unresolved critical conflict remains.

---

# 34. Architecture Sign-off and Release Checklist

## 34.1. Design Baseline

The following design choices are approved:

- Five domain services.
- Apache Camel ESB.
- RabbitMQ asynchronous events.
- REST authoritative queries.
- Database per service.
- Immutable published section snapshots.
- Enrollment-owned registration lifecycle.
- Manifest-based readiness.
- Snapshot-based eligibility semantics.
- PostgreSQL closing barrier.
- Fixed 24-credit limit.
- Frozen per-term fee policy.
- Immutable issued invoices.
- VOID invoice state.
- One simulated payment per invoice.
- Transactional Outbox and Inbox.
- Versioned full-state events.
- Moodle pair-based ordering.
- Immutable used external mappings.
- Durable integration workers.
- Safe replay.
- Bounded retry.
- Periodic reconciliation.
- Rule-based Analytics.
- Single-node Docker Compose.

## 34.2. Pre-implementation Gate

The following must be completed during S0 before feature implementation:

- Exact dependency version compatibility verified.
- OpenAPI files generated and validated against this baseline.
- AsyncAPI and JSON Schemas generated and validated.
- WSDL/XSD files validated with the selected SOAP tooling.
- RabbitMQ topology and policies tested.
- Keycloak audience and scope configuration tested.
- PostgreSQL isolation verified.
- Moodle REST contract verified offline against official Moodle 4.5 sources. Actual Moodle Web Service capabilities are DEFERRED TO S3 and must be verified before Moodle adapter implementation.
- Required seed data prepared.
- Automated test infrastructure operational.

## 34.3. Release Gate

Release requires:

- All applicable acceptance tests implemented and passing.
- All core business invariants verified.
- No unresolved data-integrity incidents.
- No unauthorized cross-service database access.
- No duplicate payment effects.
- No missing committed outbox events in tested recovery scenarios.
- No stale Moodle operation overriding latest state after reconciliation.
- No mutation of issued invoices.
- Real Moodle integration verified.
- SOAP contract integration verified.
- Performance report available.
- Backup and restore report available.
- Deployment instructions reproducible.

## 34.4. Known Architectural Limitations

The approved architecture intentionally accepts:

1. Eligibility snapshot consistency rather than distributed commit-time consistency.
2. Eventual consistency between domain services.
3. At-least-once event delivery.
4. Possible duplicate external requests.
5. Temporary remote drift after ambiguous network failures.
6. Manual intervention after bounded integration retry exhaustion.
7. Single-node infrastructure failure risk.
8. No production HA guarantee.
9. No guarantee against permanent loss of all persistent storage.
10. Demo-specific Moodle resource restrictions.
11. Rule-based intelligence rather than AI/ML.
12. Runtime performance tuning based on measured demo hardware.

These limitations MUST NOT be represented as implementation defects unless the approved requirement is changed.

---

# 35. Technical References

Official technical documentation:

- PostgreSQL Documentation:
  https://www.postgresql.org/docs/

- PostgreSQL Explicit Locking:
  https://www.postgresql.org/docs/current/explicit-locking.html

- PostgreSQL Date/Time Functions:
  https://www.postgresql.org/docs/current/functions-datetime.html

- RabbitMQ Publisher Confirms:
  https://www.rabbitmq.com/docs/confirms

- RabbitMQ Quorum Queues:
  https://www.rabbitmq.com/docs/quorum-queues

- RabbitMQ Dead Letter Exchanges:
  https://www.rabbitmq.com/docs/dlx

- Spring Boot:
  https://docs.spring.io/spring-boot/

- Spring Cloud Compatibility:
  https://spring.io/projects/spring-cloud/

- Apache Camel:
  https://camel.apache.org/manual/

- Keycloak:
  https://www.keycloak.org/documentation

- Moodle 4.5 External Services:
  https://moodledev.io/docs/4.5/apis/subsystems/external

- Moodle 4.5 Manual Enrolment API source:
  https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/enrol/manual/externallib.php

- Moodle 4.5 Enrollment API source:
  https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/enrol/externallib.php

- OpenAPI Specification:
  https://spec.openapis.org/oas/v3.1.0

- AsyncAPI:
  https://www.asyncapi.com/docs/reference/specification/v3.0.0

- JSON Schema:
  https://json-schema.org/draft/2020-12

- JSON Canonicalization Scheme:
  https://www.rfc-editor.org/rfc/rfc8785

- Testcontainers:
  https://java.testcontainers.org/

- Playwright:
  https://playwright.dev/

- k6:
  https://grafana.com/docs/k6/

---

# END OF SOFTWARE DESIGN DOCUMENT

Document Version: 2.0.

Design Baseline: Approved.

Implementation Verification: Pending.

Implementation must proceed through approved specifications, contracts, automated tests and defined release gates.

No undocumented architecture deviation is permitted.
