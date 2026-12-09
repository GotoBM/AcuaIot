# -*- coding: utf-8 -*-
"""
Placa simulada: el servidor HTTP de firmware/firmware.ino escrito en Python, con las mismas reglas.
Sirve para probar la app de punta a punta sin ESP32 ni Hertzbench.

  python tools/placa_simulada.py [--puerto 8080] [--clave acuaiot-demo-2026]

En el emulador: "adb reverse tcp:8080 tcp:8080" y, en la app, medio "Placa Wi-Fi", dirección
http://127.0.0.1:8080/ (solo en la versión de depuración, ver app/src/debug).
La salida imita el monitor serial del ESP32 ("cmd OK UON=55", "seguridad RECHAZADO firma", ...).
"""
import argparse
import hmac
import hashlib
import math
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

UON_DEF, UOFF_DEF, NIVEL_MIN_SECO = 70, 40, 10
UON_MIN, UON_MAX, UOFF_MIN, UOFF_MAX, GAP_MIN = 20, 95, 5, 90, 5
T_FAILSAFE, T_MANUAL = 15.0, 60.0


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


class Placa:
    def __init__(self, clave):
        self.clave = clave.encode()
        self.lock = threading.Lock()
        self.t0 = time.monotonic()
        self.nivel_f = -1.0
        self.nivel = 0
        self.uon, self.uoff = UON_DEF, UOFF_DEF
        self.bomba = self.manual = self.failsafe = False
        self.t_rx = time.monotonic()
        self.t_manual = 0.0
        self.seq_tx = 0
        self.ultimo_n = 0
        self.nivel_forzado = None   # para pruebas: fija el nivel en lugar de la onda

    # ---------------------------------------------------------------- tramas
    @staticmethod
    def trama(cuerpo):
        cs = 0
        for ch in cuerpo:
            cs ^= ord(ch)
        return "$%s*%02X" % (cuerpo, cs)

    @staticmethod
    def cuerpo(linea):
        n = len(linea)
        if n < 6 or n >= 64 or linea[0] != "$" or linea[-3] != "*":
            return None
        try:
            cs_rx = int(linea[-2:], 16)
        except ValueError:
            return None
        cs = 0
        for ch in linea[1:-3]:
            cs ^= ord(ch)
        return linea[1:-3] if cs == cs_rx else None

    def hmac_hex(self, msg):
        return hmac.new(self.clave, msg.encode(), hashlib.sha256).hexdigest()

    # ---------------------------------------------------------------- proceso (como loop())
    def tick(self):
        with self.lock:
            ahora = time.monotonic()
            t = ahora - self.t0
            pct = self.nivel_forzado if self.nivel_forzado is not None else 62 + 23 * math.sin(2 * math.pi * t / 60)
            self.nivel_f = pct if self.nivel_f < 0 else 0.7 * self.nivel_f + 0.3 * pct
            self.nivel = max(0, min(100, int(self.nivel_f + 0.5)))
            destino = self.bomba
            if not self.manual:
                if self.nivel >= self.uon:
                    destino = True
                elif self.nivel <= self.uoff:
                    destino = False
            if self.nivel < NIVEL_MIN_SECO:
                destino = False
            if destino != self.bomba:
                self.bomba = destino
                log("[BOMBA] " + ("ON" if destino else "OFF"))
            if not self.failsafe and ahora - self.t_rx > T_FAILSAFE:
                self.failsafe, self.manual = True, False
                self.uon, self.uoff = UON_DEF, UOFF_DEF
                log("[FAIL-SAFE] sin comandos validos de la app: modo AUTO con umbrales por defecto")
            if self.manual and ahora - self.t_manual > T_MANUAL:
                self.manual = False
                log("[MANUAL] tiempo maximo cumplido, vuelve a AUTO")

    def rx_valido(self):
        self.t_rx = time.monotonic()
        if self.failsafe:
            self.failsafe = False
            log("[ENLACE] comunicacion restablecida, se sale de FAIL-SAFE")

    # ---------------------------------------------------------------- rutas
    def lectura(self, r):
        # Desafío de la app (16-64 hex): se firma junto con el dato, como en firmware.ino.
        if not (16 <= len(r) <= 64 and all(c in "0123456789abcdefABCDEF" for c in r)):
            return 400, "falta el desafio r\n"
        with self.lock:
            t = self.trama("DATA,%d,%d,%d,%d,%d,%d,%d" % (
                self.seq_tx, self.nivel, self.bomba, self.manual, self.uon, self.uoff, self.failsafe))
            self.seq_tx = (self.seq_tx + 1) % 65536
            return 200, "%s;%s\n" % (t, self.hmac_hex("LEC;%s;%s" % (r, t)))

    def ack(self, http, seq, error=None):
        cuerpo = "ACK,%d,ERR,%s" % (seq, error) if error else "ACK,%d,OK" % seq
        return http, self.trama(cuerpo) + "\n"

    @staticmethod
    def seq_de(trama):
        try:
            v = int(trama.split(",")[1].split("*")[0])
            return v if 0 <= v <= 65535 else 0
        except (IndexError, ValueError):
            return 0

    def cmd(self, s_n, trama, sig):
        with self.lock:
            if not hmac.compare_digest(sig.encode(), self.hmac_hex("CMD;%s;%s" % (s_n, trama)).encode()):
                log("seguridad RECHAZADO firma " + trama)
                return self.ack(401, self.seq_de(trama), "E06")
            if not (s_n.isdigit() and len(s_n) <= 19) or int(s_n) <= self.ultimo_n:
                log("seguridad RECHAZADO repeticion n=%s %s" % (s_n, trama))
                return self.ack(409, self.seq_de(trama), "E04")
            self.ultimo_n = int(s_n)
            c = self.cuerpo(trama)
            if c is None:
                log("[RECHAZO E01] " + trama)
                return self.ack(400, 0, "E01")
            p = c.split(",")
            if len(p) < 2 or not p[1].isdigit() or len(p[1]) > 5 or int(p[1]) > 65535:
                log("[RECHAZO E01] " + trama)
                return self.ack(400, 0, "E01")
            seq = int(p[1])
            if p[0] == "HB":
                if len(p) != 2:
                    return self.ack(400, seq, "E01")
                self.rx_valido()
                return self.ack(200, seq)
            if p[0] != "CMD" or len(p) != 4 or not p[3].isdigit() or len(p[3]) > 5:
                log("[RECHAZO E01] " + trama)
                return self.ack(400, seq, "E01")
            nombre, val = p[2], int(p[3])
            error = None
            if nombre == "UON":
                if val < UON_MIN or val > UON_MAX or val < self.uoff + GAP_MIN: error = "E03"
                else: self.uon = val
            elif nombre == "UOFF":
                if val < UOFF_MIN or val > UOFF_MAX or val > self.uon - GAP_MIN: error = "E03"
                else: self.uoff = val
            elif nombre == "BOMBA":
                if val not in (0, 1): error = "E03"
                elif val == 1 and self.nivel < NIVEL_MIN_SECO: error = "E05"
                else:
                    self.manual, self.t_manual, self.bomba = True, time.monotonic(), val == 1
            elif nombre == "AUTO":
                if val != 1: error = "E03"
                else: self.manual = False
            else:
                error = "E02"
            if error:
                log("[RECHAZO %s] %s" % (error, trama))
                return self.ack(422, seq, error)
            self.rx_valido()
            log("cmd OK %s=%d" % (nombre, val))
            return self.ack(200, seq)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--puerto", type=int, default=8080)
    ap.add_argument("--clave", default="acuaiot-demo-2026")
    ap.add_argument("--nivel", type=int, default=None, help="fija el nivel (0-100) en lugar de la onda")
    args = ap.parse_args()
    placa = Placa(args.clave)
    placa.nivel_forzado = args.nivel

    class Manejador(BaseHTTPRequestHandler):
        def do_GET(self):
            u = urlparse(self.path)
            q = parse_qs(u.query)
            if u.path == "/lectura":
                codigo, cuerpo = placa.lectura(q.get("r", [""])[0])
            elif u.path == "/cmd":
                codigo, cuerpo = placa.cmd(q.get("n", [""])[0], q.get("trama", [""])[0], q.get("sig", [""])[0])
            else:
                codigo, cuerpo = 404, "no existe\n"
            datos = cuerpo.encode()
            self.send_response(codigo)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Content-Length", str(len(datos)))
            self.end_headers()
            self.wfile.write(datos)

        def log_message(self, *a):
            pass

    def ciclo():
        t_log = 0.0
        while True:
            placa.tick()
            if time.monotonic() - t_log >= 5:
                t_log = time.monotonic()
                log("[DATA] nivel=%d bomba=%s modo=%s uon=%d uoff=%d failsafe=%s" % (
                    placa.nivel, "ON" if placa.bomba else "OFF", "MANUAL" if placa.manual else "AUTO",
                    placa.uon, placa.uoff, "SI" if placa.failsafe else "NO"))
            time.sleep(0.2)

    threading.Thread(target=ciclo, daemon=True).start()
    # Solo en este PC: el emulador de Android llega a 127.0.0.1 del anfitrión por 10.0.2.2.
    srv = ThreadingHTTPServer(("127.0.0.1", args.puerto), Manejador)
    log("=== PLACA SIMULADA AcuaIoT iniciada ===")
    log("http listening on %d" % args.puerto)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    sys.exit(main())
