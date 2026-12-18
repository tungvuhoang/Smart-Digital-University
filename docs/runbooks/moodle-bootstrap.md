# Moodle 4.5 contract and bootstrap

## S0 offline review

The §22 request uses POST with form fields at `/webservice/rest/server.php`. The REST implementation reads `wstoken`, `wsfunction` and `moodlewsrestformat=json`. For the manual functions it serializes a successful result as JSON null. Error JSON can include `exception`, `errorcode` and `message`. [Moodle 4.5 External Services](https://moodledev.io/docs/4.5/apis/subsystems/external) · [REST implementation](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/webservice/rest/locallib.php)

The manual functions receive the `enrolments` array. Enrolment requires user, course and role IDs and accepts start, end and suspension fields. Unenrolment requires user and course IDs and accepts an optional role. The declared capabilities are `enrol/manual:enrol` and `enrol/manual:unenrol`. Verify assignable roles separately on the instance. [Manual enrolment implementation](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/enrol/manual/externallib.php) · [Function declarations](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/enrol/manual/db/services.php)

`core_enrol_get_users_courses` takes `userid` and optional `returnusercount`. The result contains active enrolments in courses the calling account can access. User lookup takes `field` and `values[]`. Course lookup takes `field` and `value`. [Enrolment API source](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/enrol/externallib.php) · [User API source](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/user/externallib.php) · [Course API source](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/course/externallib.php)

`MoodleRestContractTest` checks the SDD §22 request and response examples offline against those function signatures and response shapes.

## S3 runtime verification

Before implementing the adapter, use an approved Moodle 4.5-compatible test instance. Enable Web Services, REST and manual enrolment. Configure a dedicated account and restricted external service. Use site-generated Web Services API documentation and the service configuration to confirm enabled functions, token restrictions and the assignable student role. Inject `MOODLE_WS_TOKEN` through the environment's secret mechanism and keep it out of URLs, logs and evidence.

For each supported course context, verify the mapped course and active user with the read-only lookups. Confirm that the service account sees a known enrolled fixture and that a known unenrolled fixture returns no matching course with the same verified permissions. Use dedicated mapped courses and record the instance version, function list, permissions checked and fixture outcomes. Run AT-14, AT-15 and the remaining applicable real-integration tests in S3.

## Local Docker test candidate for S3

Use a local, private Moodle LMS instance. At the 2026-12-06 planning checkpoint, Moodle 4.5.16 is the candidate for the 4.5 contract line. The upstream `moodlehq/moodle-docker` test project exercises 4.5 with PHP 8.3 and PostgreSQL. On Windows use Docker Desktop Linux containers and a supported host shell (WSL 2 or the upstream Windows wrapper). Pin the selected Moodle release/commit, tooling commit and resolved image digests before recording a reproducible setup. Use a separate Moodle database, persistent data directory and disposable test fixtures. Validate PHP extensions and limits against the release requirements. See [Moodle releases](https://moodledev.io/general/releases#moodle-45-lts), [Moodle 4.5 requirements](https://moodledev.io/general/releases/4.5), [Moodle Docker setup](https://github.com/moodlehq/moodle-docker) and [upstream CI matrix](https://github.com/moodlehq/moodle-docker/blob/main/.github/workflows/ci.yml).

Before adapter work, record the following on the installed instance and from the future ESB network path.

1. Resolve the configured base URL from the caller environment, confirm server version, trust and timeouts, and verify restart persistence. Use a private Docker network route or another approved private endpoint. Restrict redirects and exposure.
2. Configure the dedicated account, restricted external service and issued token. Confirm REST and manual enrolment are enabled. Compare the generated site API documentation and enabled service functions for `enrol_manual_enrol_users`, `enrol_manual_unenrol_users`, `core_enrol_get_users_courses` and the approved user/course lookup functions used during verification.
3. Confirm the student role ID is assignable and the integration account has enrol, unenrol, role assignment and read-back capability in every mapped course context. Verify valid active users and dedicated courses with one intended manual enrolment instance, with fixtures known to be enrolled and unenrolled. Exercise a limited-permission result to demonstrate why missing visibility cannot prove absence.
4. Set `MOODLE_BASE_URL`, `MOODLE_INSTANCE_ID`, `MOODLE_STUDENT_ROLE_ID`, `MOODLE_CONNECT_TIMEOUT_MS` and `MOODLE_RESPONSE_TIMEOUT_MS`. Supply `MOODLE_WS_TOKEN` by secret injection. Capture timestamps, redacted function/access evidence, fixture outcomes and resource IDs suitable for test evidence.
5. Run both mandatory service-to-Moodle flows with the actual remote system at the S3 gate. Add the outage, recovery and reconciliation evidence where the AT calls for it. The planning review does not constitute runtime verification.

The existing [T-011 evidence](task-evidence.md) covers the offline contract. Use [S3 tasks](../../specs/002-s3-camel-esb/tasks.md) for the execution checkpoint.

## Reproduce the local S3 instance

Run from the repository root on Windows with Docker Desktop in Linux mode.

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File infra/moodle/start.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File infra/moodle/verify.ps1
```

The separate `sdu-s3-moodle` Compose project binds only `127.0.0.1:18880` for the host ESB process. PostgreSQL is on its own internal network with no published port. The project owns its PostgreSQL and Moodle data volumes. Both volumes survive container restart. Keep the volumes and the matching credential files together when resuming.

The S3 Compose profile attaches only `camel-esb` to the existing `sdu-s3-moodle_frontend` network and uses `http://web/webservice/rest/server.php` for transport. The configured HTTP authority matches Moodle's canonical `127.0.0.1:18880` Host so Moodle handles the POST directly. Redirects remain disabled. Moodle PostgreSQL stays on the separate `database` network. Keep the approved loopback URL for browser and host-side fixture checks. The S3 container receives the token through a read-only config tree mount. See the [S3 bootstrap](bootstrap.md#s3-integration-and-accounting-deployment) for the role, witness and secret file settings.

Setup verifies the Moodle v4.5.17 commit `9bf85a81cca25af2547355ad8950c40118567833`. Compose pins PHP 8.3.37 with Apache on Alpine 3.25.1 and PostgreSQL 16.16 on Alpine 3.25. On a fresh amd64 engine, run `powershell -NoProfile -ExecutionPolicy Bypass -File infra/build-verification-image.ps1 -Image Moodle -OutputDirectory logs/moodle-image` before bootstrap. The build verifies the locked APK checksums and installs signed packages offline. The local project uses the web and database services with persistent storage and loopback host access. For a fixture on a previous pin, retain its directory and volumes and select a fresh S5 project and loopback port. The upstream tooling reference is Moodle Docker commit `f0583ec8b00ebdefef51c99f15cd37e19299a998`. [Moodle Compose](../../infra/moodle/compose.yaml) · [APK lock](../../infra/moodle/apk-lock.tsv) · [Moodle release notes](https://moodledev.io/general/releases/4.5/4.5.17) · [Moodle Docker configuration](https://github.com/moodlehq/moodle-docker/tree/f0583ec8b00ebdefef51c99f15cd37e19299a998)

The setup stores credentials and the two expiring fixture tokens under the ignored, access-restricted `infra/moodle/.env.runtime/` directory. The approved integration token is in `token`. Read it only into the ESB process environment as `MOODLE_WS_TOKEN`. The verification control reads `limited-token` for the account without course capabilities. The service allowlists the two accounts, and the tokens expire after seven days. Renew the tokens on the isolated instance if resuming past expiry. Keep token contents out of terminal history and run artifacts. Disable HTTP body logging.

The fixture manifest contains the actual Moodle release, assignable student role and synthetic resource IDs. Use `MOODLE_BASE_URL=http://127.0.0.1:18880`, `MOODLE_INSTANCE_ID=moodle-demo`, the manifest role ID, `MOODLE_CONNECT_TIMEOUT_MS=3000` and `MOODLE_RESPONSE_TIMEOUT_MS=10000`. The two dedicated courses each have an active fixture and a fixture with known absence. The verification script exercises all five functions and restores the initially absent fixture after testing the mutations. It also checks that limited permissions can produce an apparent absence for an enrolled user. The runtime verification evidence is recorded under T-067 in [task evidence](task-evidence.md).

For the adapter, set `MOODLE_COURSE_READBACK_WITNESS_ID` to the manifest's `enrolled` user ID. Keep that fixture actively enrolled in every supported course. The worker verifies the target account and course and requires the token to see the witness in that course before accepting a missing membership. Use the dedicated courses without separate groups so the witness and mapped students share participant visibility. A filtered or unavailable read-back leaves the task eligible for bounded retry.

Run the actual Moodle acceptance suite from the repository root with the current core and ESB jars built, Docker access and the protected fixture directory available. Its outage case stops and starts the isolated Moodle web container. Keep other fixture runs idle while this suite owns the fixtures.

```powershell
.\mvnw.cmd -B -ntp -pl tests/infrastructure "-Dtest=MoodleRestContractTest" "-Dit.test=MoodleRuntimeAcceptance" clean integration-test failsafe:verify
```
