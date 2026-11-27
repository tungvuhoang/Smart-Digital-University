# Moodle 4.5 contract and bootstrap

## S0 offline review

The §22 request uses POST with form fields at `/webservice/rest/server.php`. The REST implementation reads `wstoken`, `wsfunction` and `moodlewsrestformat=json`. For the manual functions it serializes a successful result as JSON null. Error JSON can include `exception`, `errorcode` and `message`. [Moodle 4.5 External Services](https://moodledev.io/docs/4.5/apis/subsystems/external) · [REST implementation](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/webservice/rest/locallib.php)

The manual functions receive the `enrolments` array. Enrolment requires user, course and role IDs and accepts start, end and suspension fields. Unenrolment requires user and course IDs and accepts an optional role. The declared capabilities are `enrol/manual:enrol` and `enrol/manual:unenrol`. Verify assignable roles separately on the instance. [Manual enrolment implementation](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/enrol/manual/externallib.php) · [Function declarations](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/enrol/manual/db/services.php)

`core_enrol_get_users_courses` takes `userid` and optional `returnusercount`. The result contains active enrolments in courses the calling account can access. User lookup takes `field` and `values[]`. Course lookup takes `field` and `value`. [Enrolment API source](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/enrol/externallib.php) · [User API source](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/user/externallib.php) · [Course API source](https://github.com/moodle/moodle/blob/MOODLE_405_STABLE/course/externallib.php)

`MoodleRestContractTest` checks the SDD §22 request and response examples offline against those function signatures and response shapes.

## Runtime verification — DEFERRED TO S3

Before implementing the adapter, use an approved Moodle 4.5-compatible test instance. Enable Web Services, REST and manual enrolment. Configure a dedicated account and restricted external service. Use site-generated Web Services API documentation and the service configuration to confirm enabled functions, token restrictions and the assignable student role. Inject `MOODLE_WS_TOKEN` through the environment's secret mechanism and keep it out of URLs, logs and evidence.

For each supported course context, verify the mapped course and active user with the read-only lookups. Confirm that the service account sees a known enrolled fixture and that a known unenrolled fixture returns no matching course with the same verified permissions. Use dedicated mapped courses and record the instance version, function list, permissions checked and fixture outcomes. Run AT-14, AT-15 and the remaining applicable real-integration tests in S3.
