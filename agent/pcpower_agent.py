"""
PC Power - Agente para Windows
==============================

Servidor HTTP mínimo que deja a la app PC Power (Android):
  * consultar si el PC está encendido  -> GET  /status   (sin token)
  * apagarlo                           -> POST /shutdown (con token)
  * suspenderlo                        -> POST /sleep
  * hibernarlo                         -> POST /hibernate
  * cancelar un apagado en curso       -> POST /cancel
  * comprobar el token (no hace nada)  -> POST /ping
  * despertar OTRO equipo por WoL      -> POST /wake     (relé para usarlo fuera de casa)

Modos de arranque:
  PCPower.exe              -> icono en la bandeja + servidor (si el puerto está libre)
  PCPower.exe --service    -> solo servidor, sin interfaz (lo usa la tarea programada
                              que arranca con Windows, antes de iniciar sesión)
  PCPower.exe --qr         -> abre la página con el QR para configurar la app
  PCPower.exe --init       -> crea la configuración (token) si no existe y sale
  --config RUTA            -> usa otro config.json (la tarea de sistema la usa para
                              leer el mismo archivo que el usuario)

La configuración vive en %APPDATA%\\PCPower\\config.json.
Solo usa la biblioteca estándar para el servidor; pystray, Pillow y qrcode
son para el icono de la bandeja y el QR.
"""

from __future__ import annotations

import argparse
import ctypes
import hmac
import html
import json
import logging
import os
import re
import secrets
import socket
import subprocess
import sys
import threading
import time
import urllib.request
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from logging.handlers import RotatingFileHandler
from pathlib import Path

VERSION = "1.0.0"
PUERTO_POR_DEFECTO = 8765
NOMBRE_APP = "PC Power"

# Al empaquetar con --noconsole no hay stdout/stderr: los redirigimos a nulo
# para que ninguna escritura accidental tumbe el proceso.
if sys.stdout is None:
    sys.stdout = open(os.devnull, "w")
if sys.stderr is None:
    sys.stderr = open(os.devnull, "w")

# En Windows, evita que cada subproceso abra una ventana de consola.
SIN_VENTANA = getattr(subprocess, "CREATE_NO_WINDOW", 0)

log = logging.getLogger("pcpower")


# ---------------------------------------------------------------------------
# Configuración
# ---------------------------------------------------------------------------

def ruta_config_por_defecto() -> Path:
    base = os.environ.get("APPDATA") or str(Path.home())
    return Path(base) / "PCPower" / "config.json"


CONFIG_INICIAL = {
    "port": PUERTO_POR_DEFECTO,
    "token": "",
    # Segundos de margen que da "shutdown /s /t N".
    "shutdown_delay": 5,
    # Procesos que se cierran a la fuerza antes de apagar/suspender (p. ej. "Steam.exe").
    "kill_before_shutdown": [],
    # Nombre que verá la app. Vacío = nombre del equipo.
    "name": "",
}


def cargar_config(ruta: Path) -> dict:
    """Lee config.json; si no existe lo crea con un token nuevo."""
    datos = dict(CONFIG_INICIAL)
    if ruta.exists():
        try:
            datos.update(json.loads(ruta.read_text(encoding="utf-8")))
        except (OSError, ValueError) as e:
            log.error("No se pudo leer %s: %s (se usan valores por defecto)", ruta, e)
    if not datos.get("token"):
        datos["token"] = secrets.token_urlsafe(24)
        guardar_config(ruta, datos)
        log.info("Configuración creada en %s", ruta)
    return datos


def guardar_config(ruta: Path, datos: dict) -> None:
    ruta.parent.mkdir(parents=True, exist_ok=True)
    ruta.write_text(json.dumps(datos, indent=2, ensure_ascii=False), encoding="utf-8")


# ---------------------------------------------------------------------------
# Información de red y del sistema
# ---------------------------------------------------------------------------

