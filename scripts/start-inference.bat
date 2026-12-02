@echo off
cd /d %~dp0\..\inference-python
call .venv\Scripts\activate.bat
python run.py
