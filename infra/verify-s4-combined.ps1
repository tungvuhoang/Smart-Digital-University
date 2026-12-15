[CmdletBinding()]
param([switch]$PrepareOnly, [switch]$FrontendOnly, [switch]$S5BatchA)

$ErrorActionPreference = 'Stop'
$repository = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
. (Join-Path $PSScriptRoot 'moodle/test-target.ps1')
$moodleTarget = Get-MoodleTestTarget
$isolatedMoodle = $moodleTarget.Project -ne 'sdu-s3-moodle'
if ($S5BatchA.IsPresent -ne $isolatedMoodle) {
    throw 'Select the Moodle target matching the checkpoint scope.'
}
$runId = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssfffZ') + "-$PID"
$batchDirectory = if ($S5BatchA) { 'logs/s5-batch-a' } else { 'logs/s4-batch-4' }
$evidence = Join-Path $repository "$batchDirectory/$runId"
$snapshot = Join-Path $evidence 'verify-src'
$rootLog = Join-Path $evidence 'root-verify.log'
$runtimeLog = Join-Path $evidence 'root-environment.log'
$moodleCompose = Join-Path $repository 'infra/moodle/compose.yaml'
$fixture = Join-Path $repository "infra/moodle/$($moodleTarget.Directory)"
$moodle = @("$($moodleTarget.Project)-db-1", "$($moodleTarget.Project)-web-1")
$expectedHead = if ($S5BatchA) { 'b63fffd2d50f2b0ad988da3ed7754504384f8b82' } else { '9a0081f3ed3634737adca4acdd9390b5e361c882' }
$previousMavenUserHome = $env:MAVEN_USER_HOME
$modules = @('apps/gateway','services/student','services/catalog','services/enrollment','services/billing',
    'services/analytics','integrations/camel-esb','external/legacy-accounting-soap','tests/infrastructure')
$mavenExit = $null
$result = 1
$restoreMoodle = $false
$initialVolumes = $null
$initialMoodleState = $null
if ($PrepareOnly -and $FrontendOnly) { throw 'PrepareOnly and FrontendOnly are mutually exclusive' }

function Assert-Native([string]$operation, [int]$code) {
    if ($code -ne 0) { throw "$operation exited with code $code" }
}

function Get-MoodleVolumes {
    foreach ($name in $moodle) {
        $mounts = docker inspect --format '{{json .Mounts}}' $name
        Assert-Native "Inspect $name" $LASTEXITCODE
        foreach ($mount in (ConvertFrom-Json -InputObject $mounts)) {
            if ($mount.Type -eq 'volume') { "$name $($mount.Name)" }
        }
    }
}

function Get-MoodleRunningState {
    docker inspect --format '{{.Name}} {{.State.Running}}' @moodle
    Assert-Native 'Inspect Moodle original running state' $LASTEXITCODE
}

function Record-Environment([string]$stage) {
    Add-Content -LiteralPath $runtimeLog -Value "$([DateTimeOffset]::UtcNow.ToString('o')) $stage"
    docker ps -a --format '{{.Names}} {{.Status}}' | Add-Content -LiteralPath $runtimeLog
    Assert-Native 'List container state' $LASTEXITCODE
    Get-MoodleVolumes | Add-Content -LiteralPath $runtimeLog
}

function Start-Moodle {
    docker compose --project-name $moodleTarget.Project -f $moodleCompose start --wait --wait-timeout 90
    Assert-Native 'Start existing Moodle containers' $LASTEXITCODE
}

function Test-Moodle {
    & (Join-Path $repository 'infra/moodle/verify.ps1') | ForEach-Object {
        Add-Content -LiteralPath $runtimeLog -Value $_
        Write-Output $_
    }
}

function Get-SourceFiles {
    $files = @(git -c core.quotepath=false ls-files --cached --others --exclude-standard | Sort-Object -Unique)
    Assert-Native 'List working-tree source files' $LASTEXITCODE
    if ($files.Count -eq 0) { throw 'Empty source inventory' }
    $files
}

