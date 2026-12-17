$ErrorActionPreference = 'Stop'

. (Join-Path $PSScriptRoot 'test-target.ps1')
$target = Get-MoodleTestTarget
$runtime = Join-Path $PSScriptRoot $target.Directory
$fixture = Get-Content (Join-Path $runtime 'fixture.json') -Raw | ConvertFrom-Json
$baseUrl = "http://127.0.0.1:$($target.Port)"
$token = [IO.File]::ReadAllText((Join-Path $runtime 'token')).Trim()
$limitedToken = [IO.File]::ReadAllText((Join-Path $runtime 'limited-token')).Trim()

function Invoke-Moodle($function, $fields, $credential = $token) {
    $body = @{
        wstoken = $credential
        wsfunction = $function
        moodlewsrestformat = 'json'
    }
    foreach ($field in $fields.Keys) { $body[$field] = [string]$fields[$field] }
    try {
        $response = Invoke-WebRequest -UseBasicParsing -DisableKeepAlive -Method Post -MaximumRedirection 0 -TimeoutSec 10 `
            -Uri "$baseUrl/webservice/rest/server.php" -ContentType 'application/x-www-form-urlencoded' -Body $body
        return $response.Content
    } catch {
        $failure = $_.Exception
        $kind = $failure.GetType().Name
        if ($failure -is [Net.WebException]) { $kind += "/$($failure.Status)" }
        throw "Moodle transport failure during $function ($kind)."
    }
}

function Assert-Check($condition, $label) {
    if (!$condition) { throw "Moodle assertion failed ($label)." }
}

function Get-CourseIds($userId, $credential = $token) {
    $raw = Invoke-Moodle 'core_enrol_get_users_courses' @{userid = $userId; returnusercount = 0} $credential
    Assert-Check ($raw.TrimStart().StartsWith('[')) 'course membership response is an array'
    return ($raw | ConvertFrom-Json).id
}

Assert-Check ($fixture.release -eq '4.5.17 (Build: 20261207)' -and $fixture.courses.Count -eq 2 -and
    $fixture.studentRole -gt 0 -and $fixture.enrolled -gt 0 -and $fixture.unenrolled -gt 0 -and
    $fixture.enrolled -ne $fixture.unenrolled) 'fixture installation and identity'

foreach ($id in @($fixture.enrolled, $fixture.unenrolled)) {
    $raw = Invoke-Moodle 'core_user_get_users_by_field' @{field = 'id'; 'values[0]' = $id}
    $users = @($raw | ConvertFrom-Json)
    Assert-Check ($raw.TrimStart().StartsWith('[') -and $users.Count -eq 1 -and
        $users[0].id -eq $id -and $null -ne $users[0].suspended -and !$users[0].suspended -and
        $users[0].confirmed -eq 1) "active user $id"
}

foreach ($id in $fixture.courses) {
    $lookup = Invoke-Moodle 'core_course_get_courses_by_field' @{field = 'id'; value = $id} | ConvertFrom-Json
    Assert-Check ($lookup.courses.Count -eq 1 -and $lookup.courses[0].id -eq $id -and
        $lookup.courses[0].shortname -eq $fixture.shortnames."$id" -and
        $lookup.courses[0].visible -eq 1 -and $lookup.warnings.Count -eq 0) "dedicated course $id"
    Assert-Check ((Get-CourseIds $fixture.enrolled) -contains $id) "known enrollment in $id"
    Assert-Check ((Get-CourseIds $fixture.unenrolled) -notcontains $id) "known absence in $id"
    Assert-Check ((Get-CourseIds $fixture.enrolled $limitedToken) -notcontains $id) "permission-filtered result in $id"
    $fields = @{ 'enrolments[0][userid]' = $fixture.unenrolled; 'enrolments[0][courseid]' = $id }
    $enrol = $fields.Clone()
    $enrol['enrolments[0][roleid]'] = $fixture.studentRole
    $enrol['enrolments[0][timestart]'] = 0
    $enrol['enrolments[0][timeend]'] = 0
    $enrol['enrolments[0][suspend]'] = 0
    Assert-Check ((Invoke-Moodle 'enrol_manual_enrol_users' $enrol).Trim() -eq 'null') "enrolment response in $id"
    try {
        Assert-Check ((Get-CourseIds $fixture.unenrolled) -contains $id) "active enrolment after POST in $id"
    } finally {
        Assert-Check ((Invoke-Moodle 'enrol_manual_unenrol_users' $fields).Trim() -eq 'null') "unenrolment response in $id"
    }
    Assert-Check ((Get-CourseIds $fixture.unenrolled) -notcontains $id) "confirmed absence after POST in $id"
    Write-Output "PASS course=$id enrolled=$($fixture.enrolled) unenrolled=$($fixture.unenrolled) restrictedVisibility=filtered mutationResponses=null"
}

$denied = Invoke-Moodle 'core_webservice_get_site_info' @{} | ConvertFrom-Json
Assert-Check ($denied.errorcode -eq 'accessexception') 'service rejects a function outside the allowlist'
Write-Output "PASS five approved REST functions release=$($fixture.release) role=$($fixture.studentRole) caller=$baseUrl"
