# Bootstrap SDU S0

1. Use the pinned images in `infra/images.lock.env` and the Java/Maven versions in the version matrix. Build the Gateway JAR with `.\mvnw.cmd -B -ntp -pl apps/gateway package` or the equivalent Maven Wrapper command on Linux. Prepare deployment-specific Compose environment values, role password files and TLS material through the environment's secret store. Keep the public HTTPS issuer stable across restarts and restores. [Version matrix](version-matrix.md)
2. From the repository root, run `docker compose --env-file infra/images.lock.env --env-file <deployment-env> -f infra/compose/compose.yaml --profile foundation config --quiet`. Start the same project with `up --detach --wait`. Preserve its project name and persistent volumes.
3. PostgreSQL and RabbitMQ provision the declared databases, roles and topology. Keycloak migration imports the realm with `--override=false`, applies runtime grants and starts Keycloak with Liquibase validation. Verify the discovery issuer, Gateway health and the lack of public PostgreSQL, RabbitMQ and Keycloak ports. Run the [S0 verification suite](ci-verification.md). [Keycloak provisioning](../../infra/keycloak/README.md)

## Test identities

`infra/keycloak/sdu-realm.json` is the seed identity manifest for the test realm. The configured HTTPS `KC_HOSTNAME` plus `/realms/sdu` defines the issuer. Each imported user ID is its OIDC `sub`. The `sdu.fixture.studentId` attribute supplies the separate Student UUID. Keep both identifiers stable and bind each Student identity to the verified `(iss, sub)` pair. The test realm uses UUID-shaped subjects. Student preserves each subject as opaque, case-sensitive ASCII and percent-decodes it once for internal identity lookup.

The 100 ACTIVE profiles are `sdu-test-student` and `sdu-test-student-002` through `sdu-test-student-100`. The separate `sdu-test-student-inactive` profile can authenticate and is INACTIVE for Student eligibility. The Keycloak fixture attributes describe the planned Student seed input. OIDC tokens carry identity and roles. S1's controlled Student seed applies the fixture status to Student's own database and records its normal history and outbox effects.

After applying the Student Flyway migration with `student_migration`, run the packaged Student JAR with `seed infra/keycloak/sdu-realm.json`. Set `SDU_STUDENT_ISSUER` to the verified HTTPS issuer, `SDU_STUDENT_JDBC_URL` to the dedicated Student database, `SDU_STUDENT_DB_PASSWORD_FILE` to the runtime secret file and `SDU_STUDENT_SEED_ACTOR_ISSUER` / `SDU_STUDENT_SEED_ACTOR_SUBJECT` to the trusted local seed actor. Starting the JAR in HTTP mode also requires `SDU_STUDENT_JWKS_URI` and `SDU_STUDENT_ISSUER_CA`.

For a registration fixture, read `clock_timestamp()` from the Enrollment test database to capture the fixture clock. Use a window such as 30 seconds before that instant through one hour after it and derive term dates and weekly slots from the same instant in Asia/Ho_Chi_Minh. Boundary tests derive their own window from their fixture clock.

Repeat bootstrap using the same project, issuer and volumes. The existing realm is preserved. For an environment created before the fixture cohort was added, use a fresh isolated test project or provision missing fixtures through authorized Keycloak administration with the manifest identities. Verify the original IDs before proceeding. The offline import deliberately preserves existing accounts and their credentials.

## Local S1 profile

Use the same image lock, credentials and certificates as foundation. In the deployment env, set `SDU_GATEWAY_PROFILES=foundation,s1`. Set `SDU_IAM_PUBLIC_HOST` to the hostname in `SDU_IAM_BASE_URL` and give Gateway a matching TLS certificate. Set `SDU_GATEWAY_TLS_PORT` and `SDU_HTTPS_PORT` to the port in that URL, using `443` when the URL omits its port. The public hostname resolves to Gateway on the Compose network. `SDU_IAM_HOST` remains a separate private DNS name on the Keycloak certificate. Keep PostgreSQL, RabbitMQ, Keycloak and the four core JARs on the internal network.