function Write-SourceEquivalence([string[]]$files, [switch]$Copy, [string]$report) {
    $rows = foreach ($relative in $files) {
        $source = Join-Path $repository $relative
        $destination = Join-Path $snapshot $relative
        if (!(Test-Path -LiteralPath $source -PathType Leaf)) { throw "Missing source file $relative" }
        if ($Copy) {
            New-Item -ItemType Directory -Force -Path (Split-Path -Parent $destination) | Out-Null
            Copy-Item -LiteralPath $source -Destination $destination
        }
        $sourceHash = (Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash
        $snapshotHash = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash
        if ($sourceHash -ne $snapshotHash) { throw "Source changed or snapshot differs for $relative" }
        [pscustomobject]@{ Path = $relative; SourceSHA256 = $sourceHash; SnapshotSHA256 = $snapshotHash }
    }
    $rows | Export-Csv -LiteralPath $report -NoTypeInformation -Encoding UTF8
}

function Write-VerificationSummary {
    $xml = [xml]'<verification />'
    $xml.DocumentElement.SetAttribute('exit', [string]$mavenExit)
    $totals = @{ tests=0; failures=0; errors=0; skipped=0 }
    foreach ($module in $modules) {
        foreach ($phase in @('surefire','failsafe')) {
            $reports = Join-Path $snapshot "$module/target/$phase-reports"
            if (!(Test-Path -LiteralPath $reports)) { continue }
            foreach ($report in Get-ChildItem -LiteralPath $reports -Filter 'TEST-*.xml' -File) {
                $source = ([xml][IO.File]::ReadAllText($report.FullName)).DocumentElement
                if ($source.LocalName -ne 'testsuite') { throw "Invalid test report $($report.Name)" }
                $suite = $xml.CreateElement('suite')
                $suite.SetAttribute('module', $module)
                $suite.SetAttribute('phase', $phase)
                $suite.SetAttribute('name', $source.GetAttribute('name'))
                foreach ($key in @('tests','failures','errors','skipped')) {
                    $count = [int]::Parse($source.GetAttribute($key))
                    $suite.SetAttribute($key, [string]$count)
                    $totals[$key] += $count
                }
                [void]$xml.DocumentElement.AppendChild($suite)
            }
        }
    }
    foreach ($key in $totals.Keys) { $xml.DocumentElement.SetAttribute($key, [string]$totals[$key]) }
    $xml.Save((Join-Path $evidence 'root-verify.summary.xml'))
    if ($mavenExit -eq 0) {
        $unexpected = @($xml.DocumentElement.ChildNodes | Where-Object {
            [int]$_.GetAttribute('tests') -le 0 -or [int]$_.GetAttribute('failures') -ne 0 -or
            [int]$_.GetAttribute('errors') -ne 0 -or [int]$_.GetAttribute('skipped') -ne 0
        })
        if ($totals.tests -le 0 -or $unexpected.Count) { throw 'Root XML contains missing or unsuccessful tests' }
        foreach ($required in @('S0GateTest','S1GateTest','S2GateTest','S3GateTest','CoreAcceptanceIT',
                'MoodleRuntimeAcceptance','MoodleReconciliationRuntimeAcceptance','AccountingAdapterIT',
                'AnalyticsSchemaIT','AnalyticsInboxIT','AcademicProjectionIT',
                'CohortEvaluationIT','SnapshotProgressIT','OverduePaymentIT','IntegrationProjectionIT',
                'DatabaseIsolationIT','FoundationSmokeIT','RabbitTopologyIT','EventContractTest',
                'OpenApiContractTest','ConstitutionMirrorTest','AnalyticsApiIT','AnalyticsGatewayIT',
                'AnalyticsOperationsIT','AnalyticsQuorumObserverIT','AnalyticsArchiveRecoveryIT',
                'WebFoundationBrowserIT','WebStudentBrowserIT','WebAcademicBrowserIT',
                'WebFinanceBrowserIT','WebSystemBrowserIT','WebAnalyticsBrowserIT')) {
            $suite = $xml.SelectSingleNode("/verification/suite[@name='vn.sdu.infrastructure.$required']")
            if (!$suite) { throw "Missing root report $required" }
        }
        foreach ($required in @('AcademicRuleTest','OverduePaymentRuleTest','IntegrationFailureRuleTest')) {
            $suite = $xml.SelectSingleNode("/verification/suite[@module='services/analytics' and @phase='surefire' and @name='vn.sdu.analytics.domain.$required']")
            if (!$suite) { throw "Missing Analytics unit report $required" }
        }
        foreach ($required in @('vn.sdu.analytics.adapters.http.QuorumDepthObserverTest',
                'vn.sdu.analytics.application.DashboardFreshnessTest')) {
            $suite = $xml.SelectSingleNode("/verification/suite[@module='services/analytics' and @phase='surefire' and @name='$required']")
            if (!$suite) { throw "Missing Analytics unit report $required" }
        }
    }
}

function Assert-ExecutableJar([string]$module, [string]$artifact, [string]$startClass) {
    $target = Join-Path $snapshot "$module/target"
    $classes = Join-Path $target 'classes'
    $jar = Join-Path $target "$artifact-0.1.0-SNAPSHOT.jar"
    $archive = [IO.Compression.ZipFile]::OpenRead($jar)
    $hasher = [Security.Cryptography.SHA256]::Create()
    try {
        $manifest = $archive.GetEntry('META-INF/MANIFEST.MF')
        if (!$manifest) { throw "Missing JAR manifest in $module" }
        $reader = New-Object IO.StreamReader($manifest.Open())
        try { $manifestText = $reader.ReadToEnd() } finally { $reader.Dispose() }
        if (!$archive.GetEntry('org/springframework/boot/loader/launch/JarLauncher.class') -or
            !$manifestText.Contains("Start-Class: $startClass") -or
            !$archive.GetEntry("BOOT-INF/classes/$($startClass.Replace('.','/')).class")) {
            throw "Invalid executable Spring Boot layout in $module"
        }
        $files = @(Get-ChildItem -LiteralPath $classes -File -Recurse)
        $packaged = @($archive.Entries | Where-Object { $_.Name -and $_.FullName.StartsWith('BOOT-INF/classes/') })
        $libraries = @($archive.Entries | Where-Object { $_.FullName -like 'BOOT-INF/lib/*.jar' })
        if ($files.Count -eq 0 -or $files.Count -ne $packaged.Count -or $libraries.Count -eq 0) {
            throw "Invalid executable class or dependency inventory in $module"
        }
        foreach ($file in $files) {
            $relative = $file.FullName.Substring($classes.Length + 1).Replace('\', '/')
            $entry = $archive.GetEntry("BOOT-INF/classes/$relative")
            if (!$entry) { throw "Missing $relative in $module" }
            $stream = $entry.Open()
            try { $actual = [BitConverter]::ToString($hasher.ComputeHash($stream)).Replace('-', '') }
            finally { $stream.Dispose() }
            if ($actual -ne (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash) {
                throw "Packaged bytes differ for $module/$relative"
            }
        }
        "$module $($files.Count) classes/resources match SHA-256. JAR $((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash)" |
            Add-Content -LiteralPath (Join-Path $evidence 'root-jar-integrity.log')
    } finally {
        $hasher.Dispose()
        $archive.Dispose()
    }
}

function Test-ExecutableJars {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $jars = @(
        @{ module = 'apps/gateway'; artifact = 'gateway'; startClass = 'vn.sdu.gateway.GatewayApplication' },
        @{ module = 'services/student'; artifact = 'student-service'; startClass = 'vn.sdu.student.StudentApplication' },
        @{ module = 'services/catalog'; artifact = 'catalog-service'; startClass = 'vn.sdu.catalog.CatalogApplication' },
        @{ module = 'services/enrollment'; artifact = 'enrollment-service'; startClass = 'vn.sdu.enrollment.EnrollmentApplication' },
        @{ module = 'services/billing'; artifact = 'billing-service'; startClass = 'vn.sdu.billing.BillingApplication' },
        @{ module = 'services/analytics'; artifact = 'analytics-service'; startClass = 'vn.sdu.analytics.AnalyticsApplication' },
        @{ module = 'integrations/camel-esb'; artifact = 'camel-esb'; startClass = 'vn.sdu.integration.IntegrationApplication' },
        @{ module = 'external/legacy-accounting-soap'; artifact = 'legacy-accounting-soap'; startClass = 'vn.sdu.accounting.AccountingApplication' }
    )
    $errors = foreach ($jar in $jars) {
        try { Assert-ExecutableJar @jar }
        catch { "$($jar.module) $($_.Exception.Message)" }
    }
    if ($errors) {
        $errors | Add-Content -LiteralPath (Join-Path $evidence 'root-jar-integrity.log')
        throw 'Executable JAR integrity check failed'
    }
}

function Assert-FrontendReports {
    foreach ($item in @(
            @('s4-batch-4/targeted/t083-browser/playwright.xml', 3),
            @('s4-batch-4/targeted/t084-browser/playwright.xml', 2),
            @('s4-batch-5/targeted/t085-browser/playwright.xml', 1),
            @('s4-batch-5/targeted/t086-browser/playwright.xml', 1),
            @('s4-batch-6/t087-browser/playwright.xml', 2),
            @('s4-batch-6/t088-browser/analytics-fresh.spec.ts.xml', 4),
            @('s4-batch-6/t088-browser/analytics-stale.spec.ts.xml', 1),
            @('s4-batch-6/t088-browser/analytics-finance.spec.ts.xml', 1))) {
        $path = Join-Path $snapshot "logs/$($item[0])"
        if (!(Test-Path -LiteralPath $path -PathType Leaf)) { throw "Missing Playwright report $path" }
        $report = ([xml][IO.File]::ReadAllText($path)).DocumentElement
        if ($report.LocalName -ne 'testsuites' -or [int]$report.GetAttribute('tests') -ne $item[1] -or
            [int]$report.GetAttribute('failures') -ne 0 -or [int]$report.GetAttribute('errors') -ne 0 -or
            [int]$report.GetAttribute('skipped') -ne 0) { throw "Unsuccessful Playwright report $path" }
        if ($item[0] -like 's4-batch-4/*') {
            $screenshots = @(Get-ChildItem -LiteralPath (Split-Path -Parent $path) -Filter '*.png' -File)
            if ($screenshots.Count -lt 2) { throw "Missing Playwright screenshots for $($item[0])" }
        }
        $name = ($item[0] -replace '[\\/]', '-')
        Copy-Item -LiteralPath $path -Destination (Join-Path $evidence $name)
    }
}

New-Item -ItemType Directory -Path $evidence -Force | Out-Null
Write-Host "Verification evidence: $evidence"
Push-Location -LiteralPath $repository
try {
    foreach ($tool in @('git','docker','java','cmd.exe','powershell.exe','node','npm.cmd')) { Get-Command $tool -ErrorAction Stop | Out-Null }
    $head = git rev-parse HEAD
    Assert-Native 'Read Git HEAD' $LASTEXITCODE
    if ($head -ne $expectedHead) { throw "Checkpoint expected HEAD $expectedHead but found $head" }
    $jdk = cmd.exe /d /c 'java -version 2>&1'
    Assert-Native 'Java version' $LASTEXITCODE
    $jdk | Add-Content -LiteralPath $runtimeLog
    if (($jdk -join ' ') -notmatch 'version "21[."]') { throw 'JDK 21 is required' }
    $nodeVersion = (& node --version).TrimStart('v')
    Assert-Native 'Node version' $LASTEXITCODE
    $npmVersion = (& npm.cmd --version).Trim()
    Assert-Native 'npm version' $LASTEXITCODE
    if ($nodeVersion -ne '22.23.5' -or $npmVersion -ne '10.9.9') {
        throw "Expected Node 22.23.5/npm 10.9.9; found $nodeVersion/$npmVersion"
    }
    Add-Content -LiteralPath $runtimeLog -Value "Node=$nodeVersion npm=$npmVersion"
    docker version --format 'Docker {{.Server.Version}} ({{.Server.Os}})' | Add-Content -LiteralPath $runtimeLog
    Assert-Native 'Docker Engine' $LASTEXITCODE
    docker compose version | Add-Content -LiteralPath $runtimeLog
    Assert-Native 'Docker Compose' $LASTEXITCODE
    docker info --format 'Docker OS={{.OSType}} CPUs={{.NCPU}} RAM={{.MemTotal}}' | Add-Content -LiteralPath $runtimeLog
    Assert-Native 'Docker runtime resources' $LASTEXITCODE
    try {
        Get-CimInstance -ClassName Win32_Processor | ForEach-Object {
            "Host CPU=$($_.Name) cores=$($_.NumberOfCores) logical=$($_.NumberOfLogicalProcessors)"
        } | Add-Content -LiteralPath $runtimeLog
        "Host RAM=$((Get-CimInstance -ClassName Win32_ComputerSystem).TotalPhysicalMemory)" |
            Add-Content -LiteralPath $runtimeLog
    } catch {
        Add-Content -LiteralPath $runtimeLog -Value "Host WMI metadata unavailable: $($_.Exception.Message)"
    }
    foreach ($required in @('fixture.json','token','limited-token','source/version.php','db-admin','db-runtime','moodle-admin')) {
        if (!(Test-Path -LiteralPath (Join-Path $fixture $required) -PathType Leaf)) { throw "Missing Moodle fixture file $required" }
    }
    $initialVolumes = @(Get-MoodleVolumes)
    if ($initialVolumes.Count -ne 2) { throw 'Expected both existing Moodle persistent volumes' }
    if ($S5BatchA -and (Compare-Object $initialVolumes @(
        "$($moodleTarget.Project)-db-1 $($moodleTarget.Project)_db",
        "$($moodleTarget.Project)-web-1 $($moodleTarget.Project)_data"
    ))) { throw 'Moodle containers do not own the isolated S5 volumes' }
    $initialMoodleState = @(Get-MoodleRunningState)
    $restoreMoodle = $true
    Record-Environment 'Before root checkpoint'
    docker compose --project-name $moodleTarget.Project -f $moodleCompose config --quiet
    Assert-Native 'Validate Moodle Compose' $LASTEXITCODE
    Start-Moodle
    Test-Moodle
    Record-Environment 'Moodle ready before verification'

    Set-Content -LiteralPath (Join-Path $evidence 'source-baseline.txt') -Value @($head, $repository, $snapshot)
    $files = @(Get-SourceFiles)
    foreach ($required in @('apps/web/package.json','apps/web/package-lock.json','apps/web/.npmrc',
            'apps/web/vite.config.ts','apps/web/playwright.config.ts','apps/web/tsconfig.json',
            'apps/web/src/main.tsx','apps/web/src/foundation.test.ts',
            'apps/web/src/student/StudentPage.tsx','apps/web/src/student/model.test.ts','apps/web/browser/foundation.spec.ts',
            'apps/web/browser/student.spec.ts','apps/web/browser/academic.spec.ts','apps/web/browser/finance.spec.ts',
            'apps/web/browser/system.spec.ts','apps/web/browser/analytics-fresh.spec.ts',
            'apps/web/browser/analytics-stale.spec.ts','apps/web/browser/analytics-finance.spec.ts',
            'infra/verify-s4-frontend-unit-report.ps1','infra/verify-s4-combined.ps1',
            'tests/infrastructure/pom.xml',
            'tests/infrastructure/src/test/java/vn/sdu/infrastructure/WebFoundationBrowserIT.java',
            'tests/infrastructure/src/test/java/vn/sdu/infrastructure/WebStudentBrowserIT.java',
            'tests/infrastructure/src/test/java/vn/sdu/infrastructure/WebAcademicBrowserIT.java',
            'tests/infrastructure/src/test/java/vn/sdu/infrastructure/WebFinanceBrowserIT.java',
            'tests/infrastructure/src/test/java/vn/sdu/infrastructure/WebSystemBrowserIT.java',
            'tests/infrastructure/src/test/java/vn/sdu/infrastructure/WebAnalyticsBrowserIT.java')) {
        if ($files -cnotcontains $required) { throw "Integrity manifest missing $required" }
    }
    if (!@($files | Where-Object { $_ -like 'apps/web/src/*' }).Count) { throw 'Integrity manifest has no frontend source' }
    $manifest = Join-Path $evidence 'source-manifest.csv'
    Write-SourceEquivalence $files -Copy -Report $manifest
    New-Item -ItemType Junction -Path (Join-Path $snapshot "infra/moodle/$($moodleTarget.Directory)") -Target $fixture | Out-Null

    $env:MAVEN_USER_HOME = 'D:/DevTools/Maven'
    $wrapper = cmd.exe /d /c '.\mvnw.cmd -B -ntp --version 2>&1'
    Assert-Native 'Check Maven Wrapper runtime' $LASTEXITCODE
    $wrapper | Add-Content -LiteralPath $runtimeLog
    if (($wrapper -join ' ') -notmatch 'Java version: 21[.,]') { throw 'Maven Wrapper must use JDK 21' }
    if (!$PrepareOnly) {
        Push-Location -LiteralPath (Join-Path $snapshot 'apps/web')
        try {
            cmd.exe /d /c ('npm.cmd ci > "' + (Join-Path $evidence 'frontend-install.log') + '" 2>&1')
            Assert-Native 'Frontend npm ci' $LASTEXITCODE
            $unitReport = Join-Path $evidence 'frontend-unit.json'
            cmd.exe /d /c ('npm.cmd test -- --reporter=json --outputFile="' + $unitReport +
                '" > "' + (Join-Path $evidence 'frontend-unit.log') + '" 2>&1')
            Assert-Native 'Frontend npm test' $LASTEXITCODE
            $unitSummary = powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $snapshot 'infra/verify-s4-frontend-unit-report.ps1') -Report $unitReport
            Assert-Native 'Validate Vitest JSON report' $LASTEXITCODE
            $unitSummary | Set-Content -LiteralPath (Join-Path $evidence 'frontend-unit.summary.txt')
            cmd.exe /d /c ('npm.cmd run build > "' + (Join-Path $evidence 'frontend-build.log') + '" 2>&1')
            Assert-Native 'Frontend npm run build' $LASTEXITCODE
            if (!(Test-Path -LiteralPath 'dist/index.html' -PathType Leaf)) { throw 'Frontend build output missing' }
        } finally { Pop-Location }
    }
    if (!$PrepareOnly -and !$FrontendOnly) {
        Push-Location -LiteralPath $snapshot
        $previousCoreIsolation = $env:SDU_CORE_BENCHMARK_ISOLATE_MOODLE
        try {
            $env:SDU_CORE_BENCHMARK_ISOLATE_MOODLE = 'true'
            Set-Content -LiteralPath (Join-Path $evidence 'root-verify.started.txt') -Value ([DateTimeOffset]::UtcNow.ToString('o'))
            cmd.exe /d /c ('.\mvnw.cmd -B -ntp -Dmaven.repo.local=D:/DevTools/Maven/repository clean verify > "' + $rootLog + '" 2>&1')
            $mavenExit = $LASTEXITCODE
            Set-Content -LiteralPath (Join-Path $evidence 'root-verify.exit.txt') -Value $mavenExit
        } finally {
            $env:SDU_CORE_BENCHMARK_ISOLATE_MOODLE = $previousCoreIsolation
            Pop-Location
        }
        $performanceLog = Join-Path $evidence 'root-performance.log'
        Set-Content -LiteralPath $performanceLog -Value 'Root performance and fault evidence' -Encoding utf8
        Select-String -LiteralPath $rootLog -Pattern 'CoreAcceptanceIT (mode=|PostgreSQL|k6 exit=|isolation)|AT-113 |AT-17/114 fault=|AT-18/19/158 fault=|S3 fault=' |
            ForEach-Object Line | Add-Content -LiteralPath $performanceLog
        Select-String -LiteralPath $rootLog -SimpleMatch 'S3 Compose runtime resource snapshot' -Context 0,9 |
            ForEach-Object { $_.Line; $_.Context.PostContext } | Add-Content -LiteralPath $performanceLog
        Write-VerificationSummary
        if ($mavenExit -eq 0) { Assert-FrontendReports }
    }
    if (Compare-Object $files @(Get-SourceFiles) -CaseSensitive) { throw 'Source inventory changed during verification' }
    $headAfter = git rev-parse HEAD
    Assert-Native 'Read Git HEAD after checkpoint' $LASTEXITCODE
    if ($headAfter -ne $head) { throw 'Git HEAD changed during verification' }
    $finalManifest = Join-Path $evidence 'source-equivalence-final.csv'
    Write-SourceEquivalence $files -Report $finalManifest
    if ((Get-FileHash -LiteralPath $manifest).Hash -ne (Get-FileHash -LiteralPath $finalManifest).Hash) {
        throw 'Source bytes changed during verification'
    }
    if (!$PrepareOnly -and !$FrontendOnly) {
        Test-ExecutableJars
        Assert-Native 'Root clean verify' $mavenExit
    }
    $result = 0
} catch {
    $_ | Out-String | Add-Content -LiteralPath (Join-Path $evidence 'checkpoint-errors.log')
    [Console]::Error.WriteLine($_.Exception.Message)
} finally {
    if ($restoreMoodle) {
        try {
            try {
                Start-Moodle
                if (!$PrepareOnly) { Test-Moodle }
                docker stats --no-stream --format '{{.Name}} CPU={{.CPUPerc}} Memory={{.MemUsage}}' @moodle |
                    Add-Content -LiteralPath $runtimeLog
                Assert-Native 'Collect Moodle runtime resources' $LASTEXITCODE
            } finally {
                $initiallyStopped = @($initialMoodleState | Where-Object { $_ -match ' false$' } |
                    ForEach-Object { ($_.Split(' ')[0]).TrimStart('/') })
                if ($initiallyStopped.Count) {
                    docker stop @initiallyStopped | Out-Null
                    Assert-Native 'Restore initially stopped Moodle containers' $LASTEXITCODE
                }
            }
            Record-Environment 'After checkpoint and Moodle restoration'
            if (Compare-Object $initialVolumes @(Get-MoodleVolumes) -CaseSensitive) { throw 'Moodle volumes changed' }
            if (Compare-Object $initialMoodleState @(Get-MoodleRunningState) -CaseSensitive) {
                throw 'Moodle running state did not match the original state'
            }
        } catch {
            $result = 1
            $_ | Out-String | Add-Content -LiteralPath (Join-Path $evidence 'checkpoint-errors.log')
            [Console]::Error.WriteLine($_.Exception.Message)
        }
    }
    if ($null -eq $mavenExit) {
        Set-Content -LiteralPath (Join-Path $evidence 'root-verify.exit.txt') -Value 'NOT_RUN'
    }
    Set-Content -LiteralPath (Join-Path $evidence 'checkpoint.exit.txt') -Value $result
    $env:MAVEN_USER_HOME = $previousMavenUserHome
    Pop-Location
}
if (Test-Path -LiteralPath $rootLog) { Get-Content -LiteralPath $rootLog -Tail 25 }
exit $result
