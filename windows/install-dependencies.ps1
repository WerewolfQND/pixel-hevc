# pixel-hevc: installs / updates Python (newest 3.x), FFmpeg (gyan.dev full build) and ExifTool via winget.
# Safe to run again: already-installed packages are upgraded if a newer version exists, otherwise left alone.
#   -Check   only show what is installed and what would be done, change nothing
param([switch]$Check)
$ErrorActionPreference = "Continue"

function Write-Step($t) { Write-Host "`n== $t" -ForegroundColor Cyan }

if (-not (Get-Command winget -ErrorAction SilentlyContinue)) {
    Write-Host "winget not found. Install 'App Installer' from the Microsoft Store, then run this again." -ForegroundColor Red
    exit 1
}
$q = @("--accept-source-agreements", "--disable-interactivity")          # for search / list
$agree = $q + @("--accept-package-agreements")                         # for install / upgrade

# newest Python.Python.3.x available in winget
$py = (winget search --id Python.Python.3 --source winget @q 2>$null) |
    Select-String -Pattern 'Python\.Python\.3\.(\d+)\b' -AllMatches |
    ForEach-Object { $_.Matches } | ForEach-Object { [int]$_.Groups[1].Value } |
    Sort-Object -Unique | Select-Object -Last 1
$pyId = if ($py) { "Python.Python.3.$py" } else { "Python.Python.3.13" }

$packages = @(
    @{ Id = $pyId;                Name = "Python ($pyId)" },
    @{ Id = "Gyan.FFmpeg";        Name = "FFmpeg (full build: libx265, libdav1d)" },
    @{ Id = "OliverBetz.ExifTool"; Name = "ExifTool" }
)

foreach ($p in $packages) {
    Write-Step $p.Name
    $installed = (winget list --id $p.Id -e --source winget @q 2>$null) -match [regex]::Escape($p.Id)
    if ($Check) {
        Write-Host ($(if ($installed) { "installed -> would upgrade if newer: $($p.Id)" } else { "not installed -> would install: $($p.Id)" }))
        continue
    }
    if ($installed) {
        winget upgrade --id $p.Id -e --source winget --silent @agree
        if ($LASTEXITCODE -ne 0) { Write-Host "Already up to date (or no upgrade available)." }
    } else {
        winget install --id $p.Id -e --source winget --silent @agree
    }
}

# refresh PATH for this window so the checks below see fresh installs
$env:Path = [Environment]::GetEnvironmentVariable("Path", "Machine") + ";" + [Environment]::GetEnvironmentVariable("Path", "User")

Write-Step "Check"
$ok = $true
foreach ($c in @(@("py", "-3", "--version"), @("ffmpeg", "-hide_banner", "-version"), @("exiftool", "-ver"))) {
    if (Get-Command $c[0] -ErrorAction SilentlyContinue) {
        $out = & $c[0] $c[1..($c.Count - 1)] 2>&1 | Select-Object -First 1
        Write-Host ("{0,-9} {1}" -f $c[0], $out)
    } else {
        Write-Host ("{0,-9} NOT FOUND" -f $c[0]) -ForegroundColor Yellow; $ok = $false
    }
}
if (Get-Command ffmpeg -ErrorAction SilentlyContinue) {
    $enc = ffmpeg -hide_banner -encoders 2>$null | Out-String
    $dec = ffmpeg -hide_banner -decoders 2>$null | Out-String
    if ($enc -notmatch "libx265") { Write-Host "ffmpeg has no libx265 encoder" -ForegroundColor Yellow; $ok = $false }
    if ($dec -notmatch "libdav1d|av1") { Write-Host "ffmpeg has no AV1 decoder" -ForegroundColor Yellow; $ok = $false }
}
if ($ok) { Write-Host "`nAll set. If a command was NOT FOUND before, close and reopen the window (PATH update)." -ForegroundColor Green }
else { Write-Host "`nSomething is missing. Close and reopen this window (PATH update) and run this again." -ForegroundColor Yellow }
