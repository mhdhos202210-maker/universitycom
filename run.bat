@echo off
chcp 65001 >nul
cd /d "%~dp0"
where java >nul 2>nul || (echo Java is not installed. Get JDK from https://adoptium.net & pause & exit /b)
start "" http://localhost:8080
java -Dfile.encoding=UTF-8 Main.java
pause
