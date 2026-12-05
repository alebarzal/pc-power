"""
Pruebas del agente sin apagar nada: las acciones de energía se sustituyen por
funciones que solo anotan la llamada.

    python -m unittest test_agent -v
"""

import json
import socket
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path

import pcpower_agent as agente


def puerto_libre() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class PruebasAgente(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.TemporaryDirectory()
        cls.ruta = Path(cls.dir.name) / "config.json"
        cls.puerto = puerto_libre()
        agente.guardar_config(cls.ruta, {"port": cls.puerto})
        cls.cfg = agente.cargar_config(cls.ruta)  # genera el token
        cls.llamadas = []
        for ruta in list(agente.ACCIONES):
            agente.ACCIONES[ruta] = (lambda r: lambda cfg: cls.llamadas.append(r))(ruta)
        cls.wol = []
        agente.enviar_wol = lambda mac, destinos: cls.wol.append((mac, destinos))
        cls.srv = agente.crear_servidor(cls.cfg)
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.srv.server_close()
        cls.dir.cleanup()

    def setUp(self):
        # Cada prueba empieza sin llamadas anotadas (las acciones van 1 s diferidas).
        time.sleep(1.2)
        self.llamadas.clear()

    def pedir(self, metodo, ruta, token=None, cuerpo=None):
        req = urllib.request.Request(f"http://127.0.0.1:{self.puerto}{ruta}", method=metodo,
                                     data=json.dumps(cuerpo).encode() if cuerpo is not None else
                                     (b"{}" if metodo == "POST" else None))
        if token:
            req.add_header("Authorization", f"Bearer {token}")
        try:
            with urllib.request.urlopen(req, timeout=3) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def test_config_crea_token(self):
        self.assertTrue(len(self.cfg["token"]) >= 20)
        guardado = json.loads(self.ruta.read_text(encoding="utf-8"))
        self.assertEqual(guardado["token"], self.cfg["token"])

    def test_status_sin_token(self):
        codigo, datos = self.pedir("GET", "/status")
        self.assertEqual(codigo, 200)
        self.assertTrue(datos["online"])
        self.assertEqual(datos["version"], agente.VERSION)
        self.assertIn("uptime", datos)
        self.assertIn("hostname", datos)

    def test_acciones_exigen_token(self):
        for ruta in ("/shutdown", "/sleep", "/hibernate", "/cancel", "/ping", "/wake"):
            codigo, _ = self.pedir("POST", ruta)
            self.assertEqual(codigo, 401, ruta)
            codigo, _ = self.pedir("POST", ruta, token="malo")
            self.assertEqual(codigo, 401, ruta)
        time.sleep(1.5)
        self.assertEqual(self.llamadas, [])

    def test_ping(self):
        codigo, datos = self.pedir("POST", "/ping", token=self.cfg["token"])
        self.assertEqual(codigo, 200)
        self.assertTrue(datos["ok"])

    def test_acciones_con_token(self):
        for ruta in ("/shutdown", "/sleep", "/hibernate", "/cancel"):
            codigo, datos = self.pedir("POST", ruta, token=self.cfg["token"])
            self.assertEqual(codigo, 200, ruta)
            self.assertTrue(datos["ok"])
        time.sleep(1.5)  # las acciones se ejecutan 1 s después de responder
        self.assertEqual(sorted(self.llamadas), sorted(["/shutdown", "/sleep", "/hibernate", "/cancel"]))

    def test_wake_relevo(self):
        codigo, _ = self.pedir("POST", "/wake", token=self.cfg["token"], cuerpo={"mac": "zz"})
        self.assertEqual(codigo, 400)
        codigo, _ = self.pedir("POST", "/wake", token=self.cfg["token"],
                               cuerpo={"mac": "AA:BB:CC:DD:EE:FF", "broadcast": "192.168.1.255"})
        self.assertEqual(codigo, 200)
        self.assertEqual(self.wol[-1][0], "AA:BB:CC:DD:EE:FF")
        self.assertIn("192.168.1.255", self.wol[-1][1])

    def test_ruta_desconocida(self):
        self.assertEqual(self.pedir("GET", "/nada")[0], 404)
        self.assertEqual(self.pedir("POST", "/nada", token=self.cfg["token"])[0], 404)

    def test_broadcast(self):
        self.assertEqual(agente.broadcast_de("192.168.1.50", 24), "192.168.1.255")
        self.assertEqual(agente.broadcast_de("10.0.5.7", 16), "10.0.255.255")

    def test_paquete_magico(self):
        p = agente.paquete_magico("aa-bb-cc-dd-ee-ff")
        self.assertEqual(len(p), 102)
        self.assertEqual(p[:6], b"\xff" * 6)
        self.assertEqual(p[6:12], bytes.fromhex("AABBCCDDEEFF"))
        self.assertEqual(p[-6:], bytes.fromhex("AABBCCDDEEFF"))


if __name__ == "__main__":
    unittest.main()
