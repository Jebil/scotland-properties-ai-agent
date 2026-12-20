<#
.SYNOPSIS
    Starts (and optionally downloads/sets up) dual llama.cpp servers for Option B:
      - Port 8081: GPU Vision + Chat (gemma-4-E2B-it Q4_K_M + mmproj-F16, flash-attn + q8_0 KV cache)
      - Port 8082: CPU Embeddings (nomic-embed-text-v1.5 Q8_0, -ngl 0 --embedding --pooling mean)
    Supports both Docker (NVIDIA CUDA + CPU containers, ideal when Windows Smart App Control is enabled)
    and native Windows binaries (-Runtime Native).
.DESCRIPTION
    Compatible with Windows PowerShell 5.1 and PowerShell 7+.
#>

[CmdletBinding()]
param(
    [switch]$Stop,
    [switch]$SkipDownload,
    [int]$ChatPort = 8081,
    [int]$EmbedPort = 8082,
    [ValidateSet("Auto", "Docker", "Native")]
    [string]$Runtime = "Auto",
    [string]$CudaImage = "ghcr.io/ggml-org/llama.cpp:server-cuda",
    [string]$CpuImage = "ghcr.io/ggml-org/llama.cpp:server"
)

$ErrorActionPreference = "Stop"

try {
    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
    $OutputEncoding = [System.Text.Encoding]::UTF8
} catch {}

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$AppDir = $ScriptDir
if (-not (Test-Path (Join-Path $AppDir "pom.xml"))) {
    $AppDir = "C:\Dev\scotland-properties-ai-agent"
}

$BinDir = Join-Path $AppDir "tools\llama-cpp"
$ModelDir = Join-Path $AppDir "models"
$LogDir = Join-Path $AppDir "logs"
$ChatContainer = "platform-llama-chat"
$EmbedContainer = "platform-llama-embed"

function Find-LlamaServerExe {
    if (-not (Test-Path $BinDir)) { return $null }
    $direct = Join-Path $BinDir "llama-server.exe"
    if (Test-Path $direct) { return $direct }
    $found = Get-ChildItem -Path $BinDir -Filter "llama-server.exe" -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($found) { return $found.FullName }
    return $null
}

function Test-SmartAppControlEnforcing {
    try {
        $val = (Get-ItemProperty -Path "HKLM:\SYSTEM\CurrentControlSet\Control\CI\Policy" -Name "VerifiedAndReputablePolicyState" -ErrorAction SilentlyContinue).VerifiedAndReputablePolicyState
        return ($val -eq 1)
    } catch {
        return $false
    }
}

function Test-DockerAvailable {
    $dockerCmd = Get-Command "docker" -ErrorAction SilentlyContinue
    if (-not $dockerCmd) { return $false }
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & docker info 1>$null 2>$null
        return ($LASTEXITCODE -eq 0)
    } catch {
        return $false
    } finally {
        $ErrorActionPreference = $prevEap
    }
}

function Ensure-DockerImage {
    param([string]$Image)
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & docker image inspect $Image 1>$null 2>$null
        if ($LASTEXITCODE -eq 0) {
            return $true
        }
        Write-Host "[+] Pulling $Image (one-time download)..." -ForegroundColor Cyan
        & docker pull $Image
        if ($LASTEXITCODE -ne 0) {
            Write-Host "[!] docker pull $Image failed with exit code $LASTEXITCODE." -ForegroundColor Red
            return $false
        }
        return $true
    } finally {
        $ErrorActionPreference = $prevEap
    }
}

function Get-DockerContainerState {
    param([string]$Name)
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $out = & docker inspect -f "{{.State.Status}}|{{.State.ExitCode}}" $Name 2>$null
        if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($out)) {
            return $null
        }
        $parts = ($out.Trim() -split "\|")
        return [PSCustomObject]@{
            Status   = $parts[0]
            ExitCode = if ($parts.Length -gt 1) { [int]$parts[1] } else { 0 }
        }
    } catch {
        return $null
    } finally {
        $ErrorActionPreference = $prevEap
    }
}

function Remove-DockerContainerIfPresent {
    param([string]$Name)
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & docker rm -f $Name 1>$null 2>$null
    } catch {} finally {
        $ErrorActionPreference = $prevEap
    }
}

