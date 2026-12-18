param(
    [Parameter(Mandatory = $true)][ValidateSet('Moodle', 'Ryuk', 'RabbitMQ', 'Temurin')][string] $Image,
    [Parameter(Mandatory = $true)][string] $OutputDirectory,
    [string] $Builder
)

$ErrorActionPreference = 'Stop'
$output = [IO.Path]::GetFullPath($OutputDirectory)
$context = Join-Path $output 'context'
New-Item -ItemType Directory -Path $context -Force | Out-Null

function Save-VerifiedFile([string] $Uri, [string] $Destination, [string] $Checksum, [string] $Algorithm = 'SHA256') {
    if (!(Test-Path -LiteralPath $Destination -PathType Leaf)) {
        $download = "$Destination.partial"
        Invoke-WebRequest -UseBasicParsing -Uri $Uri -OutFile $download
        if ((Get-FileHash -LiteralPath $download -Algorithm $Algorithm).Hash -ine $Checksum) {
            throw "Unexpected $Algorithm for $Uri"
        }
        Move-Item -LiteralPath $download -Destination $Destination
    }
    if ((Get-FileHash -LiteralPath $Destination -Algorithm $Algorithm).Hash -ine $Checksum) {
        throw "Unexpected $Algorithm for $Destination"
    }
}

