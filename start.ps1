# Started by Start.bat: installs what's missing (after asking), then opens the gphotos-freer menu.
# Everything Python needs goes into .venv in this folder; your photos and sign-ins go into work.
param([switch]$CheckOnly)   # only report what's missing
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

function Update-Path {
    # Programs installed a moment ago aren't on this window's PATH yet.
    $env:Path = (@($env:Path, [Environment]::GetEnvironmentVariable("Path", "Machine"),
                   [Environment]::GetEnvironmentVariable("Path", "User")) -join ";")
}

function Find-Python {
    # Try each one for real: Windows ships a fake python.exe that only opens the Store.
    $found = @()
    foreach ($name in "py", "python") {
        $found += @(Get-Command $name -All -CommandType Application -ErrorAction SilentlyContinue | ForEach-Object { $_.Source })
    }
    $found += @(Get-ChildItem "$env:LOCALAPPDATA\Programs\Python\Python3*\python.exe", "$env:ProgramFiles\Python3*\python.exe" `
                -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
    foreach ($exe in $found) {
        try {
            $real = & $exe -c "import sys; print(sys.executable if sys.version_info >= (3, 10) else '')" 2>$null
            if ($LASTEXITCODE -eq 0 -and $real) { return "$real".Trim() }
        } catch {}
    }
}

function Test-Browser {
    foreach ($p in "$env:ProgramFiles\Google\Chrome\Application\chrome.exe",
                   "${env:ProgramFiles(x86)}\Google\Chrome\Application\chrome.exe",
                   "$env:LOCALAPPDATA\Google\Chrome\Application\chrome.exe",
                   "${env:ProgramFiles(x86)}\Microsoft\Edge\Application\msedge.exe",
                   "$env:ProgramFiles\Microsoft\Edge\Application\msedge.exe") {
        if (Test-Path $p) { return $true }
    }
    return $false
}

function Get-Missing {
    $m = @()
    if (-not (Find-Python)) { $m += @{ Name = "Python"; Id = "Python.Python.3.13" } }
    if (-not (Get-Command exiftool -ErrorAction SilentlyContinue)) { $m += @{ Name = "ExifTool (reads and writes photo dates)"; Id = "OliverBetz.ExifTool" } }
    if (-not (Test-Browser)) { $m += @{ Name = "Google Chrome"; Id = "Google.Chrome" } }
    return ,$m
}

function Stop-Here($msg) { Write-Host "`n$msg" -ForegroundColor Yellow; exit 1 }

Update-Path
$missing = Get-Missing
if ($CheckOnly) {
    Write-Host "Python: $(Find-Python)"
    Write-Host "Missing: $(if ($missing.Count) { ($missing | ForEach-Object { $_.Name }) -join ', ' } else { 'nothing' })"
    exit 0
}

if ($missing.Count) {
    Write-Host "`nThis tool needs a few free programs that aren't on this PC yet:"
    $missing | ForEach-Object { Write-Host "  - $($_.Name)" }
    if (-not (Get-Command winget -ErrorAction SilentlyContinue)) {
        Stop-Here "Windows' own installer (winget) isn't here. Install 'App Installer' from the Microsoft Store, then double-click Start.bat again."
    }
    Write-Host "Installing them also accepts their licence terms."
    if ((Read-Host "Install them now? [Y/n]") -match '^\s*n') { Stop-Here "Nothing was installed." }
    foreach ($p in $missing) {
        Write-Host "`nInstalling $($p.Name)..." -ForegroundColor Cyan
        winget install --id $p.Id --exact --source winget --accept-package-agreements --accept-source-agreements
    }
    Update-Path
    $missing = Get-Missing
    if ($missing.Count) {
        Stop-Here ("Still missing: " + (($missing | ForEach-Object { $_.Name }) -join ", ") + ". Restart the PC and double-click Start.bat again.")
    }
}

$venv = Join-Path $PSScriptRoot ".venv"
$py = Join-Path $venv "Scripts\python.exe"
$stamp = Join-Path $venv "installed.txt"    # what was installed, so a newer pyproject.toml reinstalls
$want = (Get-FileHash (Join-Path $PSScriptRoot "pyproject.toml")).Hash
if (-not (Test-Path $stamp) -or (Get-Content $stamp -TotalCount 1) -ne $want) {
    Write-Host "`nSetting up the tool (first time only, a minute or two)..." -ForegroundColor Cyan
    if (-not (Test-Path $py)) {
        & (Find-Python) -m venv $venv
        if ($LASTEXITCODE -ne 0) { Stop-Here "Couldn't set up Python here. See the message above." }
    }
    & $py -m pip install --quiet --disable-pip-version-check -e $PSScriptRoot
    if ($LASTEXITCODE -ne 0) { Stop-Here "Couldn't download the tool's parts. Check your internet and double-click Start.bat again." }
    Set-Content $stamp $want
}

$env:GPHOTOS_FREER_LAUNCHER = "1"   # lets the menu offer updates
& $py -m gphotos_freer
if ($LASTEXITCODE -ne 77) { exit $LASTEXITCODE }

# 77: the user picked Update. The installer updates this folder, then opens the new version.
$env:GPHOTOS_FREER_DIR = $PSScriptRoot
try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
    $installer = Invoke-RestMethod "https://raw.githubusercontent.com/PizzaSpark/gphotos-freer/main/install.ps1" -UseBasicParsing
} catch { Stop-Here "Couldn't download the update. Check your internet and try again. Nothing was changed." }
Invoke-Expression $installer