function Test-ServerHealth {
    param([int]$Port)
    $tcp = $null
    try {
        $tcp = New-Object System.Net.Sockets.TcpClient
        $iar = $tcp.BeginConnect("127.0.0.1", $Port, $null, $null)
        if (-not $iar.AsyncWaitHandle.WaitOne(250, $false)) {
            return $false
        }
        $tcp.EndConnect($iar)
    } catch {
        return $false
    } finally {
        if ($tcp) {
            try { $tcp.Close() } catch {}
            try { $tcp.Dispose() } catch {}
        }
    }

    try {
        $resp = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/health" -Method Get -TimeoutSec 2 -UseBasicParsing -ErrorAction Stop
        return ($resp.StatusCode -eq 200)
    } catch {
        return $false
    }
}

function Format-ExitCodeInfo {
    param([int]$Code)
    $hex = '0x{0:X8}' -f $Code
    return "$Code ($hex)"
}

function Download-File {
    param([string]$Url, [string]$OutFile, [string]$Label)
    $parent = Split-Path -Parent $OutFile
    if (-not (Test-Path $parent)) {
        New-Item -ItemType Directory -Path $parent -Force | Out-Null
    }
    Write-Host "[+] Downloading $Label..." -ForegroundColor Cyan
    Write-Host "    URL: $Url" -ForegroundColor DarkGray
    $curlCmd = Get-Command "curl.exe" -ErrorAction SilentlyContinue
    if ($curlCmd) {
        & $curlCmd.Source -L --fail --retry 3 --continue-at - -o $OutFile $Url
        if ($LASTEXITCODE -eq 0 -and (Test-Path $OutFile)) {
            return
        }
        Write-Host "[!] curl.exe returned $LASTEXITCODE; retrying with Invoke-WebRequest..." -ForegroundColor Yellow
    }
    $prevProgress = $ProgressPreference
    $ProgressPreference = 'SilentlyContinue'
    try {
        Invoke-WebRequest -Uri $Url -OutFile $OutFile -UseBasicParsing
    } finally {
        $ProgressPreference = $prevProgress
    }
}

if ($Stop) {
    Write-Host "[+] Stopping llama.cpp servers (Docker containers & native processes)..." -ForegroundColor Cyan
    if (Get-Command "docker" -ErrorAction SilentlyContinue) {
        $prevEap = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        try {
            foreach ($cname in @($ChatContainer, $EmbedContainer)) {
                $st = Get-DockerContainerState -Name $cname
                if ($st) {
                    & docker rm -f $cname 1>$null 2>$null
                    Write-Host "[OK] Stopped & removed Docker container $cname" -ForegroundColor Green
                }
            }
        } finally {
            $ErrorActionPreference = $prevEap
        }
    }
    try {
        $procs = Get-CimInstance Win32_Process -Filter "Name = 'llama-server.exe'" -ErrorAction SilentlyContinue
        foreach ($p in $procs) {
            if ($p.CommandLine -match "--port\s+$ChatPort\b" -or $p.CommandLine -match "--port\s+$EmbedPort\b") {
                Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
                Write-Host "[OK] Stopped native PID $($p.ProcessId)" -ForegroundColor Green
            }
        }
    } catch {
        Get-Process -Name "llama-server" -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    }
    exit 0
}

# Ensure required GGUF models exist first (shared by both Docker and Native runtimes)
$GemmaModel = Join-Path $ModelDir "gemma-4-E2B-it-Q4_K_M.gguf"
$GemmaMmproj = Join-Path $ModelDir "mmproj-F16.gguf"
$NomicModel = Join-Path $ModelDir "nomic-embed-text-v1.5.Q8_0.gguf"

