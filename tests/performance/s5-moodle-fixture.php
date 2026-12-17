<?php
// Bootstrap only the synthetic benchmark namespace on the isolated Batch C site.
define('CLI_SCRIPT', true);
require '/var/www/html/config.php';
require_once($CFG->dirroot . '/course/lib.php');
require_once($CFG->dirroot . '/user/lib.php');

$run = getenv('SDU_PERF_RUN');
$mode = getenv('SDU_PERF_MODE');
if (!preg_match('/^s5p[0-9a-f]{12}$/D', $run) || !in_array($mode, ['seed', 'readback'], true)) {
    throw new RuntimeException('Invalid performance fixture namespace or operation.');
}

$fixture = json_decode(file_get_contents("$CFG->dataroot/sdu-fixture.json"), true, 512, JSON_THROW_ON_ERROR);
$category = $DB->get_field('course_categories', 'id', ['idnumber' => 'SDU-S3'], MUST_EXIST);
$cases = ['warm', 'warm-pay', 'pay', 'h-main', 'h-create', 'h-cancel', 'h-final', 'l-main', 'l-create', 'l-cancel', 'l-final'];
\core\session\manager::set_user(get_admin());
$account = $DB->get_field('user', 'id', ['username' => 'sdu_integration'], MUST_EXIST);
$profile = $DB->get_field('role', 'id', ['shortname' => 'sdu_fixture_profile'], MUST_EXIST);
$manual = enrol_get_plugins(true)['manual'];
$users = [];
$courses = [];
$members = [];

if ($mode === 'seed') {
    $transaction = $DB->start_delegated_transaction();
    for ($number = 1; $number <= 100; $number++) {
        $username = sprintf('%s-%03d', $run, $number);
        $users[] = (int)user_create_user((object)[
            'username' => $username, 'firstname' => 'Synthetic', 'lastname' => $username,
            'email' => $username . '@example.invalid', 'auth' => 'manual', 'confirmed' => 1,
            'mnethostid' => $CFG->mnet_localhost_id, 'password' => 'Aa1!' . bin2hex(random_bytes(24)),
        ]);
        role_assign($profile, $account, context_user::instance(end($users))->id);
    }
}

foreach ($cases as $case) {
    $name = "$run-$case";
    if ($mode === 'seed') {
        $course = create_course((object)[
            'fullname' => $name, 'shortname' => $name, 'category' => $category, 'visible' => 1,
        ]);
        $manuals = array_filter(enrol_get_instances($course->id, true), fn($instance) => $instance->enrol === 'manual');
        if (count($manuals) !== 1) {
            throw new RuntimeException('Expected exactly one enabled manual enrolment instance.');
        }
        $manual->enrol_user(reset($manuals), $fixture['enrolled'], $fixture['studentRole'], 0, 0, ENROL_USER_ACTIVE);
    } else {
        $course = $DB->get_record('course', ['shortname' => $name], '*', MUST_EXIST);
        $members[$case] = array_map('intval', array_keys(get_enrolled_users(
            context_course::instance($course->id), '', 0, 'u.id', 'u.id ASC', 0, 0, true)));
    }
    $courses[$case] = (int)$course->id;
}

if ($mode === 'seed') {
    $transaction->allow_commit();
}
echo json_encode(['courses' => $courses, 'users' => $users, 'members' => $members,
    'witness' => $fixture['enrolled']], JSON_THROW_ON_ERROR);
