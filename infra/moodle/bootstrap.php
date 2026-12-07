<?php
if (($argv[1] ?? '') === 'install') {
    // Feed the installer in-process so the password stays out of command arguments.
    $_SERVER['argv'] = ['install_database.php', '--agree-license', '--fullname=SDU Moodle S3',
        '--shortname=SDU-S3', '--adminemail=admin@example.invalid',
        '--adminpass=' . trim(file_get_contents('/run/secrets/moodle_admin'))];
    require '/var/www/html/admin/cli/install_database.php';
    exit;
}

define('CLI_SCRIPT', true);
require '/var/www/html/config.php';
require_once($CFG->dirroot . '/course/lib.php');
require_once($CFG->dirroot . '/user/lib.php');
require_once($CFG->dirroot . '/webservice/lib.php');

$metadata = "$CFG->dataroot/sdu-fixture.json";
if (is_file($metadata)) {
    exit(0);
}
if ($DB->record_exists('external_services', ['shortname' => 'sdu_s3'])) {
    throw new RuntimeException('An existing SDU service needs inspection before bootstrap.');
}
\core\session\manager::set_user(get_admin());
set_config('enablewebservices', 1);
set_config('webserviceprotocols', 'rest');
$system = context_system::instance();
$manual = enrol_get_plugins(true)['manual'] ?? throw new RuntimeException('Manual enrolment is disabled.');
$student = (int)$DB->get_field('role', 'id', ['shortname' => 'student'], MUST_EXIST);

function fixture_user(string $name): int {
    global $CFG;
    return user_create_user((object)[
        'username' => $name, 'firstname' => 'Fixture', 'lastname' => $name, 'confirmed' => 1,
        'email' => $name . '@example.invalid', 'auth' => 'manual', 'mnethostid' => $CFG->mnet_localhost_id,
        'password' => 'Aa1!' . bin2hex(random_bytes(24)),
    ]);
}

function fixture_role(string $name, context $context, array $capabilities): int {
    $role = create_role($name, $name, '');
    set_role_contextlevels($role, [$context->contextlevel]);
    foreach ($capabilities as $capability) {
        assign_capability($capability, CAP_ALLOW, $role, $context->id);
    }
    return $role;
}

$transaction = $DB->start_delegated_transaction();
$account = fixture_user('sdu_integration');
$limited = fixture_user('sdu_visibility_control');
$enrolled = fixture_user('sdu_enrolled');
$unenrolled = fixture_user('sdu_unenrolled');
$restRole = fixture_role('sdu_rest', $system, ['webservice/rest:use']);
role_assign($restRole, $account, $system->id);
role_assign($restRole, $limited, $system->id);
$profileRole = create_role('SDU fixture profile', 'sdu_fixture_profile', '');
set_role_contextlevels($profileRole, [CONTEXT_USER]);
assign_capability('moodle/user:viewdetails', CAP_ALLOW, $profileRole, $system->id);
assign_capability('moodle/user:viewalldetails', CAP_ALLOW, $profileRole, $system->id);
foreach ([$enrolled, $unenrolled] as $fixtureUser) {
    $userContext = context_user::instance($fixtureUser);
    role_assign($profileRole, $account, $userContext->id);
    role_assign($profileRole, $limited, $userContext->id);
}

$category = core_course_category::create(['name' => 'SDU S3', 'idnumber' => 'SDU-S3']);
$categoryContext = context_coursecat::instance($category->id);
$courseCapabilities = ['moodle/course:view', 'moodle/course:viewparticipants',
    'moodle/user:viewdetails', 'moodle/role:assign', 'enrol/manual:enrol', 'enrol/manual:unenrol'];
$courseRole = fixture_role('sdu_enrol', $categoryContext, $courseCapabilities);
core_role_set_assign_allowed($courseRole, $student);
role_assign($courseRole, $account, $categoryContext->id);

$shortnames = [];
foreach (['SDU-S3-A', 'SDU-S3-B'] as $shortname) {
    $course = create_course((object)['fullname' => $shortname, 'shortname' => $shortname,
        'category' => $category->id, 'visible' => 1]);
    $context = context_course::instance($course->id);
    $instances = enrol_get_instances($course->id, false);
    $manuals = [];
    foreach ($instances as $instance) {
        if ($instance->enrol === 'manual' && (int)$instance->status === ENROL_INSTANCE_ENABLED) {
            $manuals[] = $instance;
        } elseif ((int)$instance->status === ENROL_INSTANCE_ENABLED) {
            enrol_get_plugin($instance->enrol)->update_status($instance, ENROL_INSTANCE_DISABLED);
        }
    }
    if (count($manuals) !== 1 || !array_key_exists($student, get_assignable_roles($context, ROLENAME_ALIAS, false, $account))) {
        throw new RuntimeException('Invalid manual enrolment instance or assignable role.');
    }
    foreach ($courseCapabilities as $capability) {
        if (!has_capability($capability, $context, $account) || has_capability($capability, $context, $limited)) {
            throw new RuntimeException('Unexpected course capability grant.');
        }
    }
    $manual->enrol_user($manuals[0], $enrolled, $student, 0, 0, ENROL_USER_ACTIVE);
    $shortnames[$course->id] = $shortname;
}

$functions = ['enrol_manual_enrol_users', 'enrol_manual_unenrol_users', 'core_enrol_get_users_courses',
    'core_user_get_users_by_field', 'core_course_get_courses_by_field'];
$web = new webservice();
$serviceId = $web->add_external_service((object)['name' => 'SDU S3', 'shortname' => 'sdu_s3',
    'enabled' => 1, 'restrictedusers' => 1, 'downloadfiles' => 0, 'uploadfiles' => 0]);
foreach ($functions as $function) {
    \core_external\external_api::external_function_info($function);
    $web->add_external_function_to_service($function, $serviceId);
}
$service = $DB->get_record('external_services', ['id' => $serviceId], '*', MUST_EXIST);
$expires = time() + 7 * DAYSECS;
$tokens = [];
foreach (['token' => $account, 'limited-token' => $limited] as $file => $uid) {
    $web->add_ws_authorised_user((object)['externalserviceid' => $serviceId, 'userid' => $uid]);
    $tokens[$file] = \core_external\util::generate_token(EXTERNAL_TOKEN_PERMANENT, $service, $uid, $system, $expires);
}

$transaction->allow_commit();
umask(0077);
foreach ($tokens as $file => $token) {
    if (file_put_contents("$CFG->dataroot/sdu-$file", $token, LOCK_EX) === false) {
        throw new RuntimeException('Unable to save a runtime token.');
    }
}
$fixture = ['release' => $CFG->release, 'studentRole' => $student, 'enrolled' => $enrolled,
    'unenrolled' => $unenrolled, 'shortnames' => $shortnames, 'courses' => array_keys($shortnames),
    'functions' => $functions, 'expiresUtc' => gmdate(DATE_ATOM, $expires), 'courseCapabilities' => $courseCapabilities];
if (file_put_contents($metadata, json_encode($fixture, JSON_THROW_ON_ERROR), LOCK_EX) === false) {
    throw new RuntimeException('Unable to save Moodle fixture metadata.');
}
