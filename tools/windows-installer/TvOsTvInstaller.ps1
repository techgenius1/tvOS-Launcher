param(
    [ValidateSet("install", "uninstall")]
    [string]$Mode = "install",
    [switch]$SelfTest
)

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$AppDataDir = Join-Path $env:LOCALAPPDATA "tvOS-TV-Installer"
New-Item -ItemType Directory -Force -Path $AppDataDir | Out-Null

$PkgName = "com.techgenius.tvoslauncher"
$GitHubReleaseApi = "https://api.github.com/repos/techgenius1/tvOS-Launcher/releases/latest"
$PlatformToolsUrl = "https://dl.google.com/android/repository/platform-tools-latest-windows.zip"

$StockLaunchers = @(
    "com.google.android.apps.tv.launcherx",
    "com.google.android.tungsten.setupwraith",
    "com.google.android.tvlauncher",
    "com.google.android.leanbacklauncher",
    "org.droidtv.ui.home",
    "org.droidtv.home",
    "com.tpvision.home",
    "com.tcl.cyberui",
    "com.tcl.tv.launcher",
    "com.tcl.launcher",
    "com.falcon.launcher",
    "com.ffalcon.launcher",
    "com.hisense.tv.launcher",
    "com.mi.tv.launcher",
    "com.mitv.tvhome",
    "com.sony.dtv.homemenu",
    "com.skyworth.tvos.launcher",
    "com.coocaa.tv.launcher",
    "com.haier.tv.launcher",
    "com.homwee.launcher",
    "com.zeasn.whaleos.launcher",
    "com.sdmc.launcher",
    "com.droidlogic.mboxlauncher",
    "com.amazon.tv.launcher",
    "com.amazon.firehomestarter"
)

$IsUninstallMode = ($Mode -eq "uninstall")

$State = [hashtable]::Synchronized(@{
    Busy              = $false
    StatusText        = "Preparing network scan..."
    StatusColor       = [System.Drawing.Color]::FromArgb(147, 197, 253)
    Progress          = 0
    ShowHelp          = $false
    DevicesUpdated    = $false
    Devices           = @()
    ApkLabel          = ""
    AdbPath           = ""
    SelectedTvState   = ""
    SelectedInstalled = $false
    StateUpdated      = $false
    CompatText        = "Device compatibility: -"
    CompatColor       = [System.Drawing.Color]::FromArgb(156, 163, 175)
    CompatLevel       = ""
    CompatReason      = ""
    CompatBlocked     = $false
    CompatUpdated     = $false
    Logs              = (New-Object System.Collections.Queue)
    PendingDialog     = $null
    TriggerRescan     = $false
})

function Find-LocalApk([string]$baseDir) {
    $candidates = @(
        (Join-Path $baseDir "tvos-home.apk"),
        (Join-Path $baseDir "..\..\build\tvos-home.apk")
    )
    foreach ($c in $candidates) {
        if (Test-Path $c) { return (Resolve-Path $c).Path }
    }
    $any = Get-ChildItem -Path $baseDir -Filter "tvos*.apk" -File -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($any) { return $any.FullName }
    return $null
}

$localApk = Find-LocalApk $ScriptDir
$State.ApkLabel = if ($localApk) {
    "APK source: Local build (" + (Split-Path -Leaf $localApk) + ")"
} else {
    "APK source: Auto-download latest release from GitHub (techgenius1/tvOS-Launcher)"
}

# Build WinForms UI
[System.Windows.Forms.Application]::EnableVisualStyles()
$form = New-Object System.Windows.Forms.Form
$form.Text = if ($IsUninstallMode) { "tvOS Launcher - Uninstall & Restore TV" } else { "tvOS Launcher - TV Setup & Uninstaller" }
$form.Size = New-Object System.Drawing.Size(660, 695)
$form.MinimumSize = New-Object System.Drawing.Size(620, 635)
$form.StartPosition = [System.Windows.Forms.FormStartPosition]::CenterScreen
$form.BackColor = [System.Drawing.Color]::FromArgb(18, 22, 31)
$form.ForeColor = [System.Drawing.Color]::White
$form.Font = New-Object System.Drawing.Font("Segoe UI", 9.5)

function New-Btn([string]$text, [int]$x, [int]$y, [int]$w, [int]$h, $bg) {
    $b = New-Object System.Windows.Forms.Button
    $b.Text = $text
    $b.Location = New-Object System.Drawing.Point($x, $y)
    $b.Size = New-Object System.Drawing.Size($w, $h)
    $b.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
    $b.FlatAppearance.BorderSize = 0
    $b.BackColor = $bg
    $b.ForeColor = [System.Drawing.Color]::White
    $b.Cursor = [System.Windows.Forms.Cursors]::Hand
    return $b
}

function New-Chk([string]$text, [bool]$chk, [int]$x, [int]$y) {
    $c = New-Object System.Windows.Forms.CheckBox
    $c.Text = $text
    $c.Checked = $chk
    $c.Location = New-Object System.Drawing.Point($x, $y)
    $c.AutoSize = $true
    $c.ForeColor = [System.Drawing.Color]::FromArgb(229, 231, 235)
    return $c
}

$lblTitle = New-Object System.Windows.Forms.Label
$lblTitle.Text = if ($IsUninstallMode) {
    "Uninstall tvOS Launcher & Restore Original TV"
} else {
    "tvOS Launcher - Setup & Manage on Android TV"
}
$lblTitle.Font = New-Object System.Drawing.Font("Segoe UI Semibold", 14)
$lblTitle.Location = New-Object System.Drawing.Point(22, 16)
$lblTitle.AutoSize = $true
$form.Controls.Add($lblTitle)

$lblSub = New-Object System.Windows.Forms.Label
$lblSub.Text = if ($IsUninstallMode) {
    "Select your TV, then restore Accessibility, Notification access, stock launcher, and uninstall cleanly."
} else {
    "Select a detected TV IP/port, choose your default setup options, then click Install (or Uninstall)."
}
$lblSub.ForeColor = [System.Drawing.Color]::FromArgb(180, 192, 210)
$lblSub.Location = New-Object System.Drawing.Point(24, 46)
$lblSub.AutoSize = $true
$form.Controls.Add($lblSub)

$lblStep1 = New-Object System.Windows.Forms.Label
$lblStep1.Text = "1. Select TV device (scans ADB ports 5555 & 5070):"
$lblStep1.Font = New-Object System.Drawing.Font("Segoe UI Semibold", 10)
$lblStep1.Location = New-Object System.Drawing.Point(22, 82)
$lblStep1.AutoSize = $true
$form.Controls.Add($lblStep1)

$cmbDevices = New-Object System.Windows.Forms.ComboBox
$cmbDevices.DropDownStyle = [System.Windows.Forms.ComboBoxStyle]::DropDownList
$cmbDevices.Location = New-Object System.Drawing.Point(24, 108)
$cmbDevices.Width = 384
$cmbDevices.BackColor = [System.Drawing.Color]::FromArgb(30, 36, 48)
$cmbDevices.ForeColor = [System.Drawing.Color]::White
$form.Controls.Add($cmbDevices)

$btnScan = New-Btn "Scan Again" 416 106 96 28 ([System.Drawing.Color]::FromArgb(52, 64, 84))
$form.Controls.Add($btnScan)

$btnManual = New-Btn "Enter IP / Pair" 518 106 104 28 ([System.Drawing.Color]::FromArgb(52, 64, 84))
$form.Controls.Add($btnManual)

$lblTvStatus = New-Object System.Windows.Forms.Label
$lblTvStatus.Text = $State.StatusText
$lblTvStatus.ForeColor = $State.StatusColor
$lblTvStatus.Location = New-Object System.Drawing.Point(24, 138)
$lblTvStatus.Size = New-Object System.Drawing.Size(598, 20)
$form.Controls.Add($lblTvStatus)

