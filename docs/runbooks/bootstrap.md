# Bootstrap SDU S0

1. Use the pinned images in `infra/images.lock.env` and the Java/Maven versions in the version matrix. Build the Gateway JAR with `.\mvnw.cmd -B -ntp -pl apps/gateway package` or the equivalent Maven Wrapper command on Linux. Prepare deployment-specific Compose environment values, role password files and TLS material through the environment's secret store. Keep the public HTTPS issuer stable across restarts and restores. [Version matrix](version-matrix.md)
2. From the repository root, run `docker compose --env-file infra/images.lock.env --env-file <deployment-env> -f infra/compose/compose.yaml --profile foundation config --quiet`. Start the same project with `up --detach --wait`. Preserve its project name and persistent volumes.
3. PostgreSQL and RabbitMQ provision the declared databases, roles and topology. Keycloak migration imports the realm with `--override=false`, applies runtime grants and starts Keycloak with Liquibase validation. Verify the discovery issuer, Gateway health and the lack of public PostgreSQL, RabbitMQ and Keycloak ports. Run the [S0 verification suite](ci-verification.md). [Keycloak provisioning](../../infra/keycloak/README.md)

## Test identities

`infra/keycloak/sdu-realm.json` is the seed identity manifest for the test realm. The configured HTTPS `KC_HOSTNAME` plus `/realms/sdu` defines the issuer. Each imported user ID is its OIDC `sub`. The `sdu.fixture.studentId` attribute supplies the separate Student UUID. Keep both UUIDs stable and bind each Student identity to the verified `(iss, sub)` pair.

The 100 ACTIVE profiles are `sdu-test-student` and `sdu-test-student-002` through `sdu-test-student-100`. The separate `sdu-test-student-inactive` profile can authenticate and is INACTIVE for Student eligibility. The Keycloak fixture attributes describe the planned Student seed input. OIDC tokens carry identity and roles. S1's controlled Student seed applies the fixture status to Student's own database and records its normal history and outbox effects.

For a registration fixture, read `clock_timestamp()` from the Enrollment test database to capture the fixture clock. Use a window such as 30 seconds before that instant through one hour after it and derive term dates and weekly slots from the same instant in Asia/Ho_Chi_Minh. Boundary tests derive their own window from their fixture clock.

Repeat bootstrap using the same project, issuer and volumes. The existing realm is preserved. For an environment created before the fixture cohort was added, use a fresh isolated test project or provision missing fixtures through authorized Keycloak administration with the manifest identities. Verify the original IDs before proceeding. The offline import deliberately preserves existing accounts and their credentials.
