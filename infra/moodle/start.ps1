param([string]$SourceRepository)

$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
. (Join-Path $PSScriptRoot 'test-target.ps1')
$target = Get-MoodleTestTarget
$sourceTag = 'v4.5.17'
$sourceCommit = '9bf85a81cca25af2547355ad8950c40118567833'
$runtime = Join-Path $PSScriptRoot $target.Directory
New-Item -ItemType Directory -Path $runtime -Force | Out-Null

$identity = [Security.Principal.WindowsIdentity]::GetCurrent().User
& icacls $runtime /inheritance:r /grant:r "*${identity}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Unable to protect the Moodle runtime directory.' }

function Run-Docker {
    & docker compose --project-name $target.Project -f compose.yaml @args
    if ($LASTEXITCODE -ne 0) { throw "Moodle Compose command failed ($($args[0]))." }
}

$source = Join-Path $runtime 'source'
if (!(Test-Path (Join-Path $source '.git'))) {
    if ($SourceRepository) {
        & git clone --no-local --no-checkout --single-branch $SourceRepository $source
        if ($LASTEXITCODE -ne 0) { throw 'Unable to clone the local Moodle source.' }
        & git -C $source checkout --detach $sourceCommit
    } else {
        & git clone --depth 1 --branch $sourceTag https://github.com/moodle/moodle.git $source
    }
    if ($LASTEXITCODE -ne 0) { throw 'Unable to fetch Moodle source.' }
}
$head = & git -C $source rev-parse HEAD
if ($LASTEXITCODE -ne 0 -or $head -ne $sourceCommit) { throw 'Moodle source does not match the pinned commit.' }
& git -C $source diff --quiet HEAD --
if ($LASTEXITCODE -ne 0) { throw 'The pinned Moodle source has tracked modifications.' }
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'config.php') -Destination (Join-Path $source 'config.php')

$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
try {
    foreach ($file in @('db-admin', 'db-runtime', 'moodle-admin')) {
        $path = Join-Path $runtime $file
        if (!(Test-Path -LiteralPath $path)) {
            $random = [byte[]]::new(32)
            $rng.GetBytes($random)
            [IO.File]::WriteAllText($path, 'Aa1!' + [Convert]::ToBase64String($random))
        }
    }
} finally {
    $rng.Dispose()
}

Run-Docker config --quiet
Run-Docker up -d --wait
Run-Docker exec -T web chown www-data:www-data /var/moodledata
Run-Docker exec -T web chmod 700 /var/moodledata

$installed = Run-Docker exec -T db psql -X -At -U postgres -d moodle -c "SELECT to_regclass('public.mdl_config') IS NOT NULL"
if ($installed -eq 'f') {
    Run-Docker exec -T --user www-data web php /opt/sdu-moodle/bootstrap.php install
} elseif ($installed -ne 't') {
    throw 'Unable to determine whether Moodle is installed.'
}
$rolesActive = Run-Docker exec -T db psql -X -At -U postgres -d moodle -c "SELECT value FROM mdl_config WHERE name = 'rolesactive'"
if ($rolesActive -ne '1') { throw 'The Moodle database has an incomplete installation. Preserve both volumes for inspection.' }
Run-Docker exec -T --user www-data web php /opt/sdu-moodle/bootstrap.php

foreach ($file in @('token', 'limited-token', 'fixture.json')) {
    $value = Run-Docker exec -T --user www-data web cat "/var/moodledata/sdu-$file"
    if (!$value) { throw 'Moodle bootstrap artifact is empty.' }
    [IO.File]::WriteAllText((Join-Path $runtime $file), $value)
}