Build the apps and the local Flyway runner with `.\mvnw.cmd -B -ntp package` from the root. The PowerShell commands below use an explicit Compose project and a deployment env with its secret mount paths. The example stages infrastructure, runs the pinned Flyway from the existing Student artifact as a separate process with one migration credential at a time, then uses the supported Student seed command. Set the two seed actor variables to the trusted local bootstrap actor for this environment.

```powershell
$sduProject = 'sdu'
$sduDatabaseSecrets = '<absolute path used by SDU_DB_PASSWORD_DIR>'
$sduIssuer = '<SDU_IAM_BASE_URL>/realms/sdu'
$sduSeedActorIssuer = '<trusted seed actor issuer>'
$sduSeedActorSubject = '<trusted seed actor subject>'
$sduCompose = @('--project-name', $sduProject, '--env-file', 'infra/images.lock.env',
    '--env-file', '<deployment-env>', '-f', 'infra/compose/compose.yaml', '--profile', 's1')
docker compose @sduCompose up --detach --wait postgres rabbitmq keycloak
if ($LASTEXITCODE) { throw 'SDU infrastructure bootstrap failed' }

$sduJavaImage = (Get-Content infra/images.lock.env | Where-Object { $_ -like 'JAVA_RUNTIME_IMAGE=*' }).Split('=', 2)[1]
$sduStudentJar = (Resolve-Path services/student/target/student-service-0.1.0-SNAPSHOT.jar).Path
$sduFlywayClasses = (Resolve-Path tests/infrastructure/target/test-classes).Path
foreach ($sduOwner in @('student', 'catalog', 'enrollment', 'billing')) {
    $sduMigrationDir = (Resolve-Path "services/$sduOwner/src/main/resources/db/migration").Path
    $sduMigrationSecret = Join-Path $sduDatabaseSecrets "${sduOwner}_migration"
    docker run --rm --network "${sduProject}_internal" `
        -v "${sduStudentJar}:/flyway-dependencies.jar:ro" -v "${sduFlywayClasses}:/s1-classes:ro" `
        -v "${sduMigrationDir}:/s1-migrations:ro" -v "${sduMigrationSecret}:/s1-migration-password:ro" `
        $sduJavaImage java -Dloader.path=/s1-classes -Dloader.main=vn.sdu.infrastructure.S1Flyway `
        -cp /flyway-dependencies.jar org.springframework.boot.loader.launch.PropertiesLauncher $sduOwner
    if ($LASTEXITCODE) { throw "Flyway failed for $sduOwner" }
}

$sduRealm = (Resolve-Path infra/keycloak/sdu-realm.json).Path
docker compose @sduCompose run --rm --no-deps -T -v "${sduRealm}:/s1-realm.json:ro" `
    -e "SDU_STUDENT_SEED_ACTOR_ISSUER=$sduSeedActorIssuer" -e "SDU_STUDENT_SEED_ACTOR_SUBJECT=$sduSeedActorSubject" `
    -e "SDU_STUDENT_ISSUER=$sduIssuer" student-service java -jar /opt/sdu/service.jar seed /s1-realm.json
if ($LASTEXITCODE) { throw 'Student seed failed' }
docker compose @sduCompose up --detach --wait
```

`ComposeSmokeIT.s1ProfileStartsPrivateCoreServices` applies this order in a disposable project and verifies all four service routes through HTTPS Gateway with Keycloak credentials.

## S3 Integration and Accounting deployment

Use `--profile s3` in `$sduCompose`. Build the active JARs and compile the existing migration launcher with `.\mvnw.cmd -B -ntp package`. Prepare and verify the pinned Moodle instance first. Keep its project name, frontend network and both volumes. [Moodle setup](moodle-bootstrap.md)

Add these settings to the deployment environment file. Keep all password and token contents in their access-restricted files. Use the same files when restarting a project with existing data.