def ip_local() -> str:
    """IP de la interfaz con la que se sale a la red (no envía nada)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("192.168.255.255", 1))
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


def info_adaptador(ip: str) -> dict:
    """MAC, prefijo de red y tipo del adaptador que tiene esa IP (vía PowerShell)."""
    script = (
        "$a = Get-NetIPAddress -IPAddress '%s' -ErrorAction SilentlyContinue | Select-Object -First 1;"
        "if ($a) { $n = Get-NetAdapter -InterfaceIndex $a.InterfaceIndex;"
        "[pscustomobject]@{mac=$n.MacAddress; prefix=$a.PrefixLength; media=$n.PhysicalMediaType;"
        " name=$n.Name} | ConvertTo-Json -Compress }" % ip
    )
    try:
        salida = subprocess.run(
            ["powershell", "-NoProfile", "-NonInteractive", "-Command", script],
            capture_output=True, text=True, timeout=15, creationflags=SIN_VENTANA,
        ).stdout.strip()
        if salida:
            d = json.loads(salida)
            mac = (d.get("mac") or "").replace("-", ":").upper()
            return {"mac": mac, "prefix": int(d.get("prefix") or 24),
                    "media": d.get("media") or "", "adapter": d.get("name") or ""}
    except (OSError, ValueError, subprocess.SubprocessError) as e:
        log.warning("No se pudo leer el adaptador de red: %s", e)
    return {"mac": "", "prefix": 24, "media": "", "adapter": ""}


def broadcast_de(ip: str, prefijo: int) -> str:
    partes = [int(x) for x in ip.split(".")]
    num = (partes[0] << 24) | (partes[1] << 16) | (partes[2] << 8) | partes[3]
    mascara = (0xFFFFFFFF << (32 - prefijo)) & 0xFFFFFFFF
    b = num | (~mascara & 0xFFFFFFFF)
    return ".".join(str((b >> s) & 0xFF) for s in (24, 16, 8, 0))


def tiempo_encendido() -> str:
    """Tiempo desde el arranque de Windows, en texto ("2 h 13 min")."""
    try:
        ms = ctypes.windll.kernel32.GetTickCount64
        ms.restype = ctypes.c_ulonglong
        segundos = int(ms() // 1000)
    except (AttributeError, OSError):
        segundos = int(time.monotonic())
    dias, resto = divmod(segundos, 86400)
    horas, resto = divmod(resto, 3600)
    minutos = resto // 60
    if dias:
        return f"{dias} d {horas} h"
    if horas:
        return f"{horas} h {minutos} min"
    return f"{minutos} min"


def nombre_pc(cfg: dict) -> str:
    return cfg.get("name") or socket.gethostname()


# ---------------------------------------------------------------------------
# Acciones de energía
# ---------------------------------------------------------------------------

def ejecutar(cmd: list[str]) -> None:
    log.info("Ejecutando: %s", " ".join(cmd))
    subprocess.run(cmd, creationflags=SIN_VENTANA, timeout=30, check=False)


def cerrar_procesos(cfg: dict) -> None:
    for nombre in cfg.get("kill_before_shutdown") or []:
        ejecutar(["taskkill", "/F", "/IM", str(nombre)])


def apagar(cfg: dict) -> None:
    cerrar_procesos(cfg)
    retraso = max(0, int(cfg.get("shutdown_delay", 5)))
    ejecutar(["shutdown", "/s", "/t", str(retraso)])


def suspender(cfg: dict) -> None:
    cerrar_procesos(cfg)
    # SetSuspendState(hibernar=False, forzar=False, desactivarEventosDespertar=False).
    # Llamado así (y no con rundll32) suspende de verdad aunque la hibernación esté activa.
    try:
        ctypes.windll.powrprof.SetSuspendState(False, False, False)
    except (AttributeError, OSError) as e:
        log.error("No se pudo suspender: %s", e)


def hibernar(cfg: dict) -> None:
    cerrar_procesos(cfg)
    ejecutar(["shutdown", "/h"])


def cancelar(_cfg: dict) -> None:
    ejecutar(["shutdown", "/a"])


ACCIONES = {
    "/shutdown": apagar,
    "/sleep": suspender,
    "/hibernate": hibernar,
    "/cancel": cancelar,
}

MAC_RE = re.compile(r"^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")


def paquete_magico(mac: str) -> bytes:
    """6 bytes 0xFF seguidos de la MAC repetida 16 veces (102 bytes)."""
    return b"\xff" * 6 + bytes.fromhex(mac.replace(":", "").replace("-", "")) * 16


def enviar_wol(mac: str, destinos: list[str]) -> None:
    """Manda el paquete mágico por UDP a los puertos 9 y 7 de cada destino."""
    paquete = paquete_magico(mac)
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        for destino in destinos:
            for puerto in (9, 7):
                try:
                    s.sendto(paquete, (destino, puerto))
                except OSError as e:
                    log.warning("WoL a %s:%s falló: %s", destino, puerto, e)


# ---------------------------------------------------------------------------
# Servidor HTTP
# ---------------------------------------------------------------------------

class Manejador(BaseHTTPRequestHandler):
    server_version = f"PCPower/{VERSION}"
    cfg: dict = {}

    # http.server escribe en stderr; lo mandamos al log.
    def log_message(self, formato, *args):  # noqa: N802 (nombre de la clase base)
        log.info("%s %s", self.client_address[0], formato % args)

    def _json(self, codigo: int, datos: dict) -> None:
        cuerpo = json.dumps(datos, ensure_ascii=False).encode("utf-8")
        self.send_response(codigo)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(cuerpo)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(cuerpo)

    def _autorizado(self) -> bool:
        cabecera = self.headers.get("Authorization", "")
        token = cabecera[7:].strip() if cabecera.startswith("Bearer ") else ""
        esperado = str(self.cfg.get("token", ""))
        return bool(esperado) and hmac.compare_digest(token.encode(), esperado.encode())

    def _leer_json(self) -> dict:
        try:
            largo = min(int(self.headers.get("Content-Length") or 0), 4096)
            return json.loads(self.rfile.read(largo) or b"{}") if largo else {}
        except (ValueError, OSError):
            return {}

    def do_GET(self):  # noqa: N802
        if self.path.split("?")[0] == "/status":
            self._json(200, {
                "online": True,
                "hostname": nombre_pc(self.cfg),
                "uptime": tiempo_encendido(),
                "version": VERSION,
            })
        else:
            self._json(404, {"error": "no encontrado"})

    def do_POST(self):  # noqa: N802
        ruta = self.path.split("?")[0]
        if ruta not in ACCIONES and ruta not in ("/wake", "/ping"):
            self._json(404, {"error": "no encontrado"})
            return
        if not self._autorizado():
            log.warning("Petición sin token válido desde %s a %s", self.client_address[0], ruta)
            self._json(401, {"error": "token incorrecto"})
            return

        if ruta == "/ping":
            self._json(200, {"ok": True, "version": VERSION})
            return

        if ruta == "/wake":
            datos = self._leer_json()
            mac = str(datos.get("mac", ""))
            if not MAC_RE.match(mac):
                self._json(400, {"error": "MAC no válida"})
                return
            destinos = [d for d in (datos.get("broadcast"), datos.get("ip"), "255.255.255.255") if d]
            enviar_wol(mac, destinos)
            self._json(200, {"ok": True, "action": "wake"})
            return

        accion = ACCIONES[ruta]
        # Respondemos primero y ejecutamos un segundo después, para que la app
        # reciba la confirmación antes de que se corte la red.
        self._json(200, {"ok": True, "action": ruta.strip("/")})
        threading.Timer(1.0, accion, args=(self.cfg,)).start()


def crear_servidor(cfg: dict) -> ThreadingHTTPServer | None:
    """Devuelve el servidor, o None si el puerto ya está en uso (otro agente activo)."""
    Manejador.cfg = cfg
    try:
        srv = ThreadingHTTPServer(("0.0.0.0", int(cfg["port"])), Manejador)
        srv.daemon_threads = True
        return srv
    except OSError as e:
        log.info("Puerto %s ocupado (%s): se supone que otro agente ya está activo", cfg["port"], e)
        return None


# ---------------------------------------------------------------------------
# QR de configuración
# ---------------------------------------------------------------------------

def datos_qr(cfg: dict) -> dict:
    ip = ip_local()
    adaptador = info_adaptador(ip)
    return {
        "app": "pcpower",
        "v": 1,
        "name": nombre_pc(cfg),
        "ip": ip,
        "port": int(cfg["port"]),
        "mac": adaptador["mac"],
        "broadcast": broadcast_de(ip, adaptador["prefix"]),
        "token": cfg["token"],
        "_media": adaptador["media"],
        "_adapter": adaptador["adapter"],
    }


def generar_pagina_qr(cfg: dict, ruta_config: Path) -> Path:
    """Escribe un HTML local con el QR y los datos, y devuelve su ruta."""
    import qrcode  # solo hace falta aquí
    import qrcode.image.svg

    d = datos_qr(cfg)
    contenido = {k: v for k, v in d.items() if not k.startswith("_")}
    img = qrcode.make(json.dumps(contenido, separators=(",", ":")),
                      image_factory=qrcode.image.svg.SvgPathImage, box_size=12, border=2)
    svg = img.to_string(encoding="unicode")

    aviso = ""
    if "802.11" in d["_media"] or "wireless" in d["_media"].lower():
        aviso = ("<p class='aviso'>⚠ Este PC está conectado por <b>Wi-Fi</b>. El encendido por "
                 "Wake-on-LAN casi nunca funciona por Wi-Fi: conéctalo por cable Ethernet.</p>")
    if not d["mac"]:
        aviso += "<p class='aviso'>⚠ No se pudo leer la MAC. Búscala con <code>ipconfig /all</code>.</p>"

    filas = "".join(
        f"<tr><th>{html.escape(k)}</th><td><code>{html.escape(str(v))}</code></td></tr>"
        for k, v in (("Nombre", d["name"]), ("IP", d["ip"]), ("Puerto", d["port"]),
                     ("MAC", d["mac"] or "?"), ("Broadcast", d["broadcast"]),
                     ("Adaptador", d["_adapter"] or "?"), ("Token", d["token"]),
                     ("Versión del agente", VERSION))
    )
    pagina = f"""<!DOCTYPE html>
