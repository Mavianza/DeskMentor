@echo off
setlocal
cd /d "%~dp0"
where java.exe >nul 2>nul
if errorlevel 1 (
    echo Java belum ditemukan. Pasang Java 17 atau versi yang lebih baru.
    pause
    exit /b 1
)
java -jar "%~dp0DeskMentor.jar" --demo
if errorlevel 1 pause
