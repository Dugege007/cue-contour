@echo off
setlocal
chcp 65001 >nul
set "PYTHONUTF8=1"
set "PYTHONIOENCODING=utf-8"
pushd "%~dp0.."
python -B "scripts\annotate.py" %*
if errorlevel 1 pause
popd
endlocal
