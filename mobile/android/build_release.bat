@echo off
chcp 65001 >nul
setlocal EnableExtensions
cd /d "%~dp0"
title 一键打包 XXT助手 Android 发行版（主包 + 4个插件）

if not exist "%~dp0gradlew.bat" (
    echo [错误] 未找到 gradlew.bat，请确认脚本位于 mobile\android 目录下。
    pause
    exit /b 1
)

echo ========================================================
echo   XXT助手 Android 发行版一键打包工具
echo   输出目录: %~dp0app\release
echo ========================================================
echo.

if exist "%~dp0keystore.properties" (
    echo [1/3] [OK] 已检测到 keystore.properties（将使用正式 Release 签名）
) else (
    echo [1/3] [警告] 未检测到 keystore.properties，将使用默认/未签名配置打包！
)

set "CUR_VER=2.2.6"
set "CUR_CODE=226"
for /f "usebackq tokens=1,2 delims==" %%A in ("%~dp0gradle.properties") do (
    if /i "%%A"=="XXT_VERSION_NAME" set "CUR_VER=%%B"
    if /i "%%A"=="XXT_VERSION_CODE" set "CUR_CODE=%%B"
)

echo.
set "NEW_VER="
set /p "NEW_VER=请输入 Android 发行版本号（直接回车保持当前 %CUR_VER%，格式如 2.2.7）: "
if not defined NEW_VER goto start_build

powershell -NoProfile -ExecutionPolicy Bypass -Command "$raw = $env:NEW_VER.Trim().TrimStart('v','V'); if ($raw -notmatch '^[0-9]+\.[0-9]+(?:\.[0-9]+)?$') { Write-Host '[错误] 版本号格式无效，请输入如 2.2.7 的数字点分格式。' -ForegroundColor Red; exit 2 }; $curVer = $env:CUR_VER.Trim(); $curCode = 0; [void][int]::TryParse($env:CUR_CODE.Trim(), [ref]$curCode); if ($raw -ne $curVer) { $nextCode = $curCode + 1; $path = Join-Path (Get-Location) 'gradle.properties'; $enc = [System.Text.UTF8Encoding]::new($false); $txt = [System.IO.File]::ReadAllText($path, $enc); if ($txt -match '(?m)^XXT_VERSION_NAME=.*$') { $txt = [regex]::Replace($txt, '(?m)^XXT_VERSION_NAME=.*$', 'XXT_VERSION_NAME=' + $raw) } else { $txt = $txt.TrimEnd() + [Environment]::NewLine + 'XXT_VERSION_NAME=' + $raw + [Environment]::NewLine }; if ($txt -match '(?m)^XXT_VERSION_CODE=.*$') { $txt = [regex]::Replace($txt, '(?m)^XXT_VERSION_CODE=.*$', 'XXT_VERSION_CODE=' + $nextCode) } else { $txt = $txt.TrimEnd() + [Environment]::NewLine + 'XXT_VERSION_CODE=' + $nextCode + [Environment]::NewLine }; [System.IO.File]::WriteAllText($path, $txt, $enc); Write-Host ('  - 已同步更新 gradle.properties: v' + $raw + ' (versionCode=' + $nextCode + ')') -ForegroundColor Cyan } else { Write-Host ('  - 版本号未变化，保持 v' + $curVer) -ForegroundColor DarkGray }"
if errorlevel 1 (
    echo.
    pause
    exit /b 1
)

for /f "usebackq tokens=1,2 delims==" %%A in ("%~dp0gradle.properties") do (
    if /i "%%A"=="XXT_VERSION_NAME" set "CUR_VER=%%B"
    if /i "%%A"=="XXT_VERSION_CODE" set "CUR_CODE=%%B"
)

:start_build
echo.
echo [2/3] 正在打包 v%CUR_VER%（versionCode=%CUR_CODE%）：主包 + 4个独立插件...
echo       执行命令: gradlew.bat :app:assembleRelease
echo.
call "%~dp0gradlew.bat" :app:assembleRelease
if errorlevel 1 (
    echo.
    echo [错误] Android 发行版打包失败！请查看上方日志信息。
    pause
    exit /b 1
)

echo.
echo [3/3] [OK] Android 发行版打包完成！
echo 输出目录: %~dp0app\release
echo.
powershell -NoProfile -ExecutionPolicy Bypass -Command "$dir = Join-Path (Get-Location) 'app\release'; if (Test-Path $dir) { $files = Get-ChildItem -Path $dir -Filter '*.apk' | Sort-Object Name; if ($files.Count -eq 0) { Write-Host '  (目录下暂未发现 .apk 文件)' -ForegroundColor Yellow } else { foreach ($f in $files) { $mb = [math]::Round($f.Length / 1MB, 2); Write-Host ('  - ' + $f.Name + '  (' + $mb + ' MB)') -ForegroundColor Green } } } else { Write-Host '  (输出目录不存在)' -ForegroundColor Yellow }"
echo.
pause