$lblPkgStatus = New-Object System.Windows.Forms.Label
$lblPkgStatus.Text = "Launcher status on selected TV: -"
$lblPkgStatus.ForeColor = [System.Drawing.Color]::FromArgb(156, 163, 175)
$lblPkgStatus.Location = New-Object System.Drawing.Point(24, 160)
$lblPkgStatus.Size = New-Object System.Drawing.Size(598, 20)
$form.Controls.Add($lblPkgStatus)

$lblCompatStatus = New-Object System.Windows.Forms.Label
$lblCompatStatus.Text = $State.CompatText
$lblCompatStatus.ForeColor = $State.CompatColor
$lblCompatStatus.Location = New-Object System.Drawing.Point(24, 182)
$lblCompatStatus.Size = New-Object System.Drawing.Size(598, 20)
$form.Controls.Add($lblCompatStatus)

$pnlHelp = New-Object System.Windows.Forms.Panel
$pnlHelp.Location = New-Object System.Drawing.Point(24, 208)
$pnlHelp.Size = New-Object System.Drawing.Size(598, 84)
$pnlHelp.BackColor = [System.Drawing.Color]::FromArgb(38, 33, 48)
$pnlHelp.Visible = $false
$lblHelp = New-Object System.Windows.Forms.Label
$lblHelp.Location = New-Object System.Drawing.Point(12, 8)
$lblHelp.Size = New-Object System.Drawing.Size(574, 70)
$lblHelp.ForeColor = [System.Drawing.Color]::FromArgb(253, 230, 138)
$lblHelp.Text = "No TV found yet? Make sure your TV is on the same Wi-Fi and Network Debugging is enabled (one-time):`n" +
                 "* On your TV: Settings -> Device Preferences -> About -> click 'Build' 7 times`n" +
                 "* Go back -> Developer Options -> enable 'USB / Network Debugging', then click [Scan Again]."
$pnlHelp.Controls.Add($lblHelp)
$form.Controls.Add($pnlHelp)

$lblStep2 = New-Object System.Windows.Forms.Label
$lblStep2.Text = "2. Default configuration before installing:"
$lblStep2.Font = New-Object System.Drawing.Font("Segoe UI Semibold", 10)
$lblStep2.Location = New-Object System.Drawing.Point(22, 212)
$lblStep2.AutoSize = $true
$form.Controls.Add($lblStep2)

$lblApkStatus = New-Object System.Windows.Forms.Label
$lblApkStatus.Text = $State.ApkLabel
$lblApkStatus.ForeColor = [System.Drawing.Color]::FromArgb(167, 243, 208)
$lblApkStatus.Location = New-Object System.Drawing.Point(24, 236)
$lblApkStatus.Size = New-Object System.Drawing.Size(598, 20)
$form.Controls.Add($lblApkStatus)

$lblLang = New-Object System.Windows.Forms.Label
$lblLang.Text = "Default launcher language:"
$lblLang.Location = New-Object System.Drawing.Point(24, 264)
$lblLang.AutoSize = $true
$lblLang.ForeColor = [System.Drawing.Color]::FromArgb(229, 231, 235)
$form.Controls.Add($lblLang)

$cmbLang = New-Object System.Windows.Forms.ComboBox
$cmbLang.DropDownStyle = [System.Windows.Forms.ComboBoxStyle]::DropDownList
$cmbLang.Location = New-Object System.Drawing.Point(198, 261)
$cmbLang.Width = 230
$cmbLang.BackColor = [System.Drawing.Color]::FromArgb(30, 36, 48)
$cmbLang.ForeColor = [System.Drawing.Color]::White
foreach ($item in @(
    [PSCustomObject]@{ Code = "";   Label = "Auto (match TV system language)" },
    [PSCustomObject]@{ Code = "en"; Label = "English (en)" },
    [PSCustomObject]@{ Code = "vi"; Label = "Vietnamese / Tieng Viet (vi)" },
    [PSCustomObject]@{ Code = "tr"; Label = "Turkish / Turkce (tr)" },
    [PSCustomObject]@{ Code = "de"; Label = "German / Deutsch (de)" },
    [PSCustomObject]@{ Code = "es"; Label = "Spanish / Espanol (es)" },
    [PSCustomObject]@{ Code = "fr"; Label = "French / Francais (fr)" },
    [PSCustomObject]@{ Code = "pt"; Label = "Portuguese (pt)" },
    [PSCustomObject]@{ Code = "ru"; Label = "Russian (ru)" }
)) {
    [void]$cmbLang.Items.Add($item)
}
$cmbLang.DisplayMember = "Label"
$cmbLang.SelectedIndex = 0
$form.Controls.Add($cmbLang)

$chkPermissions = New-Chk "Grant recommended permissions (Location, Continue Watching, Accessibility)" $true 24 294
$chkDefaultHome = New-Chk "Set tvOS Launcher as the default Home screen" $true 24 320
$chkSkipSetup = New-Chk "Skip initial setup wizard and open Home screen directly" $false 24 346
$chkDisableStock = New-Chk "Disable stock Google TV launcher (use only if Home button reverts)" $false 24 372
$form.Controls.AddRange(@($chkPermissions, $chkDefaultHome, $chkSkipSetup, $chkDisableStock))

$btnInstall = New-Btn "INSTALL ON SELECTED TV" 24 406 322 42 ([System.Drawing.Color]::FromArgb(37, 99, 235))
$btnInstall.Font = New-Object System.Drawing.Font("Segoe UI Semibold", 10.5)
$btnInstall.Enabled = $false
$form.Controls.Add($btnInstall)

$btnUninstall = New-Btn "UNINSTALL & RESTORE TV" 356 406 266 42 ([System.Drawing.Color]::FromArgb(185, 28, 28))
$btnUninstall.Font = New-Object System.Drawing.Font("Segoe UI Semibold", 10.5)
$btnUninstall.Enabled = $false
$form.Controls.Add($btnUninstall)

if ($IsUninstallMode) {
    $lblStep2.Visible = $false
    $lblApkStatus.Visible = $false
    $lblLang.Visible = $false
    $cmbLang.Visible = $false
    $chkPermissions.Visible = $false
    $chkDefaultHome.Visible = $false
    $chkSkipSetup.Visible = $false
    $chkDisableStock.Visible = $false
    $btnInstall.Visible = $false
    $btnUninstall.Location = New-Object System.Drawing.Point(24, 254)
    $btnUninstall.Width = 598
}

$lblRestoreInfo = New-Object System.Windows.Forms.Label
$lblRestoreInfo.Location = New-Object System.Drawing.Point(24, 214)
$lblRestoreInfo.Size = New-Object System.Drawing.Size(598, 36)
$lblRestoreInfo.ForeColor = [System.Drawing.Color]::FromArgb(209, 213, 219)
$lblRestoreInfo.Text = "Uninstall removes tvOS Launcher cleanly, restores Accessibility & Notification settings, re-enables any disabled stock TV launchers, and returns your TV to its original Home screen."
$lblRestoreInfo.Visible = $IsUninstallMode
$form.Controls.Add($lblRestoreInfo)

$progressBar = New-Object System.Windows.Forms.ProgressBar
$progressBar.Location = New-Object System.Drawing.Point(24, $(if ($IsUninstallMode) { 306 } else { 458 }))
$progressBar.Size = New-Object System.Drawing.Size(598, 16)
$form.Controls.Add($progressBar)

