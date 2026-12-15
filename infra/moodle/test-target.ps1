function Get-MoodleTestTarget {
    if (!$env:SDU_TEST_MOODLE_PROJECT -and !$env:SDU_TEST_MOODLE_PORT) {
        return @{ Project = 'sdu-s3-moodle'; Port = 18880; Directory = '.env.runtime' }
    }
    $project = $env:SDU_TEST_MOODLE_PROJECT
    $port = $env:SDU_TEST_MOODLE_PORT
    if ($project -cnotmatch '^sdu-s5-[a-z0-9]+(?:-[a-z0-9]+)*$' -or $port -notmatch '^[1-9][0-9]{3,4}$' -or
        [int]$port -lt 1024 -or [int]$port -gt 65535 -or [int]$port -eq 18880) {
        throw 'Set an isolated S5 Moodle project and a distinct unprivileged loopback port.'
    }
    return @{ Project = $project; Port = [int]$port; Directory = ".env.runtime-$project" }
}
