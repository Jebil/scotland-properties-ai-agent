<#
.SYNOPSIS
    Creates or restores compressed PostgreSQL backups (pg_dump -Fc / pg_restore)
    for scotland-properties-postgres.
.EXAMPLE
    .\backup-db.ps1
    .\backup-db.ps1 -Keep 14
    .\backup-db.ps1 -Restore backups\scotland_properties_20261225-120000.dump
#>
[CmdletBinding()]
param(
    [string]$ContainerName = "scotland-properties-postgres",
    [string]$Database = "scotland_properties_db",
    [string]$Username = "postgres",
    [string]$OutputDir = "backups",
    [int]$Keep = 10,
    [string]$Restore = ""
)

$ErrorActionPreference = "Stop"

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw "Docker CLI not found in PATH."
}

if (-not [string]::IsNullOrWhiteSpace($Restore)) {
    if (-not (Test-Path $Restore)) {
        throw "Backup file not found: $Restore"
    }
    $resolvedBackup = (Resolve-Path $Restore).Path
    Write-Host "[!] Restoring $resolvedBackup into $ContainerName/$Database..." -ForegroundColor Yellow
    $containerDump = "/tmp/restore.dump"
    & docker cp $resolvedBackup "${ContainerName}:${containerDump}"
    if ($LASTEXITCODE -ne 0) { throw "docker cp failed with exit code $LASTEXITCODE" }
    try {
        & docker exec $ContainerName pg_restore -U $Username -d $Database --clean --if-exists --no-owner $containerDump
        if ($LASTEXITCODE -ne 0) { throw "pg_restore failed with exit code $LASTEXITCODE" }
    } finally {
        & docker exec $ContainerName rm -f $containerDump 1>$null 2>$null
    }
    Write-Host "[OK] Database restore complete." -ForegroundColor Green
    exit 0
}

if (-not (Test-Path $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir | Out-Null
}

$stamp = (Get-Date).ToUniversalTime().ToString("yyyyMMdd-HHmmss")
$outFile = Join-Path $OutputDir "scotland_properties_${stamp}.dump"
$containerDump = "/tmp/backup_${stamp}.dump"

Write-Host "[+] Creating PostgreSQL backup -> $outFile..." -ForegroundColor Cyan
& docker exec $ContainerName pg_dump -U $Username -d $Database -Fc -f $containerDump
if ($LASTEXITCODE -ne 0) { throw "pg_dump failed with exit code $LASTEXITCODE" }
try {
    & docker cp "${ContainerName}:${containerDump}" $outFile
    if ($LASTEXITCODE -ne 0) { throw "docker cp failed with exit code $LASTEXITCODE" }
} finally {
    & docker exec $ContainerName rm -f $containerDump 1>$null 2>$null
}

$sizeMb = [Math]::Round((Get-Item $outFile).Length / 1MB, 2)
Write-Host "[OK] Backup saved ($sizeMb MB): $outFile" -ForegroundColor Green

if ($Keep -gt 0) {
    $old = Get-ChildItem -Path $OutputDir -Filter "scotland_properties_*.dump" |
        Sort-Object LastWriteTimeUtc -Descending |
        Select-Object -Skip $Keep
    foreach ($f in $old) {
        Remove-Item -Path $f.FullName -Force -ErrorAction SilentlyContinue
        Write-Host "  Pruned old backup: $($f.Name)" -ForegroundColor DarkGray
    }
}