$txtLog = New-Object System.Windows.Forms.TextBox
$txtLog.Location = New-Object System.Drawing.Point(24, $(if ($IsUninstallMode) { 330 } else { 482 }))
$txtLog.Size = New-Object System.Drawing.Size(598, $(if ($IsUninstallMode) { 312 } else { 160 }))
$txtLog.Multiline = $true
$txtLog.ReadOnly = $true
$txtLog.ScrollBars = [System.Windows.Forms.ScrollBars]::Vertical
$txtLog.BackColor = [System.Drawing.Color]::FromArgb(11, 14, 20)
$txtLog.ForeColor = [System.Drawing.Color]::FromArgb(209, 213, 219)
$txtLog.Font = New-Object System.Drawing.Font("Consolas", 9)
$txtLog.BorderStyle = [System.Windows.Forms.BorderStyle]::FixedSingle
$form.Controls.Add($txtLog)

$lastHelp = $false
function Update-LayoutForHelp([bool]$show) {
    $pnlHelp.Visible = $show
    $shift = if ($show) { 92 } else { 0 }
    $form.SuspendLayout()
    if ($IsUninstallMode) {
        $lblRestoreInfo.Top = 214 + $shift
        $btnUninstall.Top = 254 + $shift
        $progressBar.Top = 306 + $shift
        $txtLog.Top = 330 + $shift
    } else {
        $base = 212 + $shift
        $lblStep2.Top = $base
        $lblApkStatus.Top = $base + 24
        $lblLang.Top = $base + 52
        $cmbLang.Top = $base + 49
        $chkPermissions.Top = $base + 82
        $chkDefaultHome.Top = $base + 108
        $chkSkipSetup.Top = $base + 134
        $chkDisableStock.Top = $base + 160
        $btnInstall.Top = $base + 194
        $btnUninstall.Top = $base + 194
        $progressBar.Top = $base + 246
        $txtLog.Top = $base + 270
    }
    $txtLog.Height = [Math]::Max(80, $form.ClientSize.Height - $txtLog.Top - 14)
    $form.ResumeLayout()
}

function Set-ConfigControlsEnabled([bool]$enabled) {
    $cmbLang.Enabled = $enabled
    $chkPermissions.Enabled = $enabled
    $chkDefaultHome.Enabled = $enabled
    $chkSkipSetup.Enabled = $enabled
    $chkDisableStock.Enabled = $enabled
}
Set-ConfigControlsEnabled $false

