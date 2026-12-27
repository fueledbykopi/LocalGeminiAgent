@echo off
title LocalGemini Agent Desktop v2.1 (Ultra-Low RAM)
cd /d "%~dp0"

echo Starting LocalGemini Agent Desktop...
start "" /b cmd /c "timeout /t 2 /nobreak >nul && (where msedge >nul 2>&1 && start "" msedge --app=http://127.0.0.1:8787 || start "" http://127.0.0.1:8787)"
node server.js
pause
