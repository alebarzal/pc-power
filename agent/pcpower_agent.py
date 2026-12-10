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

Fuera de casa (sin VPN), el agente se conecta a un broker MQTT público por TLS
(broker.hivemq.com) en un canal secreto aleatorio:
  * pcpower/<canal>/estado  -> mensaje retenido {"online": true, ...}; si el PC se
                               apaga o pierde la conexión, el broker publica
                               {"online": false} (último deseo, "last will").
  * pcpower/<canal>/orden   -> órdenes de la app firmadas con HMAC-SHA256 del token
                               (el token nunca viaja), válidas 2 minutos y de un solo uso.

La configuración vive en %APPDATA%\\PCPower\\config.json.
Solo usa la biblioteca estándar para el servidor; pystray, Pillow y qrcode
son para el icono de la bandeja y el QR, y paho-mqtt para la nube.
"""

from __future__ import annotations

import argparse
import ctypes
import hashlib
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

VERSION = "1.2.0"
PUERTO_POR_DEFECTO = 8765
NOMBRE_APP = "PC Power"
BROKER_POR_DEFECTO = "broker.hivemq.com"
PUERTO_MQTT_POR_DEFECTO = 8883  # MQTT sobre TLS
# Segundos que una orden de la nube sigue siendo válida (y que se recuerda su nonce).
VENTANA_ORDEN = 120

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
    # Estado y órdenes desde fuera de casa por un broker MQTT público (ver arriba).
    "cloud": True,
    "cloud_channel": "",
    "cloud_broker": BROKER_POR_DEFECTO,
    "cloud_port": PUERTO_MQTT_POR_DEFECTO,
}


def cargar_config(ruta: Path) -> dict:
    """Lee config.json; si no existe lo crea con un token nuevo."""
    datos = dict(CONFIG_INICIAL)
    if ruta.exists():
        try:
            datos.update(json.loads(ruta.read_text(encoding="utf-8")))
        except (OSError, ValueError) as e:
            log.error("No se pudo leer %s: %s (se usan valores por defecto)", ruta, e)
    cambiado = False
    if not datos.get("token"):
        datos["token"] = secrets.token_urlsafe(24)
        cambiado = True
        log.info("Configuración creada en %s", ruta)
    if not datos.get("cloud_channel"):
        # 128 bits aleatorios: nadie puede adivinar el canal.
        datos["cloud_channel"] = secrets.token_hex(16)
        cambiado = True
    if cambiado:
        guardar_config(ruta, datos)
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


def segundos_encendido() -> int:
    """Segundos desde el arranque de Windows."""
    try:
        ms = ctypes.windll.kernel32.GetTickCount64
        ms.restype = ctypes.c_ulonglong
        return int(ms() // 1000)
    except (AttributeError, OSError):
        return int(time.monotonic())


def tiempo_encendido() -> str:
    """Tiempo desde el arranque de Windows, en texto ("2 h 13 min")."""
    segundos = segundos_encendido()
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


class ServidorExclusivo(ThreadingHTTPServer):
    """
    Servidor con el puerto en exclusiva. HTTPServer activa SO_REUSEADDR y en
    Windows eso deja a un segundo proceso escuchar en el mismo puerto: el agente
    de la bandeja creía ser el único, se conectaba también a la nube y cada
    orden se ejecutaba dos veces.
    """

    allow_reuse_address = False

    def server_bind(self) -> None:
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        super().server_bind()


def crear_servidor(cfg: dict) -> ThreadingHTTPServer | None:
    """Devuelve el servidor, o None si el puerto ya está en uso (otro agente activo)."""
    Manejador.cfg = cfg
    try:
        srv = ServidorExclusivo(("0.0.0.0", int(cfg["port"])), Manejador)
        srv.daemon_threads = True
        return srv
    except OSError as e:
        log.info("Puerto %s ocupado (%s): se supone que otro agente ya está activo", cfg["port"], e)
        return None


# ---------------------------------------------------------------------------
# Nube (MQTT): estado y órdenes desde fuera de casa, sin VPN
# ---------------------------------------------------------------------------

# Nombre de la orden en la nube -> ruta de ACCIONES.
ORDENES_NUBE = {"shutdown": "/shutdown", "sleep": "/sleep", "hibernate": "/hibernate", "cancel": "/cancel"}


def temas_nube(canal: str) -> tuple[str, str]:
    """(tema de estado, tema de órdenes) del canal."""
    return f"pcpower/{canal}/estado", f"pcpower/{canal}/orden"


def firmar_orden(token: str, accion: str, ts: int, nonce: str) -> str:
    """HMAC-SHA256 en hexadecimal de "accion|ts|nonce" con el token como clave."""
    return hmac.new(token.encode(), f"{accion}|{ts}|{nonce}".encode(), hashlib.sha256).hexdigest()


def validar_orden(cfg: dict, datos: dict, vistos: dict, ahora: float | None = None) -> str | None:
    """
    Devuelve la ruta de ACCIONES si la orden es auténtica, reciente y no repetida;
    None si no. [vistos] guarda los nonce ya usados (nonce -> instante).
    """
    ahora = time.time() if ahora is None else ahora
    token = str(cfg.get("token", ""))
    accion = str(datos.get("action", ""))
    ts = datos.get("ts")
    nonce = str(datos.get("nonce", ""))
    firma = str(datos.get("sig", ""))
    if not token or accion not in ORDENES_NUBE:
        return None
    if isinstance(ts, bool) or not isinstance(ts, int) or not 8 <= len(nonce) <= 64:
        return None
    if abs(ahora - ts) > VENTANA_ORDEN:
        return None
    if not hmac.compare_digest(firmar_orden(token, accion, ts, nonce), firma):
        return None
    for n, t in list(vistos.items()):
        if ahora - t > VENTANA_ORDEN * 2:
            del vistos[n]
    if nonce in vistos:
        return None
    vistos[nonce] = ahora
    return ORDENES_NUBE[accion]


def estado_nube(cfg: dict) -> dict:
    """Mensaje retenido de "encendido". La app calcula el tiempo encendido con "boot"."""
    return {
        "online": True,
        "hostname": nombre_pc(cfg),
        "version": VERSION,
        "boot": int(time.time()) - segundos_encendido(),
    }


class Nube:
    """Conexión MQTT persistente (paho reconecta sola tras cortes o suspensión)."""

    def __init__(self, cfg: dict):
        import paho.mqtt.client as mqtt  # solo hace falta aquí

        self.cfg = cfg
        self.vistos: dict = {}
        self.conectado = False
        self.t_estado, self.t_orden = temas_nube(cfg["cloud_channel"])
        self.cliente = mqtt.Client(
            mqtt.CallbackAPIVersion.VERSION2,
            client_id=f"pcpower-agente-{secrets.token_hex(6)}",
            clean_session=True,
        )
        self.cliente.tls_set()  # TLS con los certificados del sistema
        # Si la conexión se corta (PC apagado, suspendido, sin red), el broker lo publica.
        self.cliente.will_set(self.t_estado, json.dumps({"online": False}), qos=1, retain=True)
        self.cliente.reconnect_delay_set(min_delay=2, max_delay=60)
        self.cliente.on_connect = self._al_conectar
        self.cliente.on_disconnect = self._al_desconectar
        self.cliente.on_message = self._al_recibir

    def iniciar(self) -> None:
        broker = str(self.cfg.get("cloud_broker") or BROKER_POR_DEFECTO)
        puerto = int(self.cfg.get("cloud_port") or PUERTO_MQTT_POR_DEFECTO)
        self.cliente.connect_async(broker, puerto, keepalive=30)
        self.cliente.loop_start()
        log.info("Nube: conectando a %s:%s", broker, puerto)

    def detener(self) -> None:
        """Salida limpia: publica "apagado" (el broker no manda el last will)."""
        try:
            if self.conectado:
                self.cliente.publish(self.t_estado, json.dumps({"online": False}), qos=1,
                                     retain=True).wait_for_publish(3)
            self.cliente.disconnect()
        finally:
            self.cliente.loop_stop()

    def _al_conectar(self, cliente, _userdata, _flags, codigo, _props=None):
        if codigo.is_failure:
            log.warning("Nube: conexión rechazada (%s)", codigo)
            return
        self.conectado = True
        cliente.publish(self.t_estado, json.dumps(estado_nube(self.cfg)), qos=1, retain=True)
        cliente.subscribe(self.t_orden, qos=1)
        log.info("Nube: conectada")

    def _al_desconectar(self, _cliente, _userdata, _flags, codigo, _props=None):
        self.conectado = False
        log.info("Nube: desconectada (%s); se reintentará", codigo)

    def _al_recibir(self, _cliente, _userdata, msg):
        try:
            datos = json.loads(msg.payload[:2048])
            if not isinstance(datos, dict):
                return
        except ValueError:
            return
        ruta = validar_orden(self.cfg, datos, self.vistos)
        if not ruta:
            log.warning("Nube: orden rechazada (firma, caducidad o repetida)")
            return
        log.info("Nube: orden %s", ruta)
        threading.Timer(1.0, lambda: ACCIONES[ruta](self.cfg)).start()


def iniciar_nube(cfg: dict) -> Nube | None:
    if not cfg.get("cloud", True) or not cfg.get("cloud_channel"):
        return None
    try:
        nube = Nube(cfg)
        nube.iniciar()
        return nube
    except Exception as e:  # noqa: BLE001 (sin nube el agente sigue funcionando en casa)
        log.exception("Nube: no se pudo iniciar: %s", e)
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
        # Nube: canal secreto, broker y puerto (vacío si está desactivada).
        "cloud": cfg.get("cloud_channel", "") if cfg.get("cloud", True) else "",
        "broker": str(cfg.get("cloud_broker") or BROKER_POR_DEFECTO),
        "bport": int(cfg.get("cloud_port") or PUERTO_MQTT_POR_DEFECTO),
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
                     ("Estado fuera de casa", f"{d['broker']} (canal secreto)" if d["cloud"]
                      else "desactivado"),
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
Guarda el token en secreto: quien lo tenga puede apagar este PC.</p>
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

def subir_prioridad() -> None:
    """
    Prioridad «por encima de lo normal»: al arrancar Windows compite con todo lo
    que se abre a la vez y el agente debe responder cuanto antes.
    """
    if os.name != "nt":
        return
    try:
        above_normal = 0x00008000
        k32 = ctypes.windll.kernel32  # type: ignore[attr-defined]
        # En 64 bits el HANDLE es un puntero: sin declararlo, ctypes lo pasa como
        # int de 32 bits y la llamada falla en silencio.
        k32.GetCurrentProcess.restype = ctypes.c_void_p
        k32.SetPriorityClass.argtypes = (ctypes.c_void_p, ctypes.c_uint32)
        k32.SetPriorityClass.restype = ctypes.c_int
        if not k32.SetPriorityClass(k32.GetCurrentProcess(), above_normal):
            log.warning("No se pudo subir la prioridad (error %s)", ctypes.GetLastError())
    except Exception as e:  # noqa: BLE001 (no es imprescindible)
        log.warning("No se pudo subir la prioridad: %s", e)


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

    if args.service:
        subir_prioridad()
    servidor = crear_servidor(cfg)
    nube = None
    if servidor:
        # Cuánto ha tardado desde que arrancó Windows: para vigilar el arranque.
        log.info("%s %s escuchando en el puerto %s (Windows arrancó hace %s s)",
                 NOMBRE_APP, VERSION, cfg["port"], segundos_encendido())
        threading.Thread(target=servidor.serve_forever, daemon=True).start()
        # Solo el proceso que tiene el puerto se conecta a la nube (no dos a la vez).
        nube = iniciar_nube(cfg)

    if args.service:
        if not servidor:
            sys.exit(1)
        try:
            while True:
                time.sleep(3600)
        except KeyboardInterrupt:
            servidor.shutdown()
            if nube:
                nube.detener()
        return

    if primera_vez:
        mostrar_qr(cfg, ruta)
    ejecutar_bandeja(cfg, ruta, servidor)
    if nube:
        nube.detener()


if __name__ == "__main__":
    main()