$WorkerFuncs = {
    function Log([string]$m) {
        $line = "[" + (Get-Date -Format "HH:mm:ss") + "] " + $m
        [System.Threading.Monitor]::Enter($State.Logs.SyncRoot)
        try { $State.Logs.Enqueue($line) } finally { [System.Threading.Monitor]::Exit($State.Logs.SyncRoot) }
    }

    function Invoke-Adb([string]$adb, [string]$argsLine, [int]$timeoutMs = 15000) {
        $psi = New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName = $adb
        $psi.Arguments = $argsLine
        $psi.UseShellExecute = $false
        $psi.RedirectStandardOutput = $true
        $psi.RedirectStandardError = $true
        $psi.CreateNoWindow = $true
        $p = [System.Diagnostics.Process]::Start($psi)
        $outTask = $p.StandardOutput.ReadToEndAsync()
        $errTask = $p.StandardError.ReadToEndAsync()
        if (-not $p.WaitForExit($timeoutMs)) {
            try { $p.Kill() } catch {}
            return "[timeout]"
        }
        return ($outTask.Result + "`n" + $errTask.Result)
    }

    function Ensure-Adb([string]$scriptDir, [string]$appDataDir) {
        if ($State.AdbPath -and (Test-Path $State.AdbPath)) { return $State.AdbPath }
        $candidates = @(
            (Join-Path $scriptDir "adb.exe"),
            (Join-Path $scriptDir "platform-tools\adb.exe"),
            (Join-Path $appDataDir "platform-tools\adb.exe"),
            (Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe")
        )
        foreach ($c in $candidates) {
            if (Test-Path $c) {
                Log "Using ADB: $c"
                $State.AdbPath = $c
                return $c
            }
        }
        $cmd = Get-Command adb.exe -ErrorAction SilentlyContinue
        if ($cmd -and (Test-Path $cmd.Source)) {
            Log "Using ADB from PATH: $($cmd.Source)"
            $State.AdbPath = $cmd.Source
            return $cmd.Source
        }

        Log "ADB not found locally. Downloading official Android Platform Tools (~6 MB)..."
        $State.StatusText = "Downloading Android Platform Tools (first run)..."
        $State.StatusColor = [System.Drawing.Color]::FromArgb(147, 197, 253)
        $zipPath = Join-Path $appDataDir "platform-tools.zip"
        try {
            $wc = New-Object System.Net.WebClient
            $wc.Headers.Add("User-Agent", "tvOS-TV-Installer/1.0")
            $wc.DownloadFile($PlatformToolsUrl, $zipPath)
            $ptDir = Join-Path $appDataDir "platform-tools"
            if (Test-Path $ptDir) { Remove-Item -Recurse -Force $ptDir }
            Add-Type -AssemblyName System.IO.Compression.FileSystem
            [System.IO.Compression.ZipFile]::ExtractToDirectory($zipPath, $appDataDir)
            Remove-Item -Force $zipPath -ErrorAction SilentlyContinue
            $dlAdb = Join-Path $ptDir "adb.exe"
            if (Test-Path $dlAdb) {
                Log "Downloaded and extracted ADB successfully."
                $State.AdbPath = $dlAdb
                return $dlAdb
            }
        } catch {
            Log "Failed to download ADB: $($_.Exception.Message)"
        }
        return $null
    }

    function Scan-LanPorts {
        $prefixes = New-Object System.Collections.Generic.List[string]
        foreach ($ni in [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
            if ($ni.OperationalStatus -ne [System.Net.NetworkInformation.OperationalStatus]::Up) { continue }
            if ($ni.NetworkInterfaceType -eq [System.Net.NetworkInformation.NetworkInterfaceType]::Loopback) { continue }
            $desc = ($ni.Description + "").ToLowerInvariant()
            if ($desc -match "virtual|vmware|vbox|hyper-v|wsl|loopback") { continue }
            $ipProps = $ni.GetIPProperties()
            if ($null -eq $ipProps.GatewayAddresses -or $ipProps.GatewayAddresses.Count -eq 0) { continue }
            foreach ($u in $ipProps.UnicastAddresses) {
                if ($u.Address.AddressFamily -ne [System.Net.Sockets.AddressFamily]::InterNetwork) { continue }
                $ip = $u.Address.ToString()
                if ($ip.StartsWith("169.254.")) { continue }
                $dot = $ip.LastIndexOf('.')
                if ($dot -gt 0) {
                    $pfx = $ip.Substring(0, $dot)
                    if (-not $prefixes.Contains($pfx)) { $prefixes.Add($pfx) }
                }
            }
        }

        $openHosts = New-Object System.Collections.Generic.List[string]
        foreach ($pfx in $prefixes) {
            Log "Scanning subnet $pfx.1-254 (ports 5555, 5070)..."
            $pool = [runspacefactory]::CreateRunspacePool(1, 64)
            $pool.Open()
            $jobs = @()
            $sb = {
                param($targetIp)
                $foundPorts = @()
                foreach ($port in @(5555, 5070)) {
                    $c = New-Object System.Net.Sockets.TcpClient
                    try {
                        $ar = $c.BeginConnect($targetIp, $port, $null, $null)
                        if ($ar.AsyncWaitHandle.WaitOne(240, $false) -and $c.Connected) {
                            $c.EndConnect($ar)
                            $foundPorts += "$targetIp`:$port"
                        }
                    } catch {}
                    finally { try { $c.Close() } catch {} }
                }
                return $foundPorts
            }
            for ($i = 1; $i -le 254; $i++) {
                $ps = [powershell]::Create()
                $ps.RunspacePool = $pool
                [void]$ps.AddScript($sb).AddArgument("$pfx.$i")
                $jobs += [PSCustomObject]@{ Pipe = $ps; Handle = $ps.BeginInvoke() }
            }
            foreach ($j in $jobs) {
                try {
                    $res = $j.Pipe.EndInvoke($j.Handle)
                    foreach ($r in $res) {
                        if ($r) { $openHosts.Add($r) }
                    }
                } catch {}
                finally { $j.Pipe.Dispose() }
            }
            $pool.Close()
            $pool.Dispose()
        }
        return $openHosts
    }

    function Ask-Ui([string]$title, [string]$msg, [string]$mode) {
        $State.PendingDialog = @{ Title = $title; Message = $msg; Mode = $mode; Result = $null; Done = $false }
        while (-not $State.PendingDialog.Done) {
            Start-Sleep -Milliseconds 120
        }
        $r = $State.PendingDialog.Result
        $State.PendingDialog = $null
        return $r
    }

    function Get-FreeDataMb([string]$adb, [string]$serial) {
        $dfOut = Invoke-Adb $adb "-s $serial shell df -k /data" 4000
        foreach ($line in ($dfOut -split "`r?`n")) {
            $t = $line.Trim()
            if (-not $t -or $t.StartsWith("Filesystem")) { continue }
            $cols = $t -split "\s+"
            if ($cols.Length -ge 4 -and $cols[3] -match "^\d+$") {
                return [int]([long]$cols[3] / 1024)
            }
            if ($t -match "(\d+(?:\.\d+)?)([GMK])\s+available") {
                $val = [double]$Matches[1]
                switch ($Matches[2]) {
                    "G" { return [int]($val * 1024) }
                    "M" { return [int]$val }
                    "K" { return [int]($val / 1024) }
                }
            }
        }
        return -1
    }

    function Preflight-TvCheck([string]$adb, [string]$serial) {
        $pmSys = (Invoke-Adb $adb "-s $serial shell pm path android" 5000).Trim()
        if ($pmSys -notmatch "package:") {
            return @{
                Level = "FAIL"; Blocked = $true
                Reason = "Android PackageManager did not respond (incompatible OS or still booting)."
                Text = "Compatibility: FAILED - Android PackageManager unavailable."
            }
        }

        $sdkRaw = (Invoke-Adb $adb "-s $serial shell getprop ro.build.version.sdk" 3000).Trim()
        $relRaw = (Invoke-Adb $adb "-s $serial shell getprop ro.build.version.release" 3000).Trim()
        $sdk = 0
        if (-not [int]::TryParse($sdkRaw, [ref]$sdk) -or $sdk -lt 23) {
            return @{
                Level = "FAIL"; Blocked = $true
                Reason = "tvOS Launcher requires Android 6.0+ (API 23+). Device reported Android $relRaw (API $sdkRaw)."
                Text = "Compatibility: INCOMPATIBLE - Android $relRaw (API $sdkRaw) < minimum API 23."
            }
        }

        $feats = Invoke-Adb $adb "-s $serial shell pm list features" 5000
        if ($feats -match "android\.hardware\.type\.watch") {
            return @{
                Level = "FAIL"; Blocked = $true
                Reason = "Smartwatch OS (Wear OS) is not supported."
                Text = "Compatibility: INCOMPATIBLE - Wear OS smartwatch detected."
            }
        }
        if ($feats -match "android\.hardware\.type\.automotive") {
            return @{
                Level = "FAIL"; Blocked = $true
                Reason = "Car head unit OS (Android Automotive) is not supported."
                Text = "Compatibility: INCOMPATIBLE - Android Automotive device detected."
            }
        }

        $freeMb = Get-FreeDataMb $adb $serial
        if ($freeMb -ge 0 -and $freeMb -lt 50) {
            return @{
                Level = "FAIL"; Blocked = $true
                Reason = "Free storage on /data is only $freeMb MB (at least 50 MB required)."
                Text = "Compatibility: INCOMPATIBLE - Low storage ($freeMb MB free < 50 MB)."
            }
        }

        $chars = (Invoke-Adb $adb "-s $serial shell getprop ro.build.characteristics" 3000).Trim().ToLowerInvariant()
        $abi = (Invoke-Adb $adb "-s $serial shell getprop ro.product.cpu.abi" 3000).Trim()
        $wmRaw = (Invoke-Adb $adb "-s $serial shell wm size" 3000).Trim()
        $resText = if ($wmRaw -match "(\d+x\d+)") { $Matches[1] } else { "unknown res" }
        $freeText = if ($freeMb -ge 0) { "$freeMb MB free" } else { "storage ok" }

        $hasTvFeat = ($feats -match "android\.software\.leanback") -or ($feats -match "android\.hardware\.type\.television") -or ($chars -match "\btv\b")
        $hasTel = ($feats -match "android\.hardware\.telephony")

        if ($hasTvFeat) {
            Log "Preflight PASS: Android $relRaw (API $sdk), TV/Leanback verified, $resText, ABI=$abi, $freeText."
            return @{
                Level = "PASS"; Blocked = $false
                Reason = ""
                Text = "Compatibility: PASS - Android $relRaw (API $sdk), Android TV ($resText, $freeText)"
            }
        }
        if ($hasTel) {
            Log "Preflight WARNING: Phone/Tablet features detected (telephony=true, no TV Leanback), Android $relRaw (API $sdk), $resText."
            return @{
                Level = "WARN_PHONE"; Blocked = $false
                Reason = "This device looks like a Phone or Tablet (telephony present, no Android TV Leanback feature; Android $relRaw, $resText). tvOS Launcher is designed for TVs."
                Text = "Compatibility: WARNING - Phone/Tablet detected (no TV Leanback; confirmation required)"
            }
        }

        Log "Preflight PASS (AOSP TV Box/Projector): Android $relRaw (API $sdk), $resText, ABI=$abi, $freeText."
        return @{
            Level = "PASS"; Blocked = $false
            Reason = ""
            Text = "Compatibility: PASS (AOSP TV Box / Projector) - Android $relRaw (API $sdk, $resText, $freeText)"
        }
    }

    function Check-LauncherStatus([string]$adb, [string]$serial) {
        $compat = Preflight-TvCheck $adb $serial
        $State.CompatLevel = $compat.Level
        $State.CompatReason = $compat.Reason
        $State.CompatBlocked = [bool]$compat.Blocked
        $State.CompatText = $compat.Text
        $State.CompatColor = switch ($compat.Level) {
            "PASS"       { [System.Drawing.Color]::FromArgb(134, 239, 172) }
            "WARN_PHONE" { [System.Drawing.Color]::FromArgb(253, 224, 71) }
            default      { [System.Drawing.Color]::Salmon }
        }
        $State.CompatUpdated = $true

        $pkgPath = (Invoke-Adb $adb "-s $serial shell pm path $PkgName" 4000).Trim()
        if ($pkgPath -match "package:") {
            $verLine = (Invoke-Adb $adb "-s $serial shell dumpsys package $PkgName" 5000) -split "`r?`n" | Where-Object { $_ -match "versionName=" } | Select-Object -First 1
            $ver = if ($verLine -match "versionName=([^\s]+)") { $Matches[1] } else { "installed" }
            $State.SelectedInstalled = $true
            $State.SelectedTvState = "Launcher status on this TV: Installed ($ver)"
        } else {
            $State.SelectedInstalled = $false
            $State.SelectedTvState = "Launcher status on this TV: Not installed yet"
        }
        $State.StateUpdated = $true
    }
}

$script:ActivePipe = $null
function Run-Async([scriptblock]$work) {
    if ($State.Busy) { return }
    $State.Busy = $true
    $rs = [runspacefactory]::CreateRunspace()
    $rs.Open()
    $rs.SessionStateProxy.SetVariable("State", $State)
    $rs.SessionStateProxy.SetVariable("ScriptDir", $ScriptDir)
    $rs.SessionStateProxy.SetVariable("AppDataDir", $AppDataDir)
    $rs.SessionStateProxy.SetVariable("PkgName", $PkgName)
    $rs.SessionStateProxy.SetVariable("GitHubReleaseApi", $GitHubReleaseApi)
    $rs.SessionStateProxy.SetVariable("PlatformToolsUrl", $PlatformToolsUrl)
    $rs.SessionStateProxy.SetVariable("StockLaunchers", $StockLaunchers)

    $ps = [powershell]::Create()
    $ps.Runspace = $rs
    [void]$ps.AddScript($WorkerFuncs.ToString() + "`n" + $work.ToString())
    $handle = $ps.BeginInvoke()
    $script:ActivePipe = [PSCustomObject]@{ Pipe = $ps; Runspace = $rs; Handle = $handle }
}

$StartDiscovery = {
    Run-Async {
        try {
            $State.StatusText = "Locating ADB & scanning Wi-Fi for Android TV..."
            $State.StatusColor = [System.Drawing.Color]::FromArgb(147, 197, 253)
            $State.Progress = 10
            $State.ShowHelp = $false
            $State.SelectedTvState = "Launcher status on selected TV: -"
            $State.SelectedInstalled = $false
            $State.StateUpdated = $true
            $State.CompatText = "Device compatibility: -"
            $State.CompatColor = [System.Drawing.Color]::FromArgb(156, 163, 175)
            $State.CompatBlocked = $false
            $State.CompatUpdated = $true

            $adb = Ensure-Adb $ScriptDir $AppDataDir
            if (-not $adb) {
                $State.StatusText = "Could not download ADB. Check internet connection and try again."
                $State.StatusColor = [System.Drawing.Color]::Salmon
                $State.Progress = 0
                return
            }

            $State.Progress = 35
            $open = Scan-LanPorts
            foreach ($hp in $open) {
                Log "Found open ADB port at $hp - connecting..."
                [void](Invoke-Adb $adb "connect $hp" 5000)
            }

            $State.Progress = 75
            $devOut = Invoke-Adb $adb "devices" 8000
            $list = New-Object System.Collections.Generic.List[object]
            foreach ($line in ($devOut -split "`r?`n")) {
                $t = $line.Trim()
                if (-not $t -or $t.StartsWith("List of devices") -or $t.StartsWith("*")) { continue }
                $parts = $t -split "\s+"
                if ($parts.Length -ge 2) {
                    $ser = $parts[0]
                    $st = $parts[1]
                    $disp = $ser
                    if ($st -eq "device") {
                        $mfg = (Invoke-Adb $adb "-s $ser shell getprop ro.product.manufacturer" 3000).Trim()
                        $mod = (Invoke-Adb $adb "-s $ser shell getprop ro.product.model" 3000).Trim()
                        $ver = (Invoke-Adb $adb "-s $ser shell getprop ro.build.version.release" 3000).Trim()
                        $name = ($mfg + " " + $mod).Trim()
                        if (-not $name) { $name = "Android TV" }
                        $disp = "$name - $ser" + $(if ($ver) { " (Android $ver)" } else { "" })
                    } elseif ($st -eq "unauthorized") {
                        $disp = "$ser (Waiting for 'Allow USB debugging' on TV screen!)"
                        Log "ACTION NEEDED ON TV: Press OK on 'Always allow from this computer' for $ser."
                    } else {
                        $disp = "$ser ($st)"
                    }
                    $list.Add([PSCustomObject]@{ Serial = $ser; Status = $st; Display = $disp })
                }
            }

            $State.Devices = $list.ToArray()
            $State.DevicesUpdated = $true
            if ($list.Count -eq 1) {
                $State.ShowHelp = $false
                $State.StatusText = "1 TV detected. Review options below, then click an action."
                $State.StatusColor = [System.Drawing.Color]::FromArgb(134, 239, 172)
                if ($list[0].Status -eq "device") {
                    Check-LauncherStatus $adb $list[0].Serial
                }
            } elseif ($list.Count -gt 1) {
                $State.ShowHelp = $false
                $State.StatusText = "Multiple TVs/ports detected ($($list.Count)). Choose the target IP/port above."
                $State.StatusColor = [System.Drawing.Color]::FromArgb(147, 197, 253)
            } else {
                $State.ShowHelp = $true
                $State.StatusText = "No TV with Network Debugging detected."
                $State.StatusColor = [System.Drawing.Color]::FromArgb(253, 224, 71)
            }
            $State.Progress = 0
        } catch {
            Log "Scan error: $($_.Exception.Message)"
        } finally {
            $State.Busy = $false
        }
    }
}

$cmbDevices.Add_SelectedIndexChanged({
    if ($State.Busy) { return }
    $sel = $cmbDevices.SelectedItem
    if (-not $sel -or -not $sel.Serial) {
        $State.SelectedTvState = "Launcher status on selected TV: Please choose a TV above."
        $State.SelectedInstalled = $false
        $State.StateUpdated = $true
        $State.CompatText = "Device compatibility: Select a TV above to run checks."
        $State.CompatColor = [System.Drawing.Color]::FromArgb(156, 163, 175)
        $State.CompatBlocked = $false
        $State.CompatUpdated = $true
        return
    }
    if ($sel.Status -ne "device") {
        $State.SelectedTvState = "Launcher status on $($sel.Serial): Confirm 'Allow debugging' on TV first."
        $State.SelectedInstalled = $false
        $State.StateUpdated = $true
        $State.CompatText = "Device compatibility: Waiting for authorization on TV."
        $State.CompatColor = [System.Drawing.Color]::FromArgb(253, 224, 71)
        $State.CompatBlocked = $false
        $State.CompatUpdated = $true
        return
    }
    $State.CheckTargetSerial = $sel.Serial
    Run-Async {
        try {
            Check-LauncherStatus $State.AdbPath $State.CheckTargetSerial
        } finally {
            $State.Busy = $false
        }
    }
})

$btnScan.Add_Click($StartDiscovery)

$btnManual.Add_Click({
    if ($State.Busy) { return }
    $dlg = New-Object System.Windows.Forms.Form
    $dlg.Text = "Manual Connect / Android 11+ Pair"
    $dlg.Size = New-Object System.Drawing.Size(430, 220)
    $dlg.StartPosition = [System.Windows.Forms.FormStartPosition]::CenterParent
    $dlg.BackColor = $form.BackColor
    $dlg.ForeColor = [System.Drawing.Color]::White
    $dlg.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::FixedDialog
    $dlg.MaximizeBox = $false
    $dlg.MinimizeBox = $false

    $l1 = New-Object System.Windows.Forms.Label
    $l1.Text = "TV IP:Port (e.g. 192.168.1.171 or 192.168.1.171:41235):"
    $l1.Location = New-Object System.Drawing.Point(16, 16)
    $l1.AutoSize = true
    $dlg.Controls.Add($l1)

    $tbAddr = New-Object System.Windows.Forms.TextBox
    $tbAddr.Location = New-Object System.Drawing.Point(16, 40)
    $tbAddr.Width = 380
    $dlg.Controls.Add($tbAddr)

    $l2 = New-Object System.Windows.Forms.Label
    $l2.Text = "6-digit pairing code (only for Android 11+ Wireless Debugging):"
    $l2.Location = New-Object System.Drawing.Point(16, 76)
    $l2.AutoSize = true
    $dlg.Controls.Add($l2)

    $tbCode = New-Object System.Windows.Forms.TextBox
    $tbCode.Location = New-Object System.Drawing.Point(16, 100)
    $tbCode.Width = 180
    $dlg.Controls.Add($tbCode)

    $ok = New-Btn "Connect" 296 138 100 28 ([System.Drawing.Color]::FromArgb(37, 99, 235))
    $ok.DialogResult = [System.Windows.Forms.DialogResult]::OK
    $dlg.Controls.Add($ok)
    $dlg.AcceptButton = $ok

    if ($dlg.ShowDialog($form) -eq [System.Windows.Forms.DialogResult]::OK) {
        $addr = $tbAddr.Text.Trim()
        $code = $tbCode.Text.Trim()
        if (-not $addr) { return }
        if (-not $addr.Contains(":")) { $addr = "$addr`:5555" }
        $State.ManualAddr = $addr
        $State.ManualCode = $code
        Run-Async {
            try {
                $adb = Ensure-Adb $ScriptDir $AppDataDir
                if (-not $adb) { return }
                if ($State.ManualCode) {
                    Log "Pairing with $($State.ManualAddr)..."
                    Log (Invoke-Adb $adb "pair $($State.ManualAddr) $($State.ManualCode)" 15000).Trim()
                } else {
                    Log "Connecting to $($State.ManualAddr)..."
                    Log (Invoke-Adb $adb "connect $($State.ManualAddr)" 8000).Trim()
                }
                $State.TriggerRescan = $true
            } finally {
                $State.Busy = $false
            }
        }
    }
})

$btnInstall.Add_Click({
    if ($State.Busy -or $cmbDevices.SelectedIndex -lt 0) { return }
    $sel = $cmbDevices.SelectedItem
    if (-not $sel -or -not $sel.Serial) { return }
    $State.SelectedSerial = $sel.Serial
    $State.SelectedStatus = $sel.Status
    $State.SelectedDisplay = $sel.Display
    $State.OptLang = if ($cmbLang.SelectedItem) { $cmbLang.SelectedItem.Code } else { "" }
    $State.OptPerms = $chkPermissions.Checked
    $State.OptHome = $chkDefaultHome.Checked
    $State.OptSkipSetup = $chkSkipSetup.Checked
    $State.OptDisableStock = $chkDisableStock.Checked

    Run-Async {
        try {
            $adb = $State.AdbPath
            $ser = $State.SelectedSerial
            Log "=== Starting installation on $($State.SelectedDisplay) ==="

            if ($State.SelectedStatus -eq "unauthorized") {
                $State.StatusText = "Please click 'Always allow' on your TV screen..."
                $State.StatusColor = [System.Drawing.Color]::FromArgb(253, 224, 71)
                [void](Invoke-Adb $adb "connect $ser" 5000)
                [void](Ask-Ui "Confirm on TV" "Check your TV screen for the 'Allow USB debugging?' prompt.`nSelect 'Always allow from this computer' and press OK on your remote, then click OK here." "Info")
            }

            $State.Progress = 8
            $State.StatusText = "Checking TV compatibility & requirements..."
            $State.StatusColor = [System.Drawing.Color]::FromArgb(147, 197, 253)
            $compat = Preflight-TvCheck $adb $ser
            $State.CompatLevel = $compat.Level
            $State.CompatReason = $compat.Reason
            $State.CompatBlocked = [bool]$compat.Blocked
            $State.CompatText = $compat.Text
            $State.CompatColor = switch ($compat.Level) {
                "PASS"       { [System.Drawing.Color]::FromArgb(134, 239, 172) }
                "WARN_PHONE" { [System.Drawing.Color]::FromArgb(253, 224, 71) }
                default      { [System.Drawing.Color]::Salmon }
            }
            $State.CompatUpdated = $true

            if ($compat.Level -eq "FAIL") {
                Log "BLOCKED: $($compat.Reason)"
                $State.StatusText = "Incompatible device - installation cancelled."
                $State.StatusColor = [System.Drawing.Color]::Salmon
                $State.Progress = 0
                [void](Ask-Ui "Incompatible Device" $compat.Reason "Info")
                return
            }
            if ($compat.Level -eq "WARN_PHONE") {
                $proceed = Ask-Ui "Non-TV Device Warning" ($compat.Reason + "`n`nContinue installing anyway?") "YesNo"
                if ($proceed -ne [System.Windows.Forms.DialogResult]::Yes) {
                    Log "Cancelled by user on non-TV warning."
                    $State.StatusText = "Cancelled - device is not an Android TV."
                    $State.StatusColor = [System.Drawing.Color]::FromArgb(253, 224, 71)
                    $State.Progress = 0
                    return
                }
            }

            $State.Progress = 15
            $State.StatusText = "Preparing APK package..."
            $State.StatusColor = [System.Drawing.Color]::FromArgb(147, 197, 253)

            $apk = $null
            foreach ($cand in @(
                (Join-Path $ScriptDir "tvos-home.apk"),
                (Join-Path $ScriptDir "..\..\build\tvos-home.apk")
            )) {
                if (Test-Path $cand) { $apk = (Resolve-Path $cand).Path; break }
            }
            if (-not $apk) {
                $any = Get-ChildItem -Path $ScriptDir -Filter "tvos*.apk" -File -ErrorAction SilentlyContinue | Select-Object -First 1
                if ($any) { $apk = $any.FullName }
            }
            if (-not $apk) {
                Log "Fetching latest release from GitHub..."
                [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
                $wc = New-Object System.Net.WebClient
                $wc.Headers.Add("User-Agent", "tvOS-TV-Installer/1.0")
                $wc.Encoding = [System.Text.Encoding]::UTF8
                $rel = $wc.DownloadString($GitHubReleaseApi) | ConvertFrom-Json
                $asset = $rel.assets | Where-Object { $_.name -like "*.apk" } | Select-Object -First 1
                if (-not $asset) {
                    $State.StatusText = "No APK asset found in latest release."
                    $State.StatusColor = [System.Drawing.Color]::Salmon
                    return
                }
                $dest = Join-Path $AppDataDir $asset.name
                Log "Downloading $($asset.name)..."
                $State.StatusText = "Downloading $($asset.name)..."
                $wc.DownloadFile($asset.browser_download_url, $dest)
                $apk = $dest
            }
            Log "Using APK: $apk"

            $State.Progress = 45
            $State.StatusText = "Installing tvOS Launcher onto TV..."
            $instOut = (Invoke-Adb $adb "-s $ser install -r `"$apk`"" 120000).Trim()
            Log $instOut

            if ($instOut -match "INSTALL_FAILED_UPDATE_INCOMPATIBLE|SIGNATURES") {
                $ans = Ask-Ui "Reinstall Required" "An older tvOS Launcher build with a different signing key is already installed (e.g. Release vs Debug).`nUninstall the old build and install the new one?" "YesNo"
                if ($ans -eq [System.Windows.Forms.DialogResult]::Yes) {
                    Log (Invoke-Adb $adb "-s $ser uninstall $PkgName" 20000).Trim()
                    $instOut = (Invoke-Adb $adb "-s $ser install -r `"$apk`"" 120000).Trim()
                    Log $instOut
                }
            }

            if ($instOut -notmatch "Success") {
                $State.StatusText = "APK installation failed - check log below."
                $State.StatusColor = [System.Drawing.Color]::Salmon
                return
            }

            if ($State.OptPerms) {
                $State.Progress = 65
                $State.StatusText = "Granting launcher permissions..."
                $perms = @(
                    "android.permission.WRITE_SECURE_SETTINGS",
                    "android.permission.DUMP",
                    "android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER",
                    "android.permission.READ_TV_LISTINGS",
                    "android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.ACCESS_COARSE_LOCATION",
                    "android.permission.MEDIA_CONTENT_CONTROL"
                )
                foreach ($p in $perms) { [void](Invoke-Adb $adb "-s $ser shell pm grant $PkgName $p" 4000) }
                [void](Invoke-Adb $adb "-s $ser shell appops set $PkgName GET_USAGE_STATS allow" 4000)
                [void](Invoke-Adb $adb "-s $ser shell appops set $PkgName ACCESS_RESTRICTED_SETTINGS allow" 4000)
                [void](Invoke-Adb $adb "-s $ser shell cmd notification allow_listener $PkgName/$PkgName.MediaWatchService" 4000)

                $curAcc = (Invoke-Adb $adb "-s $ser shell settings get secure enabled_accessibility_services" 4000).Trim()
                $ourAcc = "$PkgName/$PkgName.PowerService"
                $nextAcc = if ($curAcc -and $curAcc -ne "null") {
                    if ($curAcc.Contains($ourAcc)) { $curAcc } else { "$curAcc`:$ourAcc" }
                } else { $ourAcc }
                [void](Invoke-Adb $adb "-s $ser shell settings put secure enabled_accessibility_services `"$nextAcc`"" 4000)
                [void](Invoke-Adb $adb "-s $ser shell settings put secure accessibility_enabled 1" 4000)
                Log "Granted runtime permissions and enabled Accessibility service."
            }

            if ($State.OptHome) {
                $State.Progress = 82
                $State.StatusText = "Setting tvOS Launcher as default Home screen..."
                foreach ($cmd in @(
                    "cmd role add-role-holder --user 0 android.app.role.HOME $PkgName 1",
                    "cmd role add-role-holder --user 0 android.app.role.HOME $PkgName",
                    "cmd package set-home-activity --user 0 $PkgName/$PkgName.MainActivity",
                    "cmd package set-home-activity --user 0 $PkgName/.MainActivity",
                    "pm set-home-activity --user 0 $PkgName/$PkgName.MainActivity"
                )) {
                    [void](Invoke-Adb $adb "-s $ser shell $cmd" 4000)
                }
                if ($State.OptDisableStock) {
                    foreach ($st in @("com.google.android.tvlauncher", "com.google.android.apps.tv.launcherx")) {
                        $r = (Invoke-Adb $adb "-s $ser shell pm disable-user --user 0 $st" 4000).Trim()
                        if ($r) { Log $r }
                    }
                }
                Log "Configured default Home launcher."
            }

            $State.Progress = 92
            $langExtra = if ($State.OptLang) { "--es lang $($State.OptLang)" } else { "" }
            if ($State.OptSkipSetup) {
                $State.StatusText = "Applying language & opening Home screen..."
                if ($langExtra) {
                    [void](Invoke-Adb $adb "-s $ser shell am start -n $PkgName/.SetupActivity $langExtra" 6000)
                    Start-Sleep -Seconds 2
                }
                [void](Invoke-Adb $adb "-s $ser shell am start -S -n $PkgName/.SetupActivity --ez skip true" 6000)
                Start-Sleep -Milliseconds 600
                [void](Invoke-Adb $adb "-s $ser shell am start -n $PkgName/.MainActivity" 6000)
            } else {
                [void](Invoke-Adb $adb "-s $ser shell am start -n $PkgName/.SetupActivity $langExtra" 6000)
            }

            Check-LauncherStatus $adb $ser
            $State.Progress = 100
            $State.StatusText = "Done! tvOS Launcher is installed on your TV."
            $State.StatusColor = [System.Drawing.Color]::FromArgb(134, 239, 172)
            Log "=== INSTALL COMPLETE ==="
            [void](Ask-Ui "Success" "tvOS Launcher has been installed and configured on your TV!`nPress the Home button on your TV remote to enjoy." "Info")
        } catch {
            Log "Error: $($_.Exception.Message)"
            $State.StatusText = "Error: $($_.Exception.Message)"
            $State.StatusColor = [System.Drawing.Color]::Salmon
        } finally {
            $State.Busy = $false
        }
    }
})

$btnUninstall.Add_Click({
    if ($State.Busy -or $cmbDevices.SelectedIndex -lt 0) { return }
    $sel = $cmbDevices.SelectedItem
    if (-not $sel -or -not $sel.Serial) { return }

    $confirm = [System.Windows.Forms.MessageBox]::Show(
        $form,
        "Uninstall tvOS Launcher and restore $($sel.Display) to its original state?`n`n" +
        "This will:`n" +
        "1. Re-enable any disabled stock TV launchers.`n" +
        "2. Clear tvOS Launcher as default Home & restore Accessibility / Notification listeners.`n" +
        "3. Uninstall tvOS Launcher and open the stock Home screen.",
        "Confirm Uninstall & Restore",
        [System.Windows.Forms.MessageBoxButtons]::YesNo,
        [System.Windows.Forms.MessageBoxIcon]::Question)
    if ($confirm -ne [System.Windows.Forms.DialogResult]::Yes) { return }

    $State.SelectedSerial = $sel.Serial
    $State.SelectedStatus = $sel.Status
    $State.SelectedDisplay = $sel.Display

    Run-Async {
        try {
            $adb = $State.AdbPath
            $ser = $State.SelectedSerial
            Log "=== Starting uninstall & restore for $($State.SelectedDisplay) ==="

            if ($State.SelectedStatus -eq "unauthorized") {
                [void](Invoke-Adb $adb "connect $ser" 5000)
                [void](Ask-Ui "Confirm on TV" "Please accept 'Allow USB debugging' on your TV screen first, then click OK." "Info")
            }

            # 1. Re-enable any disabled stock launchers
            $State.Progress = 20
            $State.StatusText = "Re-enabling stock TV launchers (if disabled)..."
            $State.StatusColor = [System.Drawing.Color]::FromArgb(147, 197, 253)
            $disabledRaw = Invoke-Adb $adb "-s $ser shell pm list packages -d" 6000
            $restoredLaunchers = @()
            foreach ($line in ($disabledRaw -split "`r?`n")) {
                $t = $line.Trim()
                if ($t -match "^package:(.+)$") {
                    $p = $Matches[1].Trim()
                    if ($StockLaunchers -contains $p) {
                        $r = (Invoke-Adb $adb "-s $ser shell pm enable --user 0 $p" 4000).Trim()
                        Log "Restored launcher $p -> $r"
                        $restoredLaunchers += $p
                    }
                }
            }

            # 2. Clean Accessibility service without removing other apps' services
            $State.Progress = 40
            $State.StatusText = "Restoring Accessibility & Notification settings..."
            $curAcc = (Invoke-Adb $adb "-s $ser shell settings get secure enabled_accessibility_services" 4000).Trim()
            if ($curAcc -and $curAcc -ne "null") {
                $keptAcc = @()
                foreach ($part in ($curAcc -split ":")) {
                    $pt = $part.Trim()
                    if (-not $pt -or $pt -eq "null") { continue }
                    if ($pt -eq "$PkgName/$PkgName.PowerService" -or $pt -eq "$PkgName/.PowerService") { continue }
                    $keptAcc += $pt
                }
                $newAcc = ($keptAcc -join ":")
                [void](Invoke-Adb $adb "-s $ser shell settings put secure enabled_accessibility_services `"$newAcc`"" 4000)
                if (-not $newAcc) {
                    [void](Invoke-Adb $adb "-s $ser shell settings put secure accessibility_enabled 0" 4000)
                }
            }

            # 3. Clean Notification listener
            [void](Invoke-Adb $adb "-s $ser shell cmd notification disallow_listener $PkgName/$PkgName.MediaWatchService" 4000)
            $curNotif = (Invoke-Adb $adb "-s $ser shell settings get secure enabled_notification_listeners" 4000).Trim()
            if ($curNotif -and $curNotif -ne "null") {
                $keptNotif = @()
                foreach ($part in ($curNotif -split ":")) {
                    $pt = $part.Trim()
                    if (-not $pt -or $pt -eq "null") { continue }
                    if ($pt -eq "$PkgName/$PkgName.MediaWatchService" -or $pt -eq "$PkgName/.MediaWatchService") { continue }
                    $keptNotif += $pt
                }
                $newNotif = ($keptNotif -join ":")
                [void](Invoke-Adb $adb "-s $ser shell settings put secure enabled_notification_listeners `"$newNotif`"" 4000)
            }

            # 4. Clear default Home role & preferred Home activity, restore stock Home role if present
            $State.Progress = 60
            $State.StatusText = "Restoring default Home screen..."
            [void](Invoke-Adb $adb "-s $ser shell cmd role remove-role-holder --user 0 android.app.role.HOME $PkgName" 4000)
            [void](Invoke-Adb $adb "-s $ser shell cmd package clear-package-preferred-activities $PkgName" 4000)

            $installedRaw = Invoke-Adb $adb "-s $ser shell pm list packages" 6000
            foreach ($candHome in @("com.google.android.apps.tv.launcherx", "com.google.android.tvlauncher", "com.google.android.leanbacklauncher")) {
                if ($installedRaw -match "package:$([Regex]::Escape($candHome))\b") {
                    [void](Invoke-Adb $adb "-s $ser shell cmd role add-role-holder --user 0 android.app.role.HOME $candHome" 4000)
                    Log "Restored HOME role candidate: $candHome"
                    break
                }
            }

            # 5. Remove Device Admin if active & uninstall tvOS Launcher
            $State.Progress = 80
            $State.StatusText = "Uninstalling tvOS Launcher..."
            [void](Invoke-Adb $adb "-s $ser shell dpm remove-active-admin $PkgName/.SleepReceiver\`$Admin" 4000)
            $unOut = (Invoke-Adb $adb "-s $ser uninstall $PkgName" 20000).Trim()
            Log "Uninstall output: $unOut"

            # 6. Return TV to original Home screen
            $State.Progress = 95
            [void](Invoke-Adb $adb "-s $ser shell am start -a android.intent.action.MAIN -c android.intent.category.HOME" 6000)

            Check-LauncherStatus $adb $ser
            $State.Progress = 100
            $State.StatusText = "TV restored to its original state!"
            $State.StatusColor = [System.Drawing.Color]::FromArgb(134, 239, 172)
            Log "=== UNINSTALL & RESTORE COMPLETE ==="
            [void](Ask-Ui "Restored" "tvOS Launcher has been uninstalled and your TV has been restored to its original Home screen." "Info")
        } catch {
            Log "Error during restore: $($_.Exception.Message)"
            $State.StatusText = "Error: $($_.Exception.Message)"
            $State.StatusColor = [System.Drawing.Color]::Salmon
        } finally {
            $State.Busy = $false
        }
    }
})

$timer = New-Object System.Windows.Forms.Timer
$timer.Interval = 70
$timer.Add_Tick({
    [System.Threading.Monitor]::Enter($State.Logs.SyncRoot)
    try {
        while ($State.Logs.Count -gt 0) {
            $txtLog.AppendText($State.Logs.Dequeue() + "`r`n")
        }
    } finally {
        [System.Threading.Monitor]::Exit($State.Logs.SyncRoot)
    }

    if ($lblTvStatus.Text -ne $State.StatusText) { $lblTvStatus.Text = $State.StatusText }
    if ($lblTvStatus.ForeColor -ne $State.StatusColor) { $lblTvStatus.ForeColor = $State.StatusColor }
    if ($progressBar.Value -ne [int]$State.Progress) { $progressBar.Value = [Math]::Min(100, [Math]::Max(0, [int]$State.Progress)) }

    if ($State.ShowHelp -ne $lastHelp) {
        $lastHelp = [bool]$State.ShowHelp
        Update-LayoutForHelp $lastHelp
    }

    if ($State.DevicesUpdated) {
        $State.DevicesUpdated = $false
        $cmbDevices.Items.Clear()
        if ($State.Devices.Count -gt 1) {
            [void]$cmbDevices.Items.Add([PSCustomObject]@{ Serial = $null; Status = "placeholder"; Display = "-- Select TV IP / port ($($State.Devices.Count) found) --" })
        }
        foreach ($d in $State.Devices) {
            [void]$cmbDevices.Items.Add($d)
        }
        $cmbDevices.DisplayMember = "Display"
        if ($cmbDevices.Items.Count -gt 0) { $cmbDevices.SelectedIndex = 0 }
    }

    if ($State.StateUpdated) {
        $State.StateUpdated = $false
        $lblPkgStatus.Text = $State.SelectedTvState
        $lblPkgStatus.ForeColor = if ($State.SelectedInstalled) {
            [System.Drawing.Color]::FromArgb(167, 243, 208)
        } else {
            [System.Drawing.Color]::FromArgb(156, 163, 175)
        }
    }

    if ($State.CompatUpdated) {
        $State.CompatUpdated = $false
        $lblCompatStatus.Text = $State.CompatText
        $lblCompatStatus.ForeColor = $State.CompatColor
    }

    $b = [bool]$State.Busy
    $selItem = $cmbDevices.SelectedItem
    $hasSelectedTv = ($null -ne $selItem) -and (-not [string]::IsNullOrEmpty($selItem.Serial))

    $btnScan.Enabled = -not $b
    $btnManual.Enabled = -not $b
    $cmbDevices.Enabled = -not $b
    Set-ConfigControlsEnabled ((-not $b) -and $hasSelectedTv -and (-not $State.CompatBlocked))
    $btnInstall.Enabled = (-not $b) -and $hasSelectedTv -and (-not $State.CompatBlocked)
    $btnUninstall.Enabled = (-not $b) -and $hasSelectedTv

    if (-not $b -and $script:ActivePipe) {
        try {
            if ($script:ActivePipe.Handle.IsCompleted) {
                [void]$script:ActivePipe.Pipe.EndInvoke($script:ActivePipe.Handle)
                $script:ActivePipe.Pipe.Dispose()
                $script:ActivePipe.Runspace.Close()
                $script:ActivePipe.Runspace.Dispose()
                $script:ActivePipe = $null
            }
        } catch {}
    }

    if (-not $b -and $State.TriggerRescan) {
        $State.TriggerRescan = $false
        & $StartDiscovery
        return
    }

    if ($State.PendingDialog -and -not $State.PendingDialog.Done) {
        $pd = $State.PendingDialog
        $btns = if ($pd.Mode -eq "YesNo") { [System.Windows.Forms.MessageBoxButtons]::YesNo } else { [System.Windows.Forms.MessageBoxButtons]::OK }
        $ico = if ($pd.Mode -eq "YesNo") { [System.Windows.Forms.MessageBoxIcon]::Question } else { [System.Windows.Forms.MessageBoxIcon]::Information }
        $pd.Result = [System.Windows.Forms.MessageBox]::Show($form, $pd.Message, $pd.Title, $btns, $ico)
        $pd.Done = $true
    }

    if ($SelfTest -and -not $State.Busy -and $script:SelfTestStarted -and -not $State.PendingDialog) {
        $timer.Stop()
        [Console]::WriteLine("SELFTEST_MODE=" + $Mode)
        [Console]::WriteLine("SELFTEST_STATUS=" + $State.StatusText)
        [Console]::WriteLine("SELFTEST_ADB=" + $State.AdbPath)
        [Console]::WriteLine("SELFTEST_APK=" + $State.ApkLabel)
        [Console]::WriteLine("SELFTEST_DEVICES=" + $State.Devices.Count)
        foreach ($d in $State.Devices) { [Console]::WriteLine("SELFTEST_DEV=" + $d.Display) }
        $form.Close()
    }
})

$form.Add_Shown({
    $script:SelfTestStarted = $true
    $timer.Start()
    & $StartDiscovery
})

[void]$form.ShowDialog()
