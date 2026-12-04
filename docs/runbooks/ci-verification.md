# S0 CI and local verification

Run `.\mvnw.cmd -B -ntp clean verify` from the repository root on Windows with Java 21 and Docker Desktop running Linux containers. CI runs the equivalent Maven Wrapper command on its Docker-enabled Linux runner. Use a clean run for gate evidence so previous reports cannot satisfy the required suites.

Surefire runs unit and contract tests. Failsafe starts real PostgreSQL, RabbitMQ and Keycloak and runs the Compose smoke and security suites. The infrastructure verify phase checks reports for every required `*Test` and `*IT` source class and fails on missing, empty, skipped or failed reports. The event suite checks example payloads, negative schema cases and canonical hashes. The inventory test checks six REST definitions, SOAP WSDL/XSD, AsyncAPI and the exact event identities and payload references. The Constitution mirror check compares raw bytes.

The S1 verify phase runs `S1GateTest.requiredEvidenceAndNoSkippedTests` after the Failsafe integration-test phase. It checks the predecessor task evidence, current required test reports, k6 results from `CoreAcceptanceIT` and the S1 handoff. The full report guard also requires the S1 gate's own report. [S1 acceptance](s1-acceptance.md)

`DatabaseIsolationIT.flywayMigratesAndValidatesReferenceSchemas` runs the four approved S1 reference migrations with Flyway against fresh individual databases using their own migration roles. It validates history/checksums and verifies a second migrate applies zero scripts. S0 uses the reference SQL. Service migrations ship with their scoped S1 tasks. Keycloak uses its separately verified Liquibase bootstrap.

The CI workflow scans Git history with a pinned Gitleaks image and redacts secret values in logs. A finding fails the job. Gateway unit coverage is generated under `apps/gateway/target/site/jacoco/` and uploaded as an artifact. S0 sets no coverage threshold.
