# MK8 & Kiwi installer for Windows - irm https://mk8.tools/install.ps1 | iex
#
# Installs the MK8 platform at its latest release (a git tag vX.Y.Z) in ~/.mk8/platform, next to
# the package cache (~/.mk8/cache), builds Kiwi from its recipe on mk8.tools
# (jbang mk8 new kiwi kiwi -> ~/.mk8/platform/projects/kiwi) and adds two commands:
#   kiwi   start Kiwi (the same as: mk8 start kiwi)
#   mk8    the platform's command, from any folder (new, apps, recipes, onboard, health, ...)
# Running it again updates the platform to the newest release; Kiwi itself is kept.
#
# For tests and advanced use: MK8_HOME (default ~/.mk8), MK8_BIN (default ~/.kiwi/bin),
# MK8_NO_PATH=1 (leave PATH alone), MK8_REPO (default the MK8 repository on GitHub).

# Native commands (git, jbang) report on stderr; failures are checked through $LASTEXITCODE.
$ErrorActionPreference = "Continue"

function Fail($msg) { Write-Host $msg -ForegroundColor Red; throw $msg }

$repo     = if ($env:MK8_REPO) { $env:MK8_REPO } else { "https://github.com/gazolla/MK8.git" }
$mk8Home  = if ($env:MK8_HOME) { $env:MK8_HOME } else { Join-Path $env:USERPROFILE ".mk8" }
$binDir   = if ($env:MK8_BIN)  { $env:MK8_BIN }  else { Join-Path $env:USERPROFILE ".kiwi\bin" }
$platform = Join-Path $mk8Home "platform"
$app      = "kiwi"
$javaMin  = 26

Write-Host "Installing MK8 & Kiwi..." -ForegroundColor Cyan

# -- Prerequisites: Java 26+, JBang, git --------------------------------------
function Refresh-Path {
    $env:PATH = [Environment]::GetEnvironmentVariable("PATH", "Machine") + ";" +
                [Environment]::GetEnvironmentVariable("PATH", "User") + ";" + $env:PATH
}

function Java-Major {
    if (-not (Get-Command java -ErrorAction SilentlyContinue)) { return 0 }
    $line = (& cmd /c "java -version 2>&1" | Select-Object -First 1)
    if ($line -match 'version "(1\.)?(\d+)') { return [int]$Matches[2] }
    return 0
}

if ((Java-Major) -lt $javaMin) {
    if (-not (Get-Command winget -ErrorAction SilentlyContinue)) { Fail "Java $javaMin+ is required: install it from https://adoptium.net/temurin/releases/?version=$javaMin and run this again." }
    Write-Host "Installing Java $javaMin (Eclipse Temurin) with winget..." -ForegroundColor Yellow
    winget install --id "EclipseAdoptium.Temurin.$javaMin.JDK" -e --accept-package-agreements --accept-source-agreements
    Refresh-Path
    if ((Java-Major) -lt $javaMin) { Fail "Java $javaMin was installed, but this terminal does not see it yet: open a new terminal and run this again." }
}

if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
    if (-not (Get-Command winget -ErrorAction SilentlyContinue)) { Fail "git is required: install it from https://git-scm.com/ and run this again." }
    Write-Host "Installing git with winget..." -ForegroundColor Yellow
    winget install --id Git.Git -e --accept-package-agreements --accept-source-agreements
    Refresh-Path
    if (-not (Get-Command git -ErrorAction SilentlyContinue)) { Fail "git was installed, but this terminal does not see it yet: open a new terminal and run this again." }
}

# Installed before, in a terminal that has not seen the new PATH yet:
$jbangBin = Join-Path $env:USERPROFILE ".jbang\bin"
if (Test-Path (Join-Path $jbangBin "jbang.cmd")) { $env:PATH = "$jbangBin;$env:PATH" }
if (-not (Get-Command jbang -ErrorAction SilentlyContinue)) {
    Write-Host "Installing JBang..." -ForegroundColor Yellow
    Invoke-Expression "& { $(Invoke-RestMethod https://ps.jbang.dev) } app setup"
    $env:PATH = "$env:USERPROFILE\.jbang\bin;$env:PATH"
}

# -- An installation from before the platform/instance split ------------------
if (Test-Path (Join-Path $mk8Home ".git")) {
    Fail "An older MK8 installation is at $mk8Home (MK8 and Kiwi in one folder). To reinstall, move it away (or delete it), keeping what you want from its projects\Kiwi, and run this again."
}

