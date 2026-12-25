<#
.SYNOPSIS
    Launcher script for Scotland Properties via C:\Dev\app-platform\infra\launcher-common.ps1.
.DESCRIPTION
    Compatible with Windows PowerShell 5.1 and PowerShell 7+.
#>

[CmdletBinding()]
param(
    [switch]$NoBrowser,
    [switch]$SkipPrereqCheck,
    [switch]$SkipLlamaStart,
    [switch]$Clean,
    [switch]$PublicTunnel
)

$AppDir = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not (Test-Path (Join-Path $AppDir "pom.xml"))) {
    $AppDir = "C:\Dev\scotland-properties-ai-agent"
}

$PlatformDir = $null
if (-not [string]::IsNullOrWhiteSpace($env:APP_PLATFORM_DIR) -and (Test-Path $env:APP_PLATFORM_DIR)) {
    $PlatformDir = $env:APP_PLATFORM_DIR
} else {
    $SiblingPlatform = Join-Path (Split-Path -Parent $AppDir) "app-platform"
    if (Test-Path $SiblingPlatform) {
        $PlatformDir = $SiblingPlatform
    } else {
        $PlatformDir = "C:\Dev\app-platform"
    }
}

$CommonLauncher = Join-Path $PlatformDir "infra\launcher-common.ps1"
if (-not (Test-Path $CommonLauncher)) {
    Write-Host "[X] Missing shared launcher at $CommonLauncher" -ForegroundColor Red
    Read-Host "Press Enter to exit..."
    exit 1
}
. $CommonLauncher

function Read-TunnelPropertiesFile {
    param([string]$Path)
    $map = @{}
    if (-not (Test-Path $Path)) {
        return $map
    }
    foreach ($rawLine in (Get-Content -Path $Path -ErrorAction SilentlyContinue)) {
        $line = $rawLine.Trim()
        if ([string]::IsNullOrWhiteSpace($line) -or $line.StartsWith("#") -or $line.StartsWith(";")) {
            continue
        }
        $eq = $line.IndexOf("=")
        if ($eq -lt 1) {
            continue
        }
        $key = $line.Substring(0, $eq).Trim()
        $val = $line.Substring($eq + 1).Trim()
        if (($val.StartsWith('"') -and $val.EndsWith('"') -and $val.Length -ge 2) -or
            ($val.StartsWith("'") -and $val.EndsWith("'") -and $val.Length -ge 2)) {
            $val = $val.Substring(1, $val.Length - 2).Trim()
        }
        if (-not [string]::IsNullOrWhiteSpace($key)) {
            $map[$key] = $val
        }
    }
    return $map
}

$AppPort = if ($env:SERVER_PORT) { [int]$env:SERVER_PORT } else { 8080 }
$PublicTunnelUrl = ""

