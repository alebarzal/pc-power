@echo off
rem ============================================================
rem  PC Power - empaqueta el agente en dist\PCPower\ (PCPower.exe y sus archivos)
rem  Requisitos: Python 3.10+ instalado (python.org, marcando "Add to PATH")
rem ============================================================
setlocal
chcp 65001 >nul
cd /d "%~dp0"

where python >nul 2>nul || (
  echo [ERROR] No se encuentra Python. Instalalo desde https://www.python.org/downloads/
  echo         y marca "Add python.exe to PATH".
  pause & exit /b 1
)

if not exist .venv (
  echo Creando entorno virtual...
  python -m venv .venv || (pause & exit /b 1)
)
call .venv\Scripts\activate.bat

echo Instalando dependencias...
python -m pip install --quiet --upgrade pip
python -m pip install --quiet -r requirements.txt pyinstaller==6.11.1 || (pause & exit /b 1)

echo Generando icono...
python -c "import pcpower_agent as a; a.dibujar_icono(True).resize((256,256)).save('icon.ico', sizes=[(16,16),(32,32),(48,48),(64,64),(256,256)])" || (pause & exit /b 1)

rem En carpeta (--onedir) y no en un solo .exe: el .exe unico se descomprime en
rem cada arranque, y al encender el PC eso retrasaba el agente unos 20 s.
echo Empaquetando con PyInstaller...
pyinstaller --noconfirm --clean --onedir --noconsole --name PCPower --icon icon.ico ^
  --hidden-import pystray._win32 --hidden-import paho.mqtt.client pcpower_agent.py || (pause & exit /b 1)

echo.
echo Listo: %~dp0dist\PCPower\PCPower.exe
echo Ahora ejecuta install.bat para instalarlo.
if "%1"=="" pause