if (-not $SkipDownload) {
    if (-not (Test-Path $ModelDir)) {
        New-Item -ItemType Directory -Path $ModelDir -Force | Out-Null
    }
    if (-not (Test-Path $GemmaModel)) {
        Download-File -Url "https://huggingface.co/unsloth/gemma-4-E2B-it-GGUF/resolve/main/gemma-4-E2B-it-Q4_K_M.gguf" `
            -OutFile $GemmaModel -Label "gemma-4-E2B-it-Q4_K_M.gguf"
    }
    if (-not (Test-Path $GemmaMmproj)) {
        Download-File -Url "https://huggingface.co/unsloth/gemma-4-E2B-it-GGUF/resolve/main/mmproj-F16.gguf" `
            -OutFile $GemmaMmproj -Label "mmproj-F16.gguf (Gemma 4 vision projector)"
    }
    if (-not (Test-Path $NomicModel)) {
        Download-File -Url "https://huggingface.co/nomic-ai/nomic-embed-text-v1.5-GGUF/resolve/main/nomic-embed-text-v1.5.Q8_0.gguf" `
            -OutFile $NomicModel -Label "nomic-embed-text-v1.5.Q8_0.gguf"
    }
}

foreach ($reqFile in @($GemmaModel, $GemmaMmproj, $NomicModel)) {
    if (-not (Test-Path $reqFile)) {
        Write-Error "Required model file missing: $reqFile"
        exit 1
    }
}

# Select runtime (Docker vs Native)
$llamaExe = Find-LlamaServerExe
$sacActive = Test-SmartAppControlEnforcing
$dockerReady = Test-DockerAvailable

$selectedRuntime = $Runtime
if ($selectedRuntime -eq "Auto") {
    if ($sacActive) {
        $selectedRuntime = "Docker"
        Write-Host "[+] Windows Smart App Control is active; using Docker CUDA/CPU containers for llama.cpp." -ForegroundColor Cyan
    } elseif ($llamaExe) {
        $selectedRuntime = "Native"
    } elseif ($dockerReady) {
        $selectedRuntime = "Docker"
    } else {
        $selectedRuntime = "Native"
    }
}

if ($selectedRuntime -eq "Docker") {
    if (-not $dockerReady) {
        Write-Error "Docker runtime selected, but Docker Desktop is not responding. Please start Docker Desktop first."
        exit 1
    }

    $chatAlreadyUp = Test-ServerHealth -Port $ChatPort
    $embedAlreadyUp = Test-ServerHealth -Port $EmbedPort

    if (-not $chatAlreadyUp) {
        if (-not (Ensure-DockerImage -Image $CudaImage)) { exit 1 }
    }
    if (-not $embedAlreadyUp) {
        if (-not (Ensure-DockerImage -Image $CpuImage)) { exit 1 }
    }

    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        if ($chatAlreadyUp) {
            Write-Host "[OK] GPU Chat/Vision server is already healthy on http://127.0.0.1:$ChatPort" -ForegroundColor Green
        } else {
            Remove-DockerContainerIfPresent -Name $ChatContainer
            Write-Host "[+] Starting Docker GPU Vision + Chat llama-server ($ChatContainer) on http://127.0.0.1:$ChatPort..." -ForegroundColor Cyan
            $chatCid = & docker run -d --name $ChatContainer --restart unless-stopped --gpus all `
                --memory 4g --memory-swap 5g `
                --health-start-period=120s --health-interval=10s `
                -p "127.0.0.1:${ChatPort}:8080" `
                -v "${ModelDir}:/models:ro" `
                $CudaImage `
                -m /models/gemma-4-E2B-it-Q4_K_M.gguf `
                --mmproj /models/mmproj-F16.gguf `
                --alias gemma4:e2b `
                --load-mode none `
                --cache-ram 0 `
                -ngl 99 `
                -c 8192 `
                --flash-attn on `
                --cache-type-k q8_0 `
                --cache-type-v q8_0 `
                --jinja `
                --parallel 1
            if ($LASTEXITCODE -ne 0) {
                Write-Host "[!] Failed to start $ChatContainer (docker exit $LASTEXITCODE)." -ForegroundColor Red
                exit 1
            }
        }

        if ($embedAlreadyUp) {
            Write-Host "[OK] CPU Embedding server is already healthy on http://127.0.0.1:$EmbedPort" -ForegroundColor Green
        } else {
            Remove-DockerContainerIfPresent -Name $EmbedContainer
            Write-Host "[+] Starting Docker CPU Embedding llama-server ($EmbedContainer) on http://127.0.0.1:$EmbedPort..." -ForegroundColor Cyan
            $embedCid = & docker run -d --name $EmbedContainer --restart unless-stopped `
                --memory 1g `
                --health-start-period=30s --health-interval=10s `
                -p "127.0.0.1:${EmbedPort}:8080" `
                -v "${ModelDir}:/models:ro" `
                $CpuImage `
                -m /models/nomic-embed-text-v1.5.Q8_0.gguf `
                --alias nomic-embed-text `
                --load-mode none `
                -ngl 0 `
                -c 2048 `
                --batch-size 2048 `
                --ubatch-size 2048 `
                --embedding `
                --pooling mean
            if ($LASTEXITCODE -ne 0) {
                Write-Host "[!] Failed to start $EmbedContainer (docker exit $LASTEXITCODE)." -ForegroundColor Red
                exit 1
            }
        }

        Write-Host "[+] Waiting for Docker llama-server /health checks..." -ForegroundColor Cyan
        $chatReady = $chatAlreadyUp
        $embedReady = $embedAlreadyUp
        $chatFailure = $null
        $embedFailure = $null
        $startUtc = [DateTime]::UtcNow
        $deadline = $startUtc.AddSeconds(180)
        $nextProgressSec = 10

        while ([DateTime]::UtcNow -lt $deadline) {
            if (-not $chatReady -and -not $chatFailure) {
                $st = Get-DockerContainerState -Name $ChatContainer
                if ($st -and ($st.Status -eq "exited" -or $st.Status -eq "dead" -or $st.Status -eq "restarting")) {
                    $chatFailure = "container status=$($st.Status), exit=$(Format-ExitCodeInfo $st.ExitCode)"
                } elseif (Test-ServerHealth -Port $ChatPort) {
                    $chatReady = $true
                }
            }
            if (-not $embedReady -and -not $embedFailure) {
                $st = Get-DockerContainerState -Name $EmbedContainer
                if ($st -and ($st.Status -eq "exited" -or $st.Status -eq "dead" -or $st.Status -eq "restarting")) {
                    $embedFailure = "container status=$($st.Status), exit=$(Format-ExitCodeInfo $st.ExitCode)"
                } elseif (Test-ServerHealth -Port $EmbedPort) {
                    $embedReady = $true
                }
            }

            if (($chatReady -or $chatFailure) -and ($embedReady -or $embedFailure)) { break }

            $elapsedSec = [int][Math]::Floor(([DateTime]::UtcNow - $startUtc).TotalSeconds)
            if ($elapsedSec -ge $nextProgressSec) {
                Write-Host "    still loading models... (${elapsedSec}s elapsed)" -ForegroundColor DarkGray
                $nextProgressSec += 10
            }

            Start-Sleep -Milliseconds 500
        }

        if ($chatReady) {
            Write-Host "[OK] GPU Chat/Vision ready at http://127.0.0.1:$ChatPort (gemma4:e2b via Docker CUDA)" -ForegroundColor Green
        } else {
            $reason = if ($chatFailure) { $chatFailure } else { "timed out after 180s" }
            Write-Host "[!] Docker $ChatContainer did not become healthy ($reason). Last container logs:" -ForegroundColor Red
            & docker logs --tail 25 $ChatContainer 2>&1 | ForEach-Object { Write-Host "    $_" -ForegroundColor DarkGray }
        }

        if ($embedReady) {
            Write-Host "[OK] CPU Embedding ready at http://127.0.0.1:$EmbedPort (nomic-embed-text via Docker CPU)" -ForegroundColor Green
        } else {
            $reason = if ($embedFailure) { $embedFailure } else { "timed out after 180s" }
            Write-Host "[!] Docker $EmbedContainer did not become healthy ($reason). Last container logs:" -ForegroundColor Red
            & docker logs --tail 25 $EmbedContainer 2>&1 | ForEach-Object { Write-Host "    $_" -ForegroundColor DarkGray }
        }

        if (-not ($chatReady -and $embedReady)) { exit 1 }
        exit 0
    } finally {
        $ErrorActionPreference = $prevEap
    }
}