$baseImage = $null
if ($Image -eq 'Moodle') {
    $compose = Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'moodle/compose.yaml')
    $pin = [regex]::Match($compose, '(?m)^\s*image: (localhost/sdu/moodle:[^\s]+)\s*$')
    if (!$pin.Success) { throw 'Missing pinned Moodle runtime image.' }
    $pinned = $pin.Groups[1].Value
    $dockerfile = Join-Path $PSScriptRoot 'moodle/Dockerfile.alpine'
    $packages = Join-Path $context 'packages'
    New-Item -ItemType Directory -Path $packages -Force | Out-Null
    $lock = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'moodle/apk-lock.tsv')
    $checksums = foreach ($line in $lock) {
        if ($line -cnotmatch '^([0-9a-f]{64})\t(https://cdn\.alpinelinux\.org/v3\.25/(?:main|community)/x86_64/([A-Za-z0-9_.+~-]+\.apk))$') {
            throw 'Unexpected Moodle APK lock entry.'
        }
        $hash, $url, $name = $Matches[1], $Matches[2], $Matches[3]
        Save-VerifiedFile $url (Join-Path $packages $name) $hash
        "$hash  $name"
    }
    $apkNames = @(Get-ChildItem -LiteralPath $packages -Filter '*.apk' -File | Select-Object -ExpandProperty Name)
    $expectedNames = @($checksums | ForEach-Object { $_.Substring(66) })
    if (!$expectedNames.Count -or (Compare-Object $expectedNames $apkNames -CaseSensitive)) {
        throw 'The build context APK inventory differs from the lock.'
    }
    [IO.File]::WriteAllText((Join-Path $packages 'SHA256SUMS'), (($checksums -join "`n") + "`n"))
} elseif ($Image -eq 'Ryuk') {
    $prefix = 'TESTCONTAINERS_RYUK_IMAGE='
    $line = @(Get-Content -LiteralPath (Join-Path $PSScriptRoot 'images.lock.env') | Where-Object { $_.StartsWith($prefix) })
    if ($line.Count -ne 1) { throw 'Missing pinned Ryuk image.' }
    $pinned = $line[0].Substring($prefix.Length)
    $dockerfile = Join-Path $PSScriptRoot 'ryuk/Dockerfile.go'
    Save-VerifiedFile 'https://codeload.github.com/testcontainers/moby-ryuk/tar.gz/b3726afd6cc2c36628abcc08e9cabac43f587384' `
        (Join-Path $context 'ryuk-source.tar.gz') '7754e8598010a543c015c5d14b10372e15a5a00c68e5e5b81300c2cde4d2f01d'
} else {
    if ($Image -eq 'RabbitMQ') {
        $prefix = 'RABBITMQ_IMAGE='
        $baseImage = 'rabbitmq:4.4.2-management@sha256:55a4d0c7057da93a9888eaba861745a673c863b6fd161e2bb01f0de4802c1df5'
        $packageLock = 'rabbitmq/ubuntu-patches.tsv'
    } else {
        $prefix = 'JAVA_RUNTIME_IMAGE='
        $baseImage = 'eclipse-temurin:21.0.13.1_2-jre-noble@sha256:db4cf61361c5cea7f09b6bbfecfc909f5be488e00f8fb03a17c4426df1e05a25'
        $packageLock = 'compose/temurin-patches.tsv'
    }
    $line = @(Get-Content -LiteralPath (Join-Path $PSScriptRoot 'images.lock.env') | Where-Object { $_.StartsWith($prefix) })
    if ($line.Count -ne 1) { throw "Missing pinned $Image image." }
    $pinned = $line[0].Substring($prefix.Length)
    $dockerfile = Join-Path $PSScriptRoot 'Dockerfile.ubuntu-patches'
    $packages = Join-Path $context 'packages'
    New-Item -ItemType Directory -Path $packages -Force | Out-Null
    $checksums = foreach ($entry in Get-Content -LiteralPath (Join-Path $PSScriptRoot $packageLock)) {
        if ($entry -cnotmatch '^([0-9a-f]{128})\t(https://snapshot\.ubuntu\.com/ubuntu/20261217T000000Z/pool/main/[A-Za-z0-9_./%+~-]+\.deb)\t([A-Za-z0-9_.+~-]+\.deb)$') {
            throw "Unexpected $Image DEB lock entry."
        }
        $hash, $url, $name = $Matches[1], $Matches[2], $Matches[3]
        Save-VerifiedFile $url (Join-Path $packages $name) $hash 'SHA512'
        "$hash  $name"
    }
    $expectedNames = @($checksums | ForEach-Object { $_.Substring(130) })
    $actualNames = @(Get-ChildItem -LiteralPath $packages -Filter '*.deb' -File | Select-Object -ExpandProperty Name)
    if (!$expectedNames.Count -or (Compare-Object $expectedNames $actualNames -CaseSensitive)) {
        throw "The $Image build context DEB inventory differs from the lock."
    }
    [IO.File]::WriteAllText((Join-Path $packages 'SHA512SUMS'), (($checksums -join "`n") + "`n"))
}

$reference, $expectedDigest = $pinned.Split('@')
if ($expectedDigest -cnotmatch '^sha256:[0-9a-f]{64}$') { throw 'Invalid image digest.' }
$archive = Join-Path $output "$Image.oci.tar"
$metadata = Join-Path $output "$Image.metadata.json"
$build = @('buildx', 'build', '--platform', 'linux/amd64', '--no-cache', '--provenance=false', '--sbom=false',
    '--file', $dockerfile, '--output', "type=oci,name=$reference,dest=$archive,rewrite-timestamp=true",
    '--metadata-file', $metadata)
if ($Image -ne 'Ryuk') { $build += @('--network', 'none') }
if ($baseImage) { $build += @('--build-arg', "BASE_IMAGE=$baseImage") }
if ($Builder) { $build += @('--builder', $Builder) }
& docker @build $context
if ($LASTEXITCODE) { throw "Unable to build $Image." }
$digest = (Get-Content -Raw -LiteralPath $metadata | ConvertFrom-Json).'containerimage.digest'
if ($digest -cne $expectedDigest) { throw "$Image manifest digest $digest differs from $expectedDigest." }
& docker image load --input $archive
if ($LASTEXITCODE) { throw "Unable to import $Image." }
& docker image inspect $pinned --format '{{json .RepoDigests}}'
if ($LASTEXITCODE) { throw "Docker cannot resolve $Image by the pinned digest." }
