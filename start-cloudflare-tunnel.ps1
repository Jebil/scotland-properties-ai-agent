<#
.SYNOPSIS
    Thin wrapper delegating to the shared platform-cloudflared runner at
    C:\Dev\app-platform\infra\start-cloudflare-tunnel.ps1.
#>
[CmdletBinding()]
param(
    [int]$Port = 8080,
    [switch]$Stop,
    [switch]$Status,
    [switch]$UrlOnly,
    [string]$TunnelToken = ""
)

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$PlatformDir = $null
if (-not [string]::IsNullOrWhiteSpace($env:APP_PLATFORM_DIR) -and (Test-Path $env:APP_PLATFORM_DIR)) {
    $PlatformDir = $env:APP_PLATFORM_DIR
} else {
    $SiblingPlatform = Join-Path (Split-Path -Parent $ScriptDir) "app-platform"
    if (Test-Path $SiblingPlatform) {
        $PlatformDir = $SiblingPlatform
    } else {
        $PlatformDir = "C:\Dev\app-platform"
    }
}
$SharedScript = Join-Path $PlatformDir "infra\start-cloudflare-tunnel.ps1"
$AppPropsPath = Join-Path $ScriptDir "cloudflare-tunnel.local.properties"

if (-not (Test-Path $SharedScript)) {
    Write-Host "[X] Missing shared tunnel script at $SharedScript" -ForegroundColor Red
    exit 1
}

& $SharedScript -Port $Port -Stop:$Stop -Status:$Status -UrlOnly:$UrlOnly -TunnelToken $TunnelToken -PropsFile $AppPropsPath
exit $LASTEXITCODE
