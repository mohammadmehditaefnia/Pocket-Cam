@echo off
setlocal
cd /d "%~dp0"
if exist ".venv\Scripts\python.exe" goto dependencies
py -3.12 -m venv .venv
if errorlevel 1 (
    echo Install 64-bit Python 3.12 from python.org with the Python launcher enabled.
    pause
    exit /b 1
)
:dependencies
if exist ".venv\ready-v2" goto run
".venv\Scripts\python.exe" -m pip install --only-binary=:all: -r requirements.txt
if errorlevel 1 (
    echo Setup failed. Check your internet connection and try again.
    pause
    exit /b 1
)
echo ready > ".venv\ready-v2"
:run
".venv\Scripts\python.exe" pocketcam.py
if errorlevel 1 pause