<html lang="es"><head><meta charset="utf-8"><title>{NOMBRE_APP} — configurar la app</title>
<style>
 body{{font-family:Segoe UI,system-ui,sans-serif;background:#16181d;color:#e8e8ea;
      display:flex;justify-content:center;padding:32px}}
 main{{max-width:560px}} h1{{font-weight:600;margin:0 0 4px}} p{{color:#b7b9c0;line-height:1.5}}
 .qr{{background:#fff;padding:16px;border-radius:16px;width:320px;margin:24px auto}}
 .qr svg{{width:100%;height:auto;display:block}}
 table{{border-collapse:collapse;width:100%;margin-top:8px}}
 th{{text-align:left;color:#8b8e97;font-weight:500;padding:6px 12px 6px 0;white-space:nowrap}}
 td{{padding:6px 0;word-break:break-all}} code{{color:#9ff0b4}}
 .aviso{{background:#3a2a12;color:#ffd38a;padding:10px 14px;border-radius:10px}}
</style></head><body><main>
<h1>⏻ {NOMBRE_APP}</h1>
<p>En el móvil abre <b>PC Power → Ajustes → Escanear QR</b> y apunta a este código.
La app se configurará sola.</p>
{aviso}
<div class="qr">{svg}</div>
<table>{filas}</table>
<p style="margin-top:24px;font-size:13px">Configuración: <code>{html.escape(str(ruta_config))}</code><br>
Guarda el token en secreto: quien lo tenga puede apagar este PC desde tu red.</p>
</main></body></html>"""
    destino = ruta_config.parent / "qr.html"
    destino.write_text(pagina, encoding="utf-8")
    return destino


def mostrar_qr(cfg: dict, ruta_config: Path) -> None:
    try:
        pagina = generar_pagina_qr(cfg, ruta_config)
        webbrowser.open(pagina.as_uri())
    except Exception as e:  # noqa: BLE001 (que nunca tumbe la bandeja)
        log.exception("No se pudo generar el QR: %s", e)


# ---------------------------------------------------------------------------
# Icono de la bandeja del sistema
# ---------------------------------------------------------------------------

def dibujar_icono(encendido: bool):
    from PIL import Image, ImageDraw

    t = 64
    img = Image.new("RGBA", (t, t), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    color = (64, 220, 120, 255) if encendido else (150, 150, 150, 255)
    d.ellipse((2, 2, t - 2, t - 2), fill=(30, 32, 38, 255))
    # Arco del símbolo ⏻ (abierto por arriba) y la barra vertical.
    d.arc((14, 14, t - 14, t - 14), start=-60, end=240, fill=color, width=6)
    d.line((t // 2, 10, t // 2, t // 2), fill=color, width=6)
    return img


def estado_local(puerto: int) -> dict | None:
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{puerto}/status", timeout=2) as r:
            return json.loads(r.read())
    except (OSError, ValueError):
        return None


def ejecutar_bandeja(cfg: dict, ruta_config: Path, servidor: ThreadingHTTPServer | None) -> None:
    import pystray

    def texto_estado(_item=None) -> str:
        st = estado_local(int(cfg["port"]))
        if st:
            return f"Agente activo · puerto {cfg['port']} · v{st.get('version', '?')}"
        return "Agente sin responder"

    def al_mostrar_qr(_icono, _item):
        threading.Thread(target=mostrar_qr, args=(cfg, ruta_config), daemon=True).start()

    def al_abrir_carpeta(_icono, _item):
        os.startfile(ruta_config.parent)  # type: ignore[attr-defined]

    def al_salir(icono, _item):
        icono.stop()
        if servidor:
            servidor.shutdown()

    menu = pystray.Menu(
        pystray.MenuItem(texto_estado, None, enabled=False),
        pystray.MenuItem(f"{NOMBRE_APP} {VERSION}", None, enabled=False),
        pystray.Menu.SEPARATOR,
        pystray.MenuItem("Mostrar QR para la app", al_mostrar_qr, default=True),
        pystray.MenuItem("Abrir carpeta de configuración", al_abrir_carpeta),
        pystray.Menu.SEPARATOR,
        pystray.MenuItem("Salir", al_salir),
    )
    icono = pystray.Icon("pcpower", dibujar_icono(True), f"{NOMBRE_APP} — agente", menu)
    icono.run()


# ---------------------------------------------------------------------------
# Arranque
# ---------------------------------------------------------------------------

def configurar_log(ruta_config: Path) -> None:
    ruta_config.parent.mkdir(parents=True, exist_ok=True)
    manejador = RotatingFileHandler(ruta_config.parent / "agent.log", maxBytes=512_000,
                                    backupCount=1, encoding="utf-8")
    manejador.setFormatter(logging.Formatter("%(asctime)s %(levelname)s %(message)s"))
    log.addHandler(manejador)
    log.addHandler(logging.StreamHandler(sys.stderr))
    log.setLevel(logging.INFO)


def main() -> None:
    p = argparse.ArgumentParser(description=f"{NOMBRE_APP} - agente para Windows")
    p.add_argument("--service", action="store_true", help="solo servidor, sin bandeja")
    p.add_argument("--qr", action="store_true", help="mostrar el QR de configuración y salir")
    p.add_argument("--init", action="store_true", help="crear la configuración y salir")
    p.add_argument("--config", type=Path, default=ruta_config_por_defecto())
    p.add_argument("--version", action="version", version=VERSION)
    args = p.parse_args()

    ruta = args.config
    primera_vez = not ruta.exists()
    configurar_log(ruta)
    cfg = cargar_config(ruta)

    if args.init:
        print(f"Configuración en {ruta}")
        return
    if args.qr:
        mostrar_qr(cfg, ruta)
        return

    servidor = crear_servidor(cfg)
    if servidor:
        log.info("%s %s escuchando en el puerto %s", NOMBRE_APP, VERSION, cfg["port"])
        threading.Thread(target=servidor.serve_forever, daemon=True).start()

    if args.service:
        if not servidor:
            sys.exit(1)
        try:
            while True:
                time.sleep(3600)
        except KeyboardInterrupt:
            servidor.shutdown()
        return

    if primera_vez:
        mostrar_qr(cfg, ruta)
    ejecutar_bandeja(cfg, ruta, servidor)


if __name__ == "__main__":
    main()