# -- The platform at its latest release ---------------------------------------
$tags = & git ls-remote --tags --refs $repo "v*"
if ($LASTEXITCODE -ne 0) { Fail "Could not read the MK8 releases from $repo." }
$latest = $tags | ForEach-Object { ($_ -split "refs/tags/")[1] } |
          Where-Object { $_ -match '^v\d+\.\d+\.\d+$' } |
          Sort-Object { [version]$_.Substring(1) } | Select-Object -Last 1
if (-not $latest) { Fail "No MK8 release (tag vX.Y.Z) found in $repo." }

if (Test-Path (Join-Path $platform ".git")) {
    $dirty = & git -C $platform status --porcelain
    if ($dirty) { Fail "$platform has local changes: not updating it. Commit or undo them (git -C $platform status) and run this again." }
    $current = (& git -C $platform describe --tags --exact-match 2>$null)
    if ($current -eq $latest) {
        Write-Host "MK8 $latest is installed and up to date at $platform." -ForegroundColor Cyan
    } else {
        Write-Host "Updating MK8 $current -> $latest..." -ForegroundColor Cyan
        & git -C $platform fetch -q --tags origin
        if ($LASTEXITCODE -ne 0) { Fail "Could not fetch MK8 $latest." }
        & git -C $platform -c advice.detachedHead=false checkout -q $latest
        if ($LASTEXITCODE -ne 0) { Fail "Could not switch MK8 to $latest." }
    }
} elseif (Test-Path $platform) {
    Fail "$platform exists but is not an MK8 installation: move it away and run this again."
} else {
    Write-Host "Downloading MK8 $latest..." -ForegroundColor Cyan
    New-Item -ItemType Directory -Force -Path $mk8Home -ErrorAction Stop | Out-Null
    & git clone -q --no-checkout $repo $platform
    if ($LASTEXITCODE -ne 0) { Fail "Could not download MK8 $latest from $repo." }
    & git -C $platform -c advice.detachedHead=false checkout -q $latest
    if ($LASTEXITCODE -ne 0) { Fail "Could not switch MK8 to $latest." }
}

# -- Kiwi, from its recipe on mk8.tools ---------------------------------------
$appDir = Join-Path $platform "projects\$app"
if (Test-Path $appDir) {
    Write-Host "Kiwi is already at ${appDir}: kept as it is." -ForegroundColor Cyan
} else {
    Write-Host "Building Kiwi from its recipe on mk8.tools (a few minutes the first time)..." -ForegroundColor Cyan
    Push-Location $platform
    try { & jbang launcher\mk8.java new kiwi $app } finally { Pop-Location }
    if ($LASTEXITCODE -ne 0) { Fail "Kiwi could not be built (see above). Nothing was left half-done: run this again." }
}

# -- The commands: mk8 and kiwi -----------------------------------------------
# JBang's folder goes first on the commands' PATH: one installed just now may not be on a new
# window's PATH yet, and MK8 starts the kernel and every plugin through 'jbang'.
$jbangDir = Split-Path (Get-Command jbang.cmd -ErrorAction Stop | Select-Object -First 1).Source
New-Item -ItemType Directory -Force -Path $binDir -ErrorAction Stop | Out-Null
@"
@echo off
setlocal
set "PATH=$jbangDir;%PATH%"
pushd "$platform" >nul
call jbang launcher\mk8.java %*
set rc=%ERRORLEVEL%
popd >nul
exit /b %rc%
"@ | Set-Content -Path (Join-Path $binDir "mk8.cmd") -Encoding ASCII -ErrorAction Stop
@"
@echo off
call "%~dp0mk8.cmd" start $app %*
"@ | Set-Content -Path (Join-Path $binDir "kiwi.cmd") -Encoding ASCII -ErrorAction Stop

if (-not $env:MK8_NO_PATH) {
    $userPath = [Environment]::GetEnvironmentVariable("PATH", "User")
    if (($userPath -split ";") -notcontains $binDir) {
        [Environment]::SetEnvironmentVariable("PATH", "$binDir;$userPath", "User")
    }
    if (($env:PATH -split ";") -notcontains $binDir) { $env:PATH = "$binDir;$env:PATH" }
}

Write-Host ""
Write-Host "Kiwi is ready ($appDir, MK8 $latest)." -ForegroundColor Green
Write-Host "  kiwi            start Kiwi"
Write-Host "  mk8 onboard kiwi   keys and setup again    mk8 apps / mk8 recipes / mk8 help"
Write-Host "Run this installer again to update MK8."