| Setting | Value |
| --- | --- |
| `SDU_GATEWAY_PROFILES` | `foundation,s1` |
| `SDU_GATEWAY_INTEGRATION_BASE_URL` | `http://camel-esb:8080` |
| `SDU_MOODLE_NETWORK` | `sdu-s3-moodle_frontend` for the approved local instance |
| `SDU_MOODLE_PRIVATE_URL` | `http://web` on that network |
| `SDU_MOODLE_HTTP_AUTHORITY` | `127.0.0.1:18880` to match Moodle's configured canonical Host on this instance |
| `MOODLE_STUDENT_ROLE_ID` | Assignable role from the approved fixture manifest |
| `MOODLE_COURSE_READBACK_WITNESS_ID` | Known enrolled witness from that manifest |
| `SDU_MOODLE_TOKEN_FILE` | Absolute path to the approved Moodle service token file |
| `SDU_ACCOUNTING_PASSWORD_FILE` | Absolute path to the SOAP password shared by the simulator and `integration` SOAP client |

Provision `integration_migration`, `integration_runtime`, `legacy_accounting_migration` and `legacy_accounting_runtime` in the existing PostgreSQL role secret directory. Provision `integration` and `observer` RabbitMQ files and `SDU_INTEGRATION_CLIENT_SECRET` in the Keycloak migration secrets directory. Use the existing `integration` confidential client with `student.identity.read`, `enrollment.ownership.read` and `billing.ownership.read`. Verify the installed realm has the integration client, audience and scope mappings. Keycloak's `--override=false` import preserves existing realms. If those objects are missing in an older realm, reconcile them through the approved realm administration process before deployment. [Keycloak provisioning](../../infra/keycloak/README.md)

1. Run `docker compose @sduCompose config --quiet`, then `docker compose @sduCompose up --detach --wait postgres rabbitmq keycloak`.
2. Apply and validate Flyway for the four core databases as above. Use the same launcher for owner `integration` with `integrations/camel-esb/src/main/resources/db/migration` and owner `legacy_accounting` with `external/legacy-accounting-soap/src/main/resources/db/migration`. Mount only each owner's migration password into the launcher. Runtime containers mount only their respective DB runtime password.
3. Seed Student as above. Run `docker compose @sduCompose up --detach --wait student-service catalog-service enrollment-service billing-service`, then `docker compose @sduCompose up --detach --wait legacy-accounting-soap`, then `docker compose @sduCompose up --detach --wait camel-esb`. Check exit codes at each step. The S3 services check storage readiness against their own schema.
4. Start Gateway with `docker compose @sduCompose up --detach --wait gateway`. Verify an authorized Integration API call through HTTPS, a Moodle mapping check through the private container path and denial of direct host access to SOAP, broker and internal REST. SOAP listens at `http://legacy-accounting-soap:8080/ws/accounting` on the SDU internal network.
5. Record container states, `docker info`, `docker system df`, `docker stats --no-stream` and a `pg_stat_activity` count by runtime role. The Compose JVMs have `-Xmx384m` / four active processors for ESB and `-Xmx256m` / two active processors for Accounting. Their memory limits are 896 MiB and 640 MiB respectively. Accounting uses a four-connection JDBC pool. Integration uses direct JDBC connections and allows four worker turns per target.

To suspend Accounting independently, run `docker compose @sduCompose stop legacy-accounting-soap`. Resume it with `docker compose @sduCompose up --no-deps --detach --wait legacy-accounting-soap`. Keep Enrollment and Billing available and verify that pending work advances and the existing accepted ledger entry retains its reference. For an ordinary full-project restart use `stop` followed by `up --detach --wait` with the same project and environment. PostgreSQL, RabbitMQ and Moodle volumes retain durable state.

### S3 operational signals

Collect Actuator from inside the private deployment network. ESB `/actuator/health/readiness` reflects its local storage. `/actuator/health/remotes` reports Moodle and Accounting separately from readiness using observed remote work. `UNKNOWN` means no worker or reconciliation connectivity result since startup. `/actuator/health/messaging` reports publisher degradation. Check core health and synchronization status independently during a remote outage.

