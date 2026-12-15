param(
    [Parameter(Mandatory = $true)][string]$EvidenceDirectory,
    [string]$SourceRepository
)

$ErrorActionPreference = 'Stop'
$moodle = Join-Path $PSScriptRoot 'moodle'
. (Join-Path $moodle 'test-target.ps1')
$target = Get-MoodleTestTarget
if ($target.Project -eq 'sdu-s3-moodle') {
    throw 'Batch A requires a separate S5 Moodle target.'
}
$compose = Join-Path $moodle 'compose.yaml'
$runtime = Join-Path $moodle $target.Directory
$evidenceDirectory = [IO.Path]::GetFullPath($EvidenceDirectory)
New-Item -ItemType Directory -Path $evidenceDirectory -Force | Out-Null
$evidence = Join-Path $evidenceDirectory 't090-moodle-lab.log'

function Invoke-Docker {
    & docker @args
    if ($LASTEXITCODE -ne 0) { throw "Docker command failed ($($args[0]), exit $LASTEXITCODE)." }
}

function Invoke-MoodleCompose {
    Invoke-Docker compose --project-name $target.Project -f $compose @args
}

function Get-ProtectedState {
    $containers = @(Invoke-Docker ps -a --filter 'label=com.docker.compose.project=sdu-s3-moodle' --format '{{.ID}}')
    $volumes = @(Invoke-Docker volume ls --filter 'label=com.docker.compose.project=sdu-s3-moodle' --format '{{.Name}}')
    $state = if ($containers.Count) {
        foreach ($container in (Invoke-Docker inspect @containers | ConvertFrom-Json)) {
            $mounts = @($container.Mounts | Where-Object Type -eq 'volume').Name -join ','
            "$($container.Id) $($container.State.Status) $($container.State.StartedAt) $mounts"
        }
    }
    @($state) + @($volumes | Sort-Object)
}

$protectedBefore = @(Get-ProtectedState)
$protectedBefore | Set-Content -LiteralPath $evidence
$config = Invoke-MoodleCompose config --format json | ConvertFrom-Json
$webPort = @($config.services.web.ports)
if ($config.name -cne $target.Project -or $config.services.db.ports -or $webPort.Count -ne 1 -or
    $webPort[0].host_ip -ne '127.0.0.1' -or $webPort[0].published -ne $target.Port -or
    !$config.networks.database.internal -or $config.networks.database.name -ne "$($target.Project)_database" -or
    $config.networks.frontend.name -ne "$($target.Project)_frontend") {
    throw 'Rendered Moodle services or network are outside the S5 target.'
}
foreach ($name in @('db', 'data')) {
    $volume = $config.volumes.$name
    if ($volume.external -or $volume.name -cne "$($target.Project)_$name") {
        throw 'Rendered Moodle storage is outside the S5 target.'
    }
}
foreach ($name in @('db_admin', 'db_runtime', 'moodle_admin')) {
    $file = $config.secrets.$name.file
    if ([IO.Path]::GetDirectoryName($file) -ne $runtime) {
        throw 'Rendered Moodle secrets are outside the S5 runtime directory.'
    }
}
$sourceMount = @($config.services.web.volumes | Where-Object target -eq '/var/www/html')
if ($sourceMount.Count -ne 1 -or !$sourceMount[0].read_only -or
    $sourceMount[0].source -ne (Join-Path $runtime 'source')) {
    throw 'Rendered Moodle source mount is outside the isolated runtime checkout.'
}
$existing = @(Invoke-MoodleCompose ps --all --quiet)
$existingVolumes = @(Invoke-Docker volume ls --format '{{.Name}}' | Where-Object { $_ -in @($config.volumes.db.name, $config.volumes.data.name) })
$existingNetworks = @(Invoke-Docker network ls --format '{{.Name}}' | Where-Object {
    $_ -in @($config.networks.database.name, $config.networks.frontend.name)
})
if ($existing.Count -or $existingVolumes.Count -or $existingNetworks.Count -or (Test-Path -LiteralPath $runtime)) {
    throw 'Choose a fresh S5 project. Existing resources require inspection before reuse.'
}
$listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, $target.Port)
try { $listener.Start() } finally { $listener.Stop() }
$engine = Invoke-Docker info --format '{{.OSType}} {{.NCPU}} {{.MemTotal}}'
if ($engine -notmatch '^linux [1-9][0-9]* [1-9][0-9]*$') {
    throw 'Expected a Linux Docker engine with reported CPU and memory resources.'
}
"Docker OS/CPU/RAM bytes: $engine" | Add-Content -LiteralPath $evidence
"Compose $($target.Project), loopback port $($target.Port), networks $($config.networks.database.name)/$($config.networks.frontend.name), volumes $($config.volumes.db.name)/$($config.volumes.data.name)" |
    Add-Content -LiteralPath $evidence

Push-Location $moodle
try {
    $bootstrapArgs = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', ('"{0}"' -f (Join-Path $moodle 'start.ps1')))
    if ($SourceRepository) { $bootstrapArgs += @('-SourceRepository', ('"{0}"' -f (Resolve-Path -LiteralPath $SourceRepository).Path)) }
    $bootstrap = Start-Process powershell.exe -ArgumentList $bootstrapArgs -PassThru -Wait -WindowStyle Hidden `
        -RedirectStandardOutput (Join-Path $evidenceDirectory 't090-moodle-bootstrap.log') `
        -RedirectStandardError (Join-Path $evidenceDirectory 't090-moodle-bootstrap.stderr.log')
    if ($bootstrap.ExitCode -ne 0) { throw "Moodle bootstrap exit $($bootstrap.ExitCode)." }
    foreach ($service in @('db', 'web')) {
        $id = Invoke-MoodleCompose ps --quiet $service
        $container = (Invoke-Docker inspect $id | ConvertFrom-Json)[0]
        $volume = if ($service -eq 'db') { $config.volumes.db.name } else { $config.volumes.data.name }
        $mounts = @($container.Mounts | Where-Object Type -eq 'volume')
        if ($container.Config.Labels.'com.docker.compose.project' -ne $target.Project -or
            $mounts.Count -ne 1 -or $mounts[0].Name -cne $volume) {
            throw "Unexpected project or volume on Moodle $service."
        }
        "$service $id volume=$volume" | Add-Content -LiteralPath $evidence
    }
    & (Join-Path $moodle 'verify.ps1') | Add-Content -LiteralPath $evidence
    $fixture = Get-FileHash -LiteralPath (Join-Path $runtime 'fixture.json') -Algorithm SHA256
    Invoke-MoodleCompose stop web | Out-Null
    Invoke-MoodleCompose restart db | Out-Null
    Invoke-MoodleCompose start --wait --wait-timeout 90 | Out-Null
    if ((Get-FileHash -LiteralPath $fixture.Path -Algorithm SHA256).Hash -ne $fixture.Hash) {
        throw 'Moodle fixture reference changed across restart.'
    }
    & (Join-Path $moodle 'verify.ps1') | Add-Content -LiteralPath $evidence
    'Verified real course visibility and enrolment operations after restart of the isolated fixture.' |
        Add-Content -LiteralPath $evidence
} finally {
    Pop-Location
    $protectedAfter = @(Get-ProtectedState)
    if (Compare-Object $protectedBefore $protectedAfter) {
        throw 'Protected S3 project state changed during S5 lab setup.'
    }
    'Protected S3 containers and volume inventory match before and after setup.' | Add-Content -LiteralPath $evidence
}
