<?php
unset($CFG);
global $CFG;
$CFG = new stdClass();
$CFG->dbtype = 'pgsql';
$CFG->dblibrary = 'native';
$CFG->dbhost = 'db';
$CFG->dbname = 'moodle';
$CFG->dbuser = 'moodle';
$CFG->dbpass = trim(file_get_contents('/run/secrets/db_runtime'));
$CFG->prefix = 'mdl_';
$CFG->dboptions = ['dbpersist' => false];
$CFG->wwwroot = 'http://127.0.0.1:' . (getenv('SDU_TEST_MOODLE_PORT') ?: '18880');
$CFG->dataroot = '/var/moodledata';
$CFG->directorypermissions = 0700;
$CFG->debugdisplay = false;
require_once(__DIR__ . '/lib/setup.php');