| Signal | Internal measurement |
| --- | --- |
| Backlog and failures | `sdu.rabbit.queue.depth` by queue and `sdu.integration.tasks` by `state` |
| Inbox | `sdu.inbox.duplicates`, `sdu.inbox.quarantine`, `sdu.inbox.processing.failures` |
| Publisher | `sdu.outbox.pending`, `sdu.outbox.oldest.unpublished.age`, `sdu.outbox.confirm.failures`, `sdu.outbox.mandatory.returns` |
| Retry and recovery | `sdu.integration.retries`, `sdu.integration.expired.leases`, `sdu.integration.breaker.state` by target (`0` closed, `1` open, `2` half-open eligible) |
| Reconciliation and latency | `sdu.integration.reconciliation.drift`, `sdu.integration.accounting.conflicts`, `sdu.integration.sync.latency` from durable task creation to worker success |

Raise an operational alert when the oldest unpublished event exceeds 60 seconds, a task reaches `FAILED`, an Accounting conflict is recorded, a required RabbitMQ binding is missing, or storage failure persists. Use the messaging health and centrally provisioned binding definitions to diagnose the broker condition. Query the approved metrics with `/actuator/metrics/{name}` and optional `tag` parameters. Use the existing [messaging recovery procedure](core-messaging-recovery.md) before any archive replay. Keep alert payloads and collected JSON logs free of credentials, request or response bodies and student profile data.

### S4 Analytics storage bootstrap

Use the same Compose project and deployment environment with the `s4` profile enabled. Apply and validate Flyway through the existing launcher with owner `analytics` and migrations at `services/analytics/src/main/resources/db/migration`. Mount only the `analytics_migration` password for that invocation. Then start `analytics-service` with `docker compose @sduCompose --profile s4 up --detach --wait analytics-service`. The Analytics process uses the `analytics_runtime` password and reports its local storage readiness at `/actuator/health/readiness` on the private network.

## S5 isolated deployment

1. Record the source and JAR SHA-256 inventory, [runtime pins](version-matrix.md), UTC, Docker Linux resources and available disk. Choose fresh SDU and Moodle project names, ports and owned volumes. Prepare separate, access-restricted directories for secrets, runtime configuration and evidence. Keep the prior RabbitMQ 4.1.4 broker and its volumes within its original fixture.
2. Start and verify the pinned Moodle fixture using a dedicated `SDU_TEST_MOODLE_PROJECT` and `SDU_TEST_MOODLE_PORT`. Apply the S1/S3 role configuration above, enable `s1`, `s3` and `s4`, then validate the resolved Compose configuration with `config --quiet`. Start the database, broker and Keycloak first. Liquibase runs with migration ownership and Keycloak starts with schema validation. Run the owner-scoped Flyway migrations and the Student seed before starting runtime services. Authorize the verified new Analytics bootstrap with the deployment audit reference before admitting events. [Moodle bootstrap](moodle-bootstrap.md) · [Analytics authorization](analytics-bootstrap-authorization.sql)
3. Start the domain services, Accounting simulator and ESB, then Analytics and the HTTPS Gateway. Verify the OIDC issuer, authenticated API smoke, role/owner denial and private backend ports. Start the Web client with its pinned Node/npm and dependencies. Check Moodle membership with the authorized witness and Accounting by immutable payment ID. Repeat bootstrap on the same candidate project with the same credentials, issuer and volumes, then restart and verify the saved seed, database state and durable broker deliveries.

| Symptom | Operator check |
| --- | --- |
| DB or IAM readiness fails | Check each owner migration and schema history. Verify PostgreSQL runtime CONNECT grants and Keycloak Liquibase validation before retrying startup. Keep the issuer and TLS identity fixed. |
| Broker restarts or a queue grows | Check the nine required bindings, quorum policies, ready/unacked and the oldest unsent Outbox event. Use the authorized observer and the [messaging recovery procedure](core-messaging-recovery.md). |
| Moodle or SOAP is DEGRADED | Check ESB remote health and core readiness separately. Reconcile a Moodle pair by desired version and verified membership. Verify SOAP by payment ID and retain the original payment and ledger reference. |
| Analytics remains STALE or INCOMPLETE | Confirm the closure/snapshot and cohort evidence, then check authenticated quorum depth, bindings and archive coverage. Certify only after matching receipts and restored cohorts. Follow the [restore runbook](backup-restore.md) for AT-111/160. |
