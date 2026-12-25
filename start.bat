@echo off
setlocal
pushd "%~dp0" || exit /b 1
node "ops\local.mjs" start
if errorlevel 1 (
    echo Code Fight could not start. Check the message above and .local\launcher.log.
    if not defined CODE_FIGHT_NONINTERACTIVE pause
    popd
    exit /b 1
)
if not defined CODE_FIGHT_NONINTERACTIVE start "" "http://localhost:3000"
popd
exit /b 0
