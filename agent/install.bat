@echo off
rem ============================================================
rem  PC Power - instala el agente
rem   * copia la carpeta PCPower (PCPower.exe y sus archivos) a "C:\Program Files\PCPower"
rem   * tarea programada que lo arranca con Windows (antes de iniciar sesion, prioridad alta)
rem   * icono en la bandeja al iniciar sesion
rem   * abre el puerto 8765 en el Firewall SOLO para redes privadas
rem   * muestra el QR para configurar la app
rem ============================================================
setlocal
chcp 65001 >nul

rem --- Pedir permisos de administrador si no los tenemos ---
net session >nul 2>&1
if errorlevel 1 (
  echo Pidiendo permisos de administrador...
  powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
  exit /b
)

cd /d "%~dp0"
rem Carpeta PCPower (PCPower.exe y sus archivos), junto a este .bat o en dist\
set "ORIGEN=%~dp0PCPower"
if not exist "%ORIGEN%\PCPower.exe" set "ORIGEN=%~dp0dist\PCPower"
if not exist "%ORIGEN%\PCPower.exe" (
  echo [ERROR] No encuentro la carpeta PCPower con PCPower.exe. Ejecuta antes build.bat
  echo         o descarga y descomprime PCPower-agente.zip de la release.
  pause & exit /b 1
)

set "DESTINO=%ProgramFiles%\PCPower"
set "EXE=%DESTINO%\PCPower.exe"
set "CONFIG=%APPDATA%\PCPower\config.json"
set "PUERTO=8765"

echo Parando versiones anteriores...
schtasks /end /tn "PC Power Agente" >nul 2>&1
taskkill /f /im PCPower.exe >nul 2>&1
timeout /t 1 /nobreak >nul

echo Copiando a "%DESTINO%"...
rem /MIR deja la carpeta igual que el paquete (quita el PCPower.exe antiguo de un solo archivo).
robocopy "%ORIGEN%" "%DESTINO%" /MIR /NFL /NDL /NJH /NJS /NP >nul
if errorlevel 8 (echo [ERROR] No se pudo copiar. & pause & exit /b 1)

echo Creando configuracion en "%CONFIG%"...
"%EXE%" --init --config "%CONFIG%"

rem Lee el puerto del config.json por si lo has cambiado.
for /f "usebackq delims=" %%p in (`powershell -NoProfile -Command "(Get-Content -Raw '%CONFIG%' | ConvertFrom-Json).port"`) do set "PUERTO=%%p"

echo Registrando la tarea de arranque (cuenta SYSTEM, sin ventana)...
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$a = New-ScheduledTaskAction -Execute '%EXE%' -Argument '--service --config \"%CONFIG%\"';" ^
  "$t = New-ScheduledTaskTrigger -AtStartup;" ^
  "$s = New-ScheduledTaskSettingsSet -Priority 2 -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) -StartWhenAvailable;" ^
  "$p = New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest;" ^
  "Register-ScheduledTask -TaskName 'PC Power Agente' -Action $a -Trigger $t -Settings $s -Principal $p -Description 'Agente de PC Power: apagado remoto y estado' -Force | Out-Null" ^
  || (echo [ERROR] No se pudo crear la tarea programada. & pause & exit /b 1)

echo Icono en la bandeja al iniciar sesion...
reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Run" /v "PCPower" /t REG_SZ /d "\"%EXE%\" --config \"%CONFIG%\"" /f >nul

echo Abriendo el puerto %PUERTO% en el Firewall (solo red privada)...
netsh advfirewall firewall delete rule name="PC Power Agente" >nul 2>&1
netsh advfirewall firewall add rule name="PC Power Agente" dir=in action=allow protocol=TCP localport=%PUERTO% profile=private >nul

echo Arrancando el agente...
schtasks /run /tn "PC Power Agente" >nul
start "" "%EXE%" --config "%CONFIG%"

rem --- Avisos utiles ---
powershell -NoProfile -Command ^
  "$p = Get-NetConnectionProfile | Where-Object { $_.IPv4Connectivity -ne 'Disconnected' };" ^
  "foreach ($x in $p) { if ($x.NetworkCategory -eq 'Public') { Write-Host ('[AVISO] La red \"' + $x.Name + '\" es PUBLICA: el firewall bloqueara la app. Cambiala a Privada en Configuracion > Red e Internet.') -ForegroundColor Yellow } }"
powershell -NoProfile -Command ^
  "$fs = (Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Control\Session Manager\Power' -ErrorAction SilentlyContinue).HiberbootEnabled;" ^
  "if ($fs -eq 1) { Write-Host '[AVISO] El Inicio rapido de Windows esta ACTIVADO: desactivalo o el PC no despertara (ver README).' -ForegroundColor Yellow }"

echo Abriendo el QR para configurar la app...
"%EXE%" --qr --config "%CONFIG%"

echo.
echo Instalado. El agente arrancara solo cada vez que se encienda el PC.
echo Para desinstalar: uninstall.bat
pause
