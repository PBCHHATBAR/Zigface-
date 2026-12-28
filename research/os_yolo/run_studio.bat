@echo off
setlocal
cd /d "%~dp0"
python -m streamlit run studio.py
if errorlevel 1 (
  echo.
  echo Could not start OS-YOLO Visual Prompt Studio.
  echo Install dependencies first: pip install -e ".[studio]"
  pause
)
endlocal
