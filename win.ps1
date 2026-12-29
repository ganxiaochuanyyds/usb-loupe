$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$cargo = Get-Content -Raw -Encoding UTF8 "Cargo.toml"
if ($cargo -notmatch '(?m)^version\s*=\s*"([^"]+)"') {
  throw "Cannot read version from Cargo.toml"
}
$ver = $Matches[1]

cargo build --locked --release --bin loupe

$outDir = Join-Path $PSScriptRoot "out"
$stage = Join-Path $outDir "Loupe-$ver-Windows-x64"
$zipName = "Loupe-$ver-Windows-x64.zip"
$zipPath = Join-Path $outDir $zipName
$shaPath = "$zipPath.sha256"

if (Test-Path $stage) { Remove-Item -Recurse -Force $stage }
if (Test-Path $zipPath) { Remove-Item -Force $zipPath }
New-Item -ItemType Directory -Force -Path $stage | Out-Null

Copy-Item (Join-Path $PSScriptRoot "target\release\loupe.exe") (Join-Path $stage "loupe.exe")

@"
微镜 Loupe v$ver (Windows x64 便携版)

使用说明：
1. 将压缩包完整解压后，双击 loupe.exe 启动（Windows 10/11 已内置 WebView2 运行时）。
2. 点击「扫码配对」，用安卓拍摄端扫码即可在同一局域网内加密直连。
3. 拍照默认保存到 %USERPROFILE%\Pictures\微镜 并自动复制到剪贴板。
4. AI MCP 接入：先启动 loupe.exe，再在 MCP 客户端将 command 指向 loupe.exe 绝对路径，参数为 ["--mcp"]。
5. 首次运行时若 Windows Defender SmartScreen 提示未知发布者，点击「更多信息 -> 仍要运行」即可。
"@ | Set-Content -Encoding UTF8 (Join-Path $stage "README-Windows.txt")

Compress-Archive -Path (Join-Path $stage "*") -DestinationPath $zipPath -CompressionLevel Optimal

$hash = (Get-FileHash -Algorithm SHA256 $zipPath).Hash.ToLowerInvariant()
"$hash  $zipName" | Set-Content -Encoding ASCII $shaPath

Write-Host "Built $zipPath"
Get-Content $shaPath