if ($PublicTunnel) {
    $PropsPath = Join-Path $AppDir "cloudflare-tunnel.local.properties"
    $SharedTunnelPropsPath = Join-Path $PlatformDir "infra\cloudflare-tunnel.local.properties"
    $SharedTunnelProps = Read-TunnelPropertiesFile -Path $SharedTunnelPropsPath
    $TunnelProps = Read-TunnelPropertiesFile -Path $PropsPath

    $HasNamedToken = (
        ($SharedTunnelProps.ContainsKey("tunnel.token") -and -not [string]::IsNullOrWhiteSpace($SharedTunnelProps["tunnel.token"])) -or
        ($TunnelProps.ContainsKey("tunnel.token") -and -not [string]::IsNullOrWhiteSpace($TunnelProps["tunnel.token"]))
    )
    $PropHostname = if ($TunnelProps.ContainsKey("public.hostname")) { $TunnelProps["public.hostname"].Trim() } else { "" }
    $PropPublicUrl = if ($TunnelProps.ContainsKey("public.url")) { $TunnelProps["public.url"].Trim().TrimEnd("/") } else { "" }
    if ([string]::IsNullOrWhiteSpace($PropPublicUrl) -and -not [string]::IsNullOrWhiteSpace($PropHostname)) {
        $PropPublicUrl = "https://$PropHostname"
    }

    $existingHosts = @()
    if (-not [string]::IsNullOrWhiteSpace($env:ALLOWED_HOSTS)) {
        $existingHosts = $env:ALLOWED_HOSTS.Split(",") | ForEach-Object { $_.Trim() } | Where-Object { $_ }
    }
    if ($HasNamedToken -and -not [string]::IsNullOrWhiteSpace($PropHostname)) {
        if ($existingHosts -notcontains $PropHostname) {
            $existingHosts += $PropHostname
            $env:ALLOWED_HOSTS = ($existingHosts -join ",")
        }
    } else {
        if ($existingHosts -notcontains "*.trycloudflare.com") {
            $existingHosts += "*.trycloudflare.com"
            $env:ALLOWED_HOSTS = ($existingHosts -join ",")
        }
    }
    Write-Host "[+] PublicTunnel enabled -> ALLOWED_HOSTS=$($env:ALLOWED_HOSTS)" -ForegroundColor Cyan

    if ([string]::IsNullOrWhiteSpace($env:LOCAL_ADMIN_PASSWORD) -and $TunnelProps.ContainsKey("local.admin.password") -and -not [string]::IsNullOrWhiteSpace($TunnelProps["local.admin.password"])) {
        $env:LOCAL_ADMIN_PASSWORD = $TunnelProps["local.admin.password"].Trim()
    }

    $CfAccessFlag = if ($TunnelProps.ContainsKey("cf.access.enabled")) { $TunnelProps["cf.access.enabled"].Trim().ToLowerInvariant() } else { "" }
    if ($CfAccessFlag -eq "true") {
        if ([string]::IsNullOrWhiteSpace($env:CF_ACCESS_ENABLED)) { $env:CF_ACCESS_ENABLED = "true" }
        if ([string]::IsNullOrWhiteSpace($env:CF_ACCESS_TEAM_DOMAIN)) {
            if ($TunnelProps.ContainsKey("cf.access.team-domain") -and -not [string]::IsNullOrWhiteSpace($TunnelProps["cf.access.team-domain"])) {
                $env:CF_ACCESS_TEAM_DOMAIN = $TunnelProps["cf.access.team-domain"].Trim()
            } elseif ($SharedTunnelProps.ContainsKey("cf.access.team-domain") -and -not [string]::IsNullOrWhiteSpace($SharedTunnelProps["cf.access.team-domain"])) {
                $env:CF_ACCESS_TEAM_DOMAIN = $SharedTunnelProps["cf.access.team-domain"].Trim()
            }
        }
        if ([string]::IsNullOrWhiteSpace($env:CF_ACCESS_AUD) -and $TunnelProps.ContainsKey("cf.access.aud") -and -not [string]::IsNullOrWhiteSpace($TunnelProps["cf.access.aud"])) {
            $env:CF_ACCESS_AUD = $TunnelProps["cf.access.aud"].Trim()
        }
        if ([string]::IsNullOrWhiteSpace($env:ADMIN_EMAILS)) {
            if ($TunnelProps.ContainsKey("cf.access.admin-emails") -and -not [string]::IsNullOrWhiteSpace($TunnelProps["cf.access.admin-emails"])) {
                $env:ADMIN_EMAILS = $TunnelProps["cf.access.admin-emails"].Trim()
            } elseif ($SharedTunnelProps.ContainsKey("cf.access.admin-emails") -and -not [string]::IsNullOrWhiteSpace($SharedTunnelProps["cf.access.admin-emails"])) {
                $env:ADMIN_EMAILS = $SharedTunnelProps["cf.access.admin-emails"].Trim()
            }
        }
        if ([string]::IsNullOrWhiteSpace($env:CF_ACCESS_ALLOW_LOCAL_BYPASS) -and $TunnelProps.ContainsKey("cf.access.allow-local-bypass") -and -not [string]::IsNullOrWhiteSpace($TunnelProps["cf.access.allow-local-bypass"])) {
            $env:CF_ACCESS_ALLOW_LOCAL_BYPASS = $TunnelProps["cf.access.allow-local-bypass"].Trim().ToLowerInvariant()
        }
        if ([string]::IsNullOrWhiteSpace($env:CF_ACCESS_TEAM_DOMAIN)) {
            Write-Host "[X] Cloudflare Zero Trust Access is enabled, but cf.access.team-domain is empty!" -ForegroundColor Red
            Write-Host "    Set cf.access.team-domain=<your-team>.cloudflareaccess.com in cloudflare-tunnel.local.properties" -ForegroundColor Red
            Read-Host "Press Enter to exit..."
            exit 1
        }
        if ([string]::IsNullOrWhiteSpace($env:CF_ACCESS_AUD)) {
            Write-Host "[X] Cloudflare Zero Trust Access is enabled, but cf.access.aud is empty!" -ForegroundColor Red
            Write-Host "    Set cf.access.aud=<64-char-AUD-tag> in cloudflare-tunnel.local.properties" -ForegroundColor Red
            Read-Host "Press Enter to exit..."
            exit 1
        }
        if ([string]::IsNullOrWhiteSpace($env:ADMIN_EMAILS)) {
            Write-Host "[!] WARNING: cf.access.admin-emails is empty - all Google logins will get standard USER role." -ForegroundColor Yellow
        }
        Write-Host "[+] Cloudflare Zero Trust Access enabled (CF_ACCESS_TEAM_DOMAIN=$($env:CF_ACCESS_TEAM_DOMAIN))" -ForegroundColor Cyan
    } else {
        $effectivePass = if (-not [string]::IsNullOrWhiteSpace($env:LOCAL_ADMIN_PASSWORD)) {
            $env:LOCAL_ADMIN_PASSWORD.Trim()
        } elseif (-not [string]::IsNullOrWhiteSpace($env:PLATFORM_ADMIN_PASSCODE)) {
            $env:PLATFORM_ADMIN_PASSCODE.Trim()
        } else {
            ""
        }
        if ([string]::IsNullOrWhiteSpace($effectivePass) -or $effectivePass -eq "2026") {
            Write-Host "[X] Refusing to start public tunnel with empty or default passcode '2026'!" -ForegroundColor Red
            Write-Host "    Set a strong local.admin.password in cloudflare-tunnel.local.properties or `$env:LOCAL_ADMIN_PASSWORD," -ForegroundColor Red
            Write-Host "    or enable Cloudflare Zero Trust Access (cf.access.enabled=true)." -ForegroundColor Red
            Read-Host "Press Enter to exit..."
            exit 1
        }
    }

    $TunnelScript = Join-Path $AppDir "start-cloudflare-tunnel.ps1"
    if (Test-Path $TunnelScript) {
        & $TunnelScript -Port $AppPort
        try {
            $capturedUrl = (& $TunnelScript -UrlOnly 2>$null | Out-String).Trim()
            if ($LASTEXITCODE -eq 0 -and $capturedUrl -match '^https://') {
                $PublicTunnelUrl = $capturedUrl
            } elseif ($HasNamedToken -and -not [string]::IsNullOrWhiteSpace($PropPublicUrl)) {
                $PublicTunnelUrl = $PropPublicUrl
            }
        } catch {
            if ($HasNamedToken -and -not [string]::IsNullOrWhiteSpace($PropPublicUrl)) {
                $PublicTunnelUrl = $PropPublicUrl
            }
        }
    } else {
        Write-Host "[!] Missing $TunnelScript - skipping Cloudflare Tunnel startup." -ForegroundColor Yellow
    }
}

