# Zero-dependency self check: compile module sources against android.jar stub + tools/SelfCheck.java,
# then reflectively verify pure logic helpers. Exit code 0 = all pass.
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File tools\selfcheck.ps1

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$ws   = Split-Path -Parent $root

$jdk     = Join-Path $ws '.temp\libs\jdk17\jdk-17.0.2'
$android = Join-Path $ws '.temp\sdk\platforms\android-34\android.jar'
$libx    = Join-Path $root 'app\libs\libxposed-api-102.jar'
$src     = Join-Path $root 'app\src\main\java'
$check   = Join-Path $root 'tools\SelfCheck.java'
$out     = Join-Path $ws '.temp\selfcheck\out'

foreach ($p in @($jdk, $android, $libx, $src, $check)) {
    if (-not (Test-Path $p)) { throw "missing dependency: $p" }
}

if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force -Path $out | Out-Null

$javac = Join-Path $jdk 'bin\javac.exe'
$java  = Join-Path $jdk 'bin\java.exe'
$cp    = $android + ';' + $libx

$files = @(Get-ChildItem -Path $src -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$files += $check

& $javac -encoding UTF-8 -nowarn -Xlint:none -cp $cp -d $out @files 2>&1 | Out-Host
$javacCode = $LASTEXITCODE
if ($javacCode -ne 0) { throw "javac failed (exit $javacCode)" }

& $java '-Dfile.encoding=UTF-8' -cp ($out + ';' + $android + ';' + $libx) yc999g.tgxcheck.SelfCheck 2>&1 | Out-Host
$code = $LASTEXITCODE
Write-Host ("selfcheck exit code: " + $code)
exit $code
