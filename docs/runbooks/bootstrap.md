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
