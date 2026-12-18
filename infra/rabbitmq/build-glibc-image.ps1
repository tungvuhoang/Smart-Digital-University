param(
    [Parameter(Mandatory = $true)]
    [string] $OutputDirectory,
    [string] $Builder
)

$ErrorActionPreference = 'Stop'
$output = [IO.Path]::GetFullPath($OutputDirectory)
$packages = Join-Path $output 'packages'
New-Item -ItemType Directory -Path $packages -Force | Out-Null

$snapshot = 'https://snapshot.ubuntu.com/ubuntu/20261217T000000Z/pool/main/g/glibc'
foreach ($package in 'libc6', 'libc-bin', 'libc-gconv-modules-extra') {
    $name = "${package}_2.43-2ubuntu2.8_amd64.deb"
    $destination = Join-Path $packages $name
    if (!(Test-Path -LiteralPath $destination -PathType Leaf)) {
        $download = "$destination.partial"
        Invoke-WebRequest -UseBasicParsing -Uri "$snapshot/$name" -OutFile $download
        Move-Item -LiteralPath $download -Destination $destination
    }
}

# Preserve the glibc-only image for reproducing the earlier Batch D runs.
$pinned = 'localhost/sdu/rabbitmq:4.4.2-management-glibc@sha256:8b6d74f3f3bb59f03f59fa60cb6c2c5360099d64354d231411a702aa173c261f'
$reference, $expectedDigest = $pinned.Split('@')
$archive = Join-Path $output 'rabbitmq-glibc.oci.tar'
$metadata = Join-Path $output 'rabbitmq-glibc.metadata.json'
$dockerfile = Join-Path $PSScriptRoot 'Dockerfile.glibc'

$build = @('buildx', 'build', '--platform', 'linux/amd64', '--network', 'none', '--no-cache',
    '--provenance=false', '--sbom=false', '--file', $dockerfile,
    '--output', "type=oci,name=$reference,dest=$archive,rewrite-timestamp=true", '--metadata-file', $metadata)
if ($Builder) { $build += @('--builder', $Builder) }
& docker @build $packages
if ($LASTEXITCODE) { throw 'RabbitMQ OCI build failed.' }

$digest = (Get-Content -Raw -LiteralPath $metadata | ConvertFrom-Json).'containerimage.digest'
if ($digest -cne $expectedDigest) { throw "RabbitMQ manifest digest $digest does not match $expectedDigest." }
& docker image load --input $archive
if ($LASTEXITCODE) { throw 'Unable to import the pinned RabbitMQ OCI archive.' }
& docker image inspect $pinned --format '{{json .RepoDigests}}'
if ($LASTEXITCODE) { throw 'Docker cannot resolve the imported RabbitMQ manifest by digest.' }