# Native Windows binary runtime fallback / explicit -Runtime Native
if (-not $llamaExe) {
    if ($SkipDownload) {
        Write-Error "llama-server.exe was not found under $BinDir (and -SkipDownload was set)."
        exit 1
    }
    Write-Host "[+] Fetching latest llama.cpp Windows CUDA 12.4 release metadata from GitHub..." -ForegroundColor Cyan
    $releases = Invoke-RestMethod -Uri "https://api.github.com/repos/ggml-org/llama.cpp/releases?per_page=10" `
        -Headers @{ "User-Agent" = "scotland-properties-ai-agent" } -TimeoutSec 20

    $llamaAsset = $null
    $cudartAsset = $null
    foreach ($rel in $releases) {
        $a1 = $rel.assets | Where-Object { $_.name -match "^llama-.*-bin-win-cuda-12\.4-x64\.zip$" } | Select-Object -First 1
        $a2 = $rel.assets | Where-Object { $_.name -match "^cudart-llama-bin-win-cuda-12\.4-x64\.zip$" } | Select-Object -First 1
        if ($a1 -and $a2) {
            $llamaAsset = $a1
            $cudartAsset = $a2
            Write-Host "[OK] Found release $($rel.tag_name): $($a1.name) + $($a2.name)" -ForegroundColor Green
            break
        }
    }
    if (-not $llamaAsset -or -not $cudartAsset) {
        Write-Error "Could not find Windows CUDA 12.4 release assets on ggml-org/llama.cpp."
        exit 1
    }

    if (-not (Test-Path $BinDir)) {
        New-Item -ItemType Directory -Path $BinDir -Force | Out-Null
    }
    $zipLlama = Join-Path $BinDir $llamaAsset.name
    $zipCudart = Join-Path $BinDir $cudartAsset.name

    Download-File -Url $llamaAsset.browser_download_url -OutFile $zipLlama -Label $llamaAsset.name
    Download-File -Url $cudartAsset.browser_download_url -OutFile $zipCudart -Label $cudartAsset.name

    Write-Host "[+] Extracting llama.cpp binaries..." -ForegroundColor Cyan
    Expand-Archive -Path $zipLlama -DestinationPath $BinDir -Force
    $llamaExe = Find-LlamaServerExe
    if (-not $llamaExe) {
        Write-Error "Extracted archive did not contain llama-server.exe under $BinDir."
        exit 1
    }
    $exeDir = Split-Path -Parent $llamaExe
    Expand-Archive -Path $zipCudart -DestinationPath $exeDir -Force
    Remove-Item $zipLlama, $zipCudart -Force -ErrorAction SilentlyContinue
    Write-Host "[OK] Installed llama-server.exe at $llamaExe" -ForegroundColor Green
}

if (-not (Test-Path $LogDir)) {
    New-Item -ItemType Directory -Path $LogDir -Force | Out-Null
}
$exeWorkDir = Split-Path -Parent $llamaExe

$chatProc = $null
$embedProc = $null
$chatStartErr = $null
$embedStartErr = $null

if (Test-ServerHealth -Port $ChatPort) {
    Write-Host "[OK] GPU Chat/Vision llama-server is already healthy on http://127.0.0.1:$ChatPort" -ForegroundColor Green
} else {
    Write-Host "[+] Starting GPU Vision + Chat llama-server on http://127.0.0.1:$ChatPort..." -ForegroundColor Cyan
    $chatOut = Join-Path $LogDir "llama-chat-stdout.log"
    $chatErr = Join-Path $LogDir "llama-chat-stderr.log"
    $chatArgs = @(
        "-m", "`"$GemmaModel`"",
        "--mmproj", "`"$GemmaMmproj`"",
        "--alias", "gemma4:e2b",
        "--host", "127.0.0.1",
        "--port", "$ChatPort",
        "-ngl", "99",
        "-c", "8192",
        "--flash-attn", "on",
        "--cache-type-k", "q8_0",
        "--cache-type-v", "q8_0",
        "--jinja",
        "--parallel", "1"
    )
    try {
        $chatProc = Start-Process -FilePath $llamaExe -ArgumentList $chatArgs -WorkingDirectory $exeWorkDir `
            -WindowStyle Hidden -RedirectStandardOutput $chatOut -RedirectStandardError $chatErr -PassThru
    } catch {
        $chatStartErr = $_.Exception.Message
    }
}

