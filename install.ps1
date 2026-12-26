# Installs or updates gphotos-freer, then opens it. Paste this into PowerShell:
#   irm https://raw.githubusercontent.com/PizzaSpark/gphotos-freer/main/install.ps1 | iex
#
# Goes into %LOCALAPPDATA%\gphotos-freer (set $env:GPHOTOS_FREER_DIR first to use another folder).
# Running it again updates the program and leaves your sign-ins, scans and progress (work) alone.
# The first time, it offers to copy those from an older zip copy. The older copy is never changed.
#
# This runs inside the user's own PowerShell window: never use "exit" here, it would close it.
& {
    $ErrorActionPreference = "Stop"
    $ProgressPreference = "SilentlyContinue"   # the progress bar makes downloads much slower
    $ZipUrl = "https://github.com/PizzaSpark/gphotos-freer/archive/refs/heads/main.zip"
    $ProgramItems = "gphotos_freer", "pyproject.toml", "start.ps1", "Start.bat", "README.md", "LICENSE"

    function Get-SearchFolders {
        $downloads = (New-Object -ComObject Shell.Application).NameSpace("shell:Downloads").Self.Path
        @($downloads, [Environment]::GetFolderPath("Desktop"), [Environment]::GetFolderPath("MyDocuments"))
    }

    function Get-ShortcutFolder { [Environment]::GetFolderPath("Programs") }

    function Test-SavedData($folder) {
        foreach ($n in "accounts", "gp_auth.txt", "space-scan.json", "browser-profile") {
            if (Test-Path -LiteralPath (Join-Path $folder "work\$n")) { return $true }
        }
        return $false
    }

    function Test-Running($folder) {
        # The tool runs from the .venv in its own folder.
        $venv = (Join-Path $folder ".venv") + "\"
        return [bool](Get-Process python*, gphotos-freer* -ErrorAction SilentlyContinue |
            Where-Object { $_.Path -and $_.Path.StartsWith($venv, [StringComparison]::OrdinalIgnoreCase) })
    }

    function Test-BrowserOpen($folder) {
        # Chrome keeps this file locked while the tool's Chrome window is open.
        $lock = Join-Path $folder "work\browser-profile\lockfile"
        if (-not (Test-Path -LiteralPath $lock)) { return $false }
        try { [IO.File]::Open($lock, "Open", "ReadWrite", "None").Close(); return $false } catch { return $true }
    }

    function Find-OldCopies($dest) {
        $found = @()
        foreach ($root in (Get-SearchFolders | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | Select-Object -Unique)) {
            $found += @(Get-ChildItem -LiteralPath $root -Directory -Recurse -Depth 4 -Filter "gphotos_freer" -ErrorAction SilentlyContinue |
                ForEach-Object { $_.Parent.FullName })
        }
        $found | Select-Object -Unique | Where-Object { $_ -ne $dest -and (Test-SavedData $_) } |
            Sort-Object { (Get-Item -LiteralPath (Join-Path $_ "work")).LastWriteTime } -Descending
    }

    function Select-OldCopy($dest) {
        Write-Host "`nLooking for an older copy in Downloads, Desktop and Documents..."
        $old = @(Find-OldCopies $dest)
        if ($old.Count -eq 1) {
            Write-Host "Found one: $($old[0])"
            if ((Read-Host "Copy its sign-ins and progress to the new install? [Y/n]") -match '^\s*n') { return $null }
            return $old[0]
        }
        if ($old.Count) {
            Write-Host "Found more than one, last used first:"
            for ($i = 0; $i -lt $old.Count; $i++) { Write-Host "  $($i + 1). $($old[$i])" }
            while ($true) {
                $a = (Read-Host "Copy sign-ins and progress from which one? [1, or 0 for none]").Trim()
                if (-not $a) { $a = "1" }
                if ($a -eq "0") { return $null }
                if ($a -match '^\d{1,3}$' -and [int]$a -le $old.Count) { return $old[[int]$a - 1] }
            }
        }
        while ($true) {
            $a = (Read-Host "None found. If you have one somewhere else, paste its folder here (or just press Enter)").Trim().Trim('"')
            if (-not $a) { return $null }
            # The zip makes a folder inside a folder, so look one level down too.
            $tries = @($a)
            if (Test-Path -LiteralPath $a) { $tries += @(Get-ChildItem -LiteralPath $a -Directory | ForEach-Object { $_.FullName }) }
            foreach ($t in $tries) { if (Test-SavedData $t) { return (Get-Item -LiteralPath $t).FullName } }
            Write-Host "No saved sign-ins or progress in there."
        }
    }

    function Copy-SavedData($old, $dest) {
        while ((Test-Running $old) -or (Test-BrowserOpen $old)) {
            $null = Read-Host "Close the old copy and its Chrome window, then press Enter"
        }
        $from = Join-Path $old "work"
        $size = (Get-ChildItem -LiteralPath $from -Recurse -File -Force -ErrorAction SilentlyContinue | Measure-Object Length -Sum).Sum
        $free = (New-Object IO.DriveInfo ([IO.Path]::GetPathRoot($dest))).AvailableFreeSpace
        if ($size + 1GB -gt $free) {
            throw ("Copying the old data needs about {0:N1} GB free, but there's {1:N1} GB. Free up space and run this again, or finish what you started in the old copy first." -f (($size + 1GB) / 1GB), ($free / 1GB))
        }
        Write-Host ("Copying {0:N0} MB..." -f ($size / 1MB))
        # Copied under another name first, so a copy that stops halfway is never used.
        $tmp = Join-Path $dest "work.copying"
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Recurse -Force }
        $null = robocopy $from $tmp /E /R:2 /W:1 /XD "Cache" "Code Cache" "GPUCache" /XF "lockfile"
        if ($LASTEXITCODE -ge 8) { throw "Couldn't copy everything from $from. Nothing in it was changed. Run this again to retry." }
        $work = Join-Path $dest "work"
        if (Test-Path -LiteralPath $work) { Remove-Item -LiteralPath $work -Recurse -Force }   # has no saved data (checked before)
        Move-Item -LiteralPath $tmp $work
        Write-Host "Copied. The old copy wasn't changed. Once this one works, you can delete it:" -ForegroundColor Green
        Write-Host "  $old"
        Write-Host "  (it still holds your sign-in, so don't share it)"
    }

    function Install-Program($dest) {
        $tmp = Join-Path $dest ".update"
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Recurse -Force }
        $null = New-Item -ItemType Directory -Force (Join-Path $tmp "old")
        try {
            $zip = Join-Path $tmp "main.zip"
            Invoke-WebRequest $ZipUrl -OutFile $zip -UseBasicParsing
            Expand-Archive -LiteralPath $zip -DestinationPath (Join-Path $tmp "new")
            $new = (Get-ChildItem -LiteralPath (Join-Path $tmp "new") -Directory | Select-Object -First 1).FullName
            foreach ($n in "gphotos_freer\__main__.py", "pyproject.toml", "start.ps1", "Start.bat") {
                if (-not $new -or -not (Test-Path -LiteralPath (Join-Path $new $n))) { throw "The download is incomplete. Run this again to retry." }
            }
            # Put the old files back if anything goes wrong halfway.
            $moved = @(); $added = @()
            try {
                foreach ($n in $ProgramItems) {
                    $target = Join-Path $dest $n
                    if (Test-Path -LiteralPath $target) { Move-Item -LiteralPath $target (Join-Path $tmp "old\$n"); $moved += $n }
                    if (Test-Path -LiteralPath (Join-Path $new $n)) { $added += $n; Move-Item -LiteralPath (Join-Path $new $n) $target }
                }
            } catch {
                foreach ($n in $added) { Remove-Item -LiteralPath (Join-Path $dest $n) -Recurse -Force -ErrorAction SilentlyContinue }
                foreach ($n in $moved) { Move-Item -LiteralPath (Join-Path $tmp "old\$n") (Join-Path $dest $n) }
                throw
            }
        } finally {
            Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
        }
    }

    function Add-Shortcut($dest) {
        $s = (New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path (Get-ShortcutFolder) "gphotos-freer.lnk"))
        $s.TargetPath = Join-Path $dest "Start.bat"
        $s.WorkingDirectory = $dest
        $s.Save()
    }

    try {
        [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
        $dest = if ($env:GPHOTOS_FREER_DIR) { $env:GPHOTOS_FREER_DIR } else { Join-Path $env:LOCALAPPDATA "gphotos-freer" }
        $dest = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($dest).TrimEnd("\")
        if (Test-Path -LiteralPath (Join-Path $dest ".git")) { throw "$dest is a git clone. Update it with: git pull" }
        if (Test-Running $dest) { throw "gphotos-freer is open. Close it, then run this again." }

        $update = Test-Path -LiteralPath (Join-Path $dest "gphotos_freer")
        Write-Host "`n$(if ($update) { 'Updating' } else { 'Installing' }) gphotos-freer in $dest" -ForegroundColor Cyan
        Install-Program $dest
        if (-not (Test-SavedData $dest)) {
            $old = Select-OldCopy $dest
            if ($old) { Copy-SavedData $old $dest }
        }
        try { Add-Shortcut $dest } catch { Write-Host "Couldn't add it to the Start menu. Open it with $dest\Start.bat" -ForegroundColor Yellow }
        Write-Host "`nReady. Next time, open gphotos-freer from the Start menu. To update, run this command again." -ForegroundColor Green
    } catch {
        Write-Host "`n$($_.Exception.Message)" -ForegroundColor Yellow
        return
    }
    powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $dest "start.ps1")
}
