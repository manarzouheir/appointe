@echo off
setlocal
cd /d "%~dp0"
where java >nul 2>nul
if errorlevel 1 (
    echo Java 21 est requis. Ajoutez Java au PATH.
    pause
    exit /b 1
)
if not exist "services\web-gateway.jar" (
    echo Les JAR de demonstration sont absents. Consultez README.md pour compiler le projet.
    pause
    exit /b 1
)
start "AK Dental - Identite" java -jar "services\identity-service.jar"
start "AK Dental - Rendez-vous" java -jar "services\appointment-service.jar"
start "AK Dental - Portail" java -jar "services\web-gateway.jar"
echo Ouvrez http://localhost:8080 apres le demarrage des trois services.
echo Pour les arreter, fermez les trois fenetres Java.
pause