if (Test-ServerHealth -Port $EmbedPort) {
    Write-Host "[OK] CPU Embedding llama-server is already healthy on http://127.0.0.1:$EmbedPort" -ForegroundColor Green
} else {
    Write-Host "[+] Starting CPU Embedding llama-server on http://127.0.0.1:$EmbedPort..." -ForegroundColor Cyan
    $embedOut = Join-Path $LogDir "llama-embed-stdout.log"
    $embedErr = Join-Path $LogDir "llama-embed-stderr.log"
    $embedArgs = @(
        "-m", "`"$NomicModel`"",
        "--alias", "nomic-embed-text",
        "--host", "127.0.0.1",
        "--port", "$EmbedPort",
        "-ngl", "0",
        "-c", "2048",
        "--batch-size", "2048",
        "--ubatch-size", "2048",
        "--embedding",
        "--pooling", "mean"
    )
    try {
        $embedProc = Start-Process -FilePath $llamaExe -ArgumentList $embedArgs -WorkingDirectory $exeWorkDir `
            -WindowStyle Hidden -RedirectStandardOutput $embedOut -RedirectStandardError $embedErr -PassThru
    } catch {
        $embedStartErr = $_.Exception.Message
    }
}

Write-Host "[+] Waiting for llama-server /health checks..." -ForegroundColor Cyan
$chatReady = $false
$embedReady = $false
$chatFailedExit = $null
$embedFailedExit = $null
$deadline = [DateTime]::UtcNow.AddSeconds(60)