$HasCustomPasscode = -not [string]::IsNullOrWhiteSpace($env:LOCAL_ADMIN_PASSWORD) -or -not [string]::IsNullOrWhiteSpace($env:PLATFORM_ADMIN_PASSCODE)
$EffectivePasscodeHint = if ($env:CF_ACCESS_ENABLED -eq "true") {
    "Cloudflare Zero Trust Access (Google / Email OTP)"
} elseif ($HasCustomPasscode) {
    "Configured via local.admin.password / env var"
} else {
    "Default local dev passcode '2026' (override with LOCAL_ADMIN_PASSWORD)"
}

Invoke-PlatformAppLauncher `
    -AppName "Scotland Properties" `
    -Subtitle "Scotland-Wide Commuter & Quiet Life AI Property Ranker (Port $AppPort)" `
    -AppDir $AppDir `
    -AppPort $AppPort `
    -HealthPath "/api/properties/scrape-status" `
    -PostgresContainerName "scotland-properties-postgres" `
    -DbPort 5432 `
    -NeedsLlamaVision `
    -NeedsLlamaEmbeddings `
    -PasscodeHint $EffectivePasscodeHint `
    -PublicUrl $PublicTunnelUrl `
    -NoBrowser:$NoBrowser `
    -SkipPrereqCheck:$SkipPrereqCheck `
    -SkipLlamaStart:$SkipLlamaStart `
    -Clean:$Clean
