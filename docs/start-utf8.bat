@echo off
setlocal
cd /d "%~dp0"
chcp 65001 >nul
set "SERVER=fabric-server-launch.jar"
if not "%~1"=="" set "SERVER=%~1"
if not exist "%SERVER%" (
    echo Fabric launcher missing. Example: start-utf8.bat "fabric-server-launch.jar"
    pause
    exit /b 1
)
java -Dfile.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Xmx4G -jar "%SERVER%" nogui
set "RESULT=%ERRORLEVEL%"
pause
exit /b %RESULT%
