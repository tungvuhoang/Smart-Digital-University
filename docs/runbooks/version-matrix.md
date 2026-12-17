# S0 dependency and image matrix

| Component | Locked version | Source and compatibility |
|---|---|---|
| Java | 21, host Microsoft OpenJDK 21.0.9+10 | Compiler release and Maven Enforcer require Java 21. Java runtime image uses Temurin 21.0.11+10. |
| Maven | 3.9.11, Wrapper 3.3.4 | The wrapper verifies the distribution SHA-256. |
| Spring Boot | 4.1.1 | Matches the [Apache Camel 4.22.2 parent POM](https://repo.maven.apache.org/maven2/org/apache/camel/camel-parent/4.22.2/camel-parent-4.22.2.pom). |
| Spring Cloud | 2025.1.2, Gateway 5.0.2 | [Spring Cloud release notes](https://spring.io/blog/2026/06/11/spring-cloud-2025-1-2-aka-oakwood-has-been-released/) list support for Spring Boot 4.1. |
| Camel Spring Boot and Apache CXF | 4.22.2 and 4.2.3 | The Camel release parent sets the CXF version. The reactor imports matching BOMs. |
| Hibernate ORM, Flyway, Spring AMQP | 7.4.5.Final, 12.4.0, 4.1.1 | Managed by Spring Boot 4.1.1. |
| PostgreSQL JDBC and RabbitMQ AMQP client | 42.7.13 and 5.30.0 | Managed by Spring Boot 4.1.1. Exercised by the infrastructure suite. |
| JUnit and Testcontainers | 5.11.4 and 1.21.4 | Test BOMs preserve the bootstrap JUnit 5 and Testcontainers 1.x generations. |
| NetworkNT JSON Schema validator | 3.0.9 | Test scope only. Validates OpenAPI payloads using Draft 2020-12 and format assertions on the Jackson 3 test classpath. |
| Java JSON Canonicalization | 1.1 | Test scope only. Produces RFC 8785 bytes for event and snapshot hash checks. |
| JaCoCo and Gitleaks | 0.8.16 and 8.24.3 | Gateway coverage and the CI secret scan. The [CI workflow](../../.github/workflows/verify.yml) pins the scanner image digest and action commit SHAs and selects Temurin 21.0.11+10. |
| Node.js and npm | 22.23.5 and 10.9.9 | Windows zip verified against the [Node release SHA-256 list](https://nodejs.org/dist/v22.23.5/SHASUMS256.txt). Frontend package resolution belongs to the web foundation task. |
| React and React DOM | 19.3.0 | Direct versions and resolved dependency integrity are recorded in the [web lockfile](../../apps/web/package-lock.json). |
| Vite and TypeScript | 8.4.0 and 6.0.3 | Vite supports the locked Node 22 release. `npm ci` and production build ran with Node 22.23.5/npm 10.9.9. |
| Docker | Desktop 4.100.1, Engine 29.9.3, Compose 5.7.1 | Windows 11 with Linux containers under WSL 2. |

The [image lock](../../infra/images.lock.env) records verified registry manifests for PostgreSQL 16.16, RabbitMQ 4.4.2-management with Ra 3.2.0, Keycloak 26.8.3, Eclipse Temurin 21.0.11+10 JRE and the Testcontainers Ryuk 0.12.0 helper. The infrastructure suite consumes the PostgreSQL, RabbitMQ and Ryuk digests. Compose foundation startup and Keycloak initialization have their own verification tasks.

S5 Batch C moves the PostgreSQL runtime and Moodle database to the same pinned PostgreSQL 16.16 image under Project Owner-approved T-098 remediation. Existing fixtures retain their original storage and runtime versions. [PostgreSQL 16.16 release notes](https://www.postgresql.org/docs/release/16.16/) · [Task evidence](task-evidence.md#t-098--security-và-runtime-pin-remediation).

Inspect the resolved Maven model with `.\mvnw.cmd -B -ntp org.apache.maven.plugins:maven-help-plugin:3.5.1:effective-pom -Doutput=target/s0-effective-pom.xml`. The startup test checks Spring Boot, the Spring Cloud compatibility verifier, Camel context startup and CXF initialization on Java 21. Validate image references against their registry with `docker buildx imagetools inspect <tag>`.

## Foundation resource budget

The T-007 host reports 16 logical processors and 34,164,101,120 bytes of physical RAM. Docker Desktop reports 16 CPUs and 16,672,960,512 bytes of RAM.

| Runtime | JVM heap | PostgreSQL pool |
|---|---|---|
| Keycloak | 256–768 MiB | 2–10 connections |
| Gateway | 128–384 MiB | No database connection |

PostgreSQL and RabbitMQ use private, persistent volumes. Keycloak data lives in PostgreSQL. The Gateway is the foundation HTTPS entrypoint and proxies the SDU realm endpoints used for OIDC. Its upstream connection verifies the private Keycloak DNS name against the mounted issuer CA.
