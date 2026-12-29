$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$cargo = Get-Content -Raw -Encoding UTF8 "Cargo.toml"
if ($cargo -notmatch '(?m)^version\s*=\s*"([^"]+)"') {
  throw "Cannot read version from Cargo.toml"
}
$ver = $Matches[1]

cargo build --locked --release --bin loupe

$isccCandidates = @(
  "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
  "${env:ProgramFiles}\Inno Setup 6\ISCC.exe"
)
$iscc = $isccCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $iscc) {
  $cmd = Get-Command iscc -ErrorAction SilentlyContinue
  if ($cmd) { $iscc = $cmd.Source }
}
if (-not $iscc) {
  throw "Inno Setup 6 (ISCC.exe) not found. Install Inno Setup 6 (e.g. choco install innosetup -y)."
}

$innoDir = Split-Path -Parent $iscc
$zhIsl = Join-Path $innoDir "Languages\ChineseSimplified.isl"
$isccArgs = @("/DMyAppVersion=$ver")
if (Test-Path $zhIsl) {
  $isccArgs += "/DHasZhCn=1"
}
$isccArgs += "win-setup.iss"

$outDir = Join-Path $PSScriptRoot "out"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

& $iscc @isccArgs
if ($LASTEXITCODE -ne 0) {
  throw "ISCC.exe failed with exit code $LASTEXITCODE"
}

$setupName = "Loupe-$ver-Windows-x64-Setup.exe"
$setupPath = Join-Path $outDir $setupName
$shaPath = "$setupPath.sha256"

if (-not (Test-Path $setupPath)) {
  throw "Expected installer not found: $setupPath"
}

$hash = (Get-FileHash -Algorithm SHA256 $setupPath).Hash.ToLowerInvariant()
"$hash  $setupName" | Set-Content -Encoding ASCII $shaPath

Write-Host "Built $setupPath"
Get-Content $shaPath
