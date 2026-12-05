@echo off
rem PC Power - desinstala el agente (conserva %APPDATA%\PCPower con el token)
setlocal
chcp 65001 >nul
net session >nul 2>&1
if errorlevel 1 (
  powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
  exit /b
)
schtasks /end /tn "PC Power Agente" >nul 2>&1
schtasks /delete /tn "PC Power Agente" /f >nul 2>&1
taskkill /f /im PCPower.exe >nul 2>&1
reg delete "HKCU\Software\Microsoft\Windows\CurrentVersion\Run" /v "PCPower" /f >nul 2>&1
netsh advfirewall firewall delete rule name="PC Power Agente" >nul 2>&1
timeout /t 1 /nobreak >nul
rmdir /s /q "%ProgramFiles%\PCPower" >nul 2>&1
echo Agente desinstalado. La configuracion sigue en "%APPDATA%\PCPower" (borrala a mano si quieres).
pause