while ([DateTime]::UtcNow -lt $deadline) {
    if (-not $chatReady -and $null -eq $chatFailedExit -and $null -eq $chatStartErr) {
        if ($chatProc -and $chatProc.HasExited) {
            $chatFailedExit = $chatProc.ExitCode
        } elseif (Test-ServerHealth -Port $ChatPort) {
            $chatReady = $true
        }
    }
    if (-not $embedReady -and $null -eq $embedFailedExit -and $null -eq $embedStartErr) {
        if ($embedProc -and $embedProc.HasExited) {
            $embedFailedExit = $embedProc.ExitCode
        } elseif (Test-ServerHealth -Port $EmbedPort) {
            $embedReady = $true
        }
    }

    $chatDone = $chatReady -or ($null -ne $chatFailedExit) -or ($null -ne $chatStartErr)
    $embedDone = $embedReady -or ($null -ne $embedFailedExit) -or ($null -ne $embedStartErr)
    if ($chatDone -and $embedDone) { break }

    Start-Sleep -Milliseconds 500
}

if ($chatReady) {
    Write-Host "[OK] GPU Chat/Vision ready at http://127.0.0.1:$ChatPort (gemma4:e2b)" -ForegroundColor Green
} elseif ($null -ne $chatStartErr) {
    Write-Host "[!] Chat/Vision llama-server failed to start: $chatStartErr" -ForegroundColor Red
} elseif ($null -ne $chatFailedExit) {
    Write-Host "[!] Chat/Vision llama-server exited prematurely with code $(Format-ExitCodeInfo $chatFailedExit). Check $LogDir\llama-chat-stderr.log" -ForegroundColor Red
} else {
    Write-Host "[!] Chat/Vision llama-server did not pass /health within 60s. Check $LogDir\llama-chat-stderr.log" -ForegroundColor Yellow
}

if ($embedReady) {
    Write-Host "[OK] CPU Embedding ready at http://127.0.0.1:$EmbedPort (nomic-embed-text)" -ForegroundColor Green
} elseif ($null -ne $embedStartErr) {
    Write-Host "[!] Embedding llama-server failed to start: $embedStartErr" -ForegroundColor Red
} elseif ($null -ne $embedFailedExit) {
    Write-Host "[!] Embedding llama-server exited prematurely with code $(Format-ExitCodeInfo $embedFailedExit). Check $LogDir\llama-embed-stderr.log" -ForegroundColor Red
} else {
    Write-Host "[!] Embedding llama-server did not pass /health within 60s. Check $LogDir\llama-embed-stderr.log" -ForegroundColor Yellow
}

if ($chatFailedExit -eq -1058471934 -or $embedFailedExit -eq -1058471934) {
    Write-Host "" -ForegroundColor Yellow
    Write-Host "[!] Windows Smart App Control blocked unsigned llama-server.exe (0xC0E90002 / STATUS_SYSTEM_INTEGRITY_POLICY_VIOLATION)." -ForegroundColor Yellow
    Write-Host "    Start Docker Desktop and re-run .\start-llama-servers.ps1 -Runtime Docker to run llama.cpp via CUDA/CPU containers instead." -ForegroundColor Cyan
}
