@echo off
setlocal
cd /d "%~dp0"
if not exist ".studio-venv\Scripts\python.exe" (
  echo Creating OS-YOLO Studio environment...
  py -3.11 -m venv .studio-venv
  if errorlevel 1 goto :python_error
)
".studio-venv\Scripts\python.exe" -m pip install --upgrade pip
if errorlevel 1 goto :install_error
".studio-venv\Scripts\python.exe" -m pip install -e ".[studio]"
if errorlevel 1 goto :install_error
".studio-venv\Scripts\python.exe" -m streamlit run studio.py
if errorlevel 1 goto :launch_error
goto :eof

:python_error
echo Python 3.11 was not found. Install 64-bit Python 3.11 and try again.
pause
exit /b 1

:install_error
echo Dependency installation failed. Check internet access and available disk space.
pause
exit /b 1

:launch_error
echo Studio could not start. Review the error shown above.
pause
exit /b 1
