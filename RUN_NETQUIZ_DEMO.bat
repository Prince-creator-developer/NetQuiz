@echo off
cd /d "%~dp0"

echo Opening 3 NetQuiz terminals (1 Server + 2 Clients)...

start "NetQuiz - Terminal 1 (SERVER)" cmd /k "java NetQuizServer"
timeout /t 2 /nobreak >nul
start "NetQuiz - Terminal 2 (CLIENT 1)" cmd /k "java NetQuizClient"
start "NetQuiz - Terminal 3 (CLIENT 2)" cmd /k "java NetQuizClient"
