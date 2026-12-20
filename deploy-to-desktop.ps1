$ErrorActionPreference = "Stop"

$RepoDir = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not (Test-Path (Join-Path $RepoDir "pom.xml"))) {
    $RepoDir = "C:\Dev\scotland-properties-ai-agent"
}

$desktops = @(
    [Environment]::GetFolderPath('Desktop'),
    "$env:USERPROFILE\Desktop",
    "$env:USERPROFILE\OneDrive\Desktop"
) | Select-Object -Unique | Where-Object { $_ -and (Test-Path $_) }

foreach ($desktop in $desktops) {
    Write-Host "Deploying launcher to: $desktop"
    
    # 1. Remove any stale run-app.ps1 copy on Desktop so launchers always run the live repo script
    $stalePs1 = Join-Path $desktop "run-app.ps1"
    if (Test-Path $stalePs1) {
        Remove-Item -Path $stalePs1 -Force -ErrorAction SilentlyContinue
    }

    # 2. Deploy Start-Scotland-Properties.cmd pointing at the live repo run-app.ps1
    $staleCmd = Join-Path $desktop "Start-Glasgow-Property-Agent.cmd"
    if (Test-Path $staleCmd) {
        Remove-Item -Path $staleCmd -Force -ErrorAction SilentlyContinue
    }
    $destCmd = Join-Path $desktop "Start-Scotland-Properties.cmd"
    $repoPs1 = Join-Path $RepoDir "run-app.ps1"
    $cmdText = [System.IO.File]::ReadAllText((Join-Path $RepoDir "run-app.cmd"))
    $cmdText = $cmdText.Replace("C:\Dev\scotland-properties-ai-agent\run-app.ps1", $repoPs1)
    [System.IO.File]::WriteAllText($destCmd, $cmdText, [System.Text.Encoding]::ASCII)
    Unblock-File $destCmd -ErrorAction SilentlyContinue
    
    # 3. Create Windows Shortcuts (.lnk) for Local and Public Tunnel launch
    $wsh = New-Object -ComObject WScript.Shell
    try {
        $staleShortcut = Join-Path $desktop "Glasgow Property AI Agent.lnk"
        if (Test-Path $staleShortcut) { Remove-Item -Path $staleShortcut -Force -ErrorAction SilentlyContinue }
        $staleTunnelShortcut = Join-Path $desktop "Glasgow Property AI Agent (Tunnel).lnk"
        if (Test-Path $staleTunnelShortcut) { Remove-Item -Path $staleTunnelShortcut -Force -ErrorAction SilentlyContinue }

        $shortcutPath = Join-Path $desktop "Scotland Properties.lnk"
        $shortcut = $wsh.CreateShortcut($shortcutPath)
        $shortcut.TargetPath = "powershell.exe"
        $shortcut.Arguments = "-NoLogo -NoProfile -ExecutionPolicy Bypass -File `"$repoPs1`""
        $shortcut.WorkingDirectory = $RepoDir
        $shortcut.Description = "Launch Scotland Properties"
        if (Test-Path "C:\Program Files\Google\Chrome\Application\chrome.exe") {
            $shortcut.IconLocation = "C:\Program Files\Google\Chrome\Application\chrome.exe,0"
        }
        $shortcut.Save()

        $tunnelShortcutPath = Join-Path $desktop "Scotland Properties (Tunnel).lnk"
        $tunnelShortcut = $wsh.CreateShortcut($tunnelShortcutPath)
        $tunnelShortcut.TargetPath = "powershell.exe"
        $tunnelShortcut.Arguments = "-NoLogo -NoProfile -ExecutionPolicy Bypass -File `"$repoPs1`" -PublicTunnel"
        $tunnelShortcut.WorkingDirectory = $RepoDir
        $tunnelShortcut.Description = "Launch Scotland Properties with Cloudflare Tunnel"
        if (Test-Path "C:\Program Files\Google\Chrome\Application\chrome.exe") {
            $tunnelShortcut.IconLocation = "C:\Program Files\Google\Chrome\Application\chrome.exe,0"
        }
        $tunnelShortcut.Save()
    } finally {
        [System.Runtime.InteropServices.Marshal]::FinalReleaseComObject($wsh) | Out-Null
    }
    
    Write-Host "[OK] Desktop items successfully created at $desktop"
}
