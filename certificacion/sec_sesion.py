#!/usr/bin/env python3
"""Ataques a la sesión de la web, que vive en el servidor (RFC 10017 §6.1).

    CERT_EMAIL=… CERT_PASS=… python3 sec_sesion.py http://localhost:3004
    CERT_EMAIL=… CERT_PASS=… python3 sec_sesion.py https://pre.nx036.com

Entra cinco veces con una cuenta DE PRUEBAS y cierra lo que abre. No crea pedidos ni toca saldo. Lo que
necesita mover el reloj (24 h sin uso, 7 días en total) lo cubre `WebSessionIT`.
"""
import http.client
import json
import os
import re
import secrets
import ssl
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlsplit

BASE = urlsplit(sys.argv[1] if len(sys.argv) > 1 else "http://localhost:3004")
ORIGEN = f"{BASE.scheme}://{BASE.netloc}"
SESION, CSRF = "__Host-nx_sesion", "__Host-nx_csrf"
JWT = re.compile(r"eyJ[\w-]+\.eyJ[\w-]+\.[\w-]+")
UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Safari/537.36"
fallos = []


def pide(metodo, ruta, cookies=None, cuerpo=None, **cab):
    """Una petición, sin seguir redirecciones. Devuelve (estado, texto, lista de cabeceras)."""
    con = (http.client.HTTPSConnection(BASE.netloc, timeout=30, context=ssl.create_default_context())
           if BASE.scheme == "https" else http.client.HTTPConnection(BASE.netloc, timeout=30))
    h = {"User-Agent": UA, "Accept": "application/json", "X-Lang": "es"}
    if cookies:
        h["Cookie"] = cookies if isinstance(cookies, str) else "; ".join(f"{k}={v}" for k, v in cookies.items())
    if cuerpo is not None:
        h["Content-Type"] = "application/json"
    h.update({k.replace("_", "-"): v for k, v in cab.items() if v is not None})
    try:
        con.request(metodo, ruta, json.dumps(cuerpo) if cuerpo is not None else None, h)
        r = con.getresponse()
        return r.status, r.read().decode("utf-8", "replace"), r.getheaders()
    finally:
        con.close()


def comprueba(nombre, bien, detalle=""):
    print(("\033[32mPASA\033[0m " if bien else "\033[31mFALLA\033[0m ") + nombre + ("" if bien else f"  -> {detalle}"))
    if not bien:
        fallos.append(nombre)


def puestas(cabeceras):
    return {v.split("=", 1)[0]: v for k, v in cabeceras if k.lower() == "set-cookie"}


def entra(cookies=None, **cab):
    cab = {"X_Client": "web", "Origin": ORIGEN, "Sec_Fetch_Site": "same-origin", **cab}
    return pide("POST", "/api/auth/login", cookies,
                {"email": os.environ["CERT_EMAIL"], "password": os.environ["CERT_PASS"]}, **cab)


def abre(cookies=None):
    estado, texto, cab = entra(cookies)
    if estado != 200:
        sys.exit(f"no se pudo entrar con la cuenta de pruebas: {estado} {texto[:200]}")
    p = puestas(cab)
    return {n: p[n].split("=", 1)[1].split(";")[0] for n in (SESION, CSRF)}, texto, p


def quien(cookies):
    estado, texto, _ = pide("GET", "/api/me", cookies)
    return estado, (json.loads(texto) or {}).get("email") if texto.strip() not in ("", "null") else None


def escribe(cookies, **cab):
    """Una escritura inocua: marcar como leídos los avisos de la propia cuenta."""
    return pide("POST", "/api/me/notifications/read-all", cookies, {}, **cab)


buenas = lambda c, **m: {**{"Origin": ORIGEN, "Sec_Fetch_Site": "same-origin", "X_XSRF_TOKEN": c[CSRF]}, **m}
yo = os.environ["CERT_EMAIL"].lower()

a, texto, set_a = abre()
comprueba("el acceso no devuelve ningún testigo", not JWT.search(texto) and '"refreshToken":"' not in texto, texto[:120])
comprueba("la cookie de sesión es HttpOnly, Secure, Strict, sin Domain",
          all(x in set_a[SESION].lower() for x in ("httponly", "secure", "samesite=strict", "path=/"))
          and "domain" not in set_a[SESION].lower(), re.sub("=[^;]+", "=…", set_a[SESION], count=1))
comprueba("ninguna cookie lleva un JWT", not any(JWT.search(v) for v in set_a.values()))
comprueba("la sesión sirve", quien(a) == (200, yo), quien(a))
estado, texto, cab = pide("GET", "/api/me/sessions", a)
inicio = max((s["createdAt"] for s in json.loads(texto) if s.get("current")), default="") if estado == 200 else ""
comprueba("ni las sesiones activas ni sus cabeceras enseñan testigos o el identificador",
          estado == 200 and not JWT.search(texto + str(cab)) and a[SESION] not in texto, estado)

# CSRF
for nombre, cab in {
    "sin testigo": buenas(a, X_XSRF_TOKEN=None),
    "con un testigo inventado": buenas(a, X_XSRF_TOKEN=secrets.token_urlsafe(32)),
    "desde otra web": buenas(a, Origin="https://ajena.example", Sec_Fetch_Site="cross-site"),
    "desde un subdominio": buenas(a, Origin="https://x.nx036.com", Sec_Fetch_Site="same-site"),
    "con otro Origin y sin Sec-Fetch-Site": buenas(a, Origin="https://ajena.example", Sec_Fetch_Site=None),
    "con Origin null": buenas(a, Origin="null", Sec_Fetch_Site=None),
    "sin Origin ni Sec-Fetch-Site": buenas(a, Origin=None, Sec_Fetch_Site=None),
}.items():
    estado, texto, _ = escribe(a, **cab)
    comprueba(f"escribir {nombre} se rechaza", estado == 403 and "CSRF_REJECTED" in texto, f"{estado} {texto[:80]}")
estado, texto, _ = escribe(a, **buenas(a))
comprueba("escribir desde la propia web funciona", 200 <= estado < 300, f"{estado} {texto[:80]}")
estado, texto, cab = entra(Origin="https://ajena.example", Sec_Fetch_Site="cross-site")
comprueba("otra web no puede abrir una sesión aquí", estado == 403 and SESION not in puestas(cab), estado)

# Fijación y mezcla
b, _, _ = abre(a)
comprueba("entrar con una cookie ya puesta estrena identificador", b[SESION] != a[SESION])
estado, _, _ = escribe(b, **buenas(a))
comprueba("el testigo de una sesión no vale en otra", estado == 403, estado)
plantada = {SESION: secrets.token_urlsafe(32), CSRF: "x"}
comprueba("un identificador inventado no es nadie", quien(plantada) == (200, None), quien(plantada))
for raro in ("", "a" * 5000, "../../etc/passwd", "' OR 1=1--", "%00", "é"):
    estado, texto, _ = pide("GET", "/api/me/orders", f"{SESION}={raro}".encode("utf-8").decode("latin-1"))
    comprueba(f"cookie rara ({raro[:12]!r}) no entra ni rompe nada", estado in (400, 401, 431, 494), f"{estado} {texto[:80]}")

with ThreadPoolExecutor(10) as ex:
    list(ex.map(lambda _: quien(plantada), range(80)))
comprueba("ochenta cookies muertas no dejan fuera a las buenas de la misma IP", quien(b) == (200, yo), quien(b))

# Alcance
estado, _, _ = pide("GET", "/api/v1/partner/catalog/categories", b)
comprueba("la cookie no abre la API de socios", estado in (401, 403), estado)
estado, _, _ = pide("GET", "/api/me/orders", b, Authorization="Bearer no.vale.nada")
comprueba("con Authorization la cookie no cuenta", estado == 401, estado)

# Muchas a la vez
with ThreadPoolExecutor(20) as ex:
    r = list(ex.map(lambda _: quien(b), range(40)))
comprueba("40 peticiones a la vez con la misma sesión responden todas", all(x == (200, yo) for x in r), set(r))

# Salir y revocar
c, _, _ = abre()
estado, texto, cab = pide("POST", "/api/auth/logout", a, {}, **buenas(a))
comprueba("salir retira las cookies", 200 <= estado < 300 and "max-age=0" in puestas(cab).get(SESION, "").lower(), estado)
comprueba("la cookie robada antes de salir ya no vale", quien(a) == (200, None), quien(a))
comprueba("salir no cierra los demás equipos", quien(c) == (200, yo), quien(c))
d, _, _ = abre()
sesiones = json.loads(pide("GET", "/api/me/sessions", d)[1])
sesiones = sesiones if isinstance(sesiones, list) else sesiones.get("items", [])
comprueba("el perfil señala este equipo aunque falte nx_device", sum(bool(s.get("current")) for s in sesiones) == 1, len(sesiones))
for s in sesiones:
    # Solo las que ha abierto este guion: la cuenta de pruebas puede tener cientos de otros equipos.
    if not s.get("current") and s["createdAt"] >= inicio:
        pide("POST", f"/api/me/sessions/{s['id']}/revoke", d, {}, **buenas(d))
time.sleep(1)
comprueba("cerrar un equipo desde el perfil lo cierra, aunque borre su nx_device", quien(c) == (200, None) and quien(b) == (200, None), (quien(b), quien(c)))
comprueba("y el que lo ha cerrado sigue dentro", quien(d) == (200, yo), quien(d))
pide("POST", "/api/auth/logout", d, {}, **buenas(d))

print(f"\n{len(fallos)} fallos" + (": " + "; ".join(fallos) if fallos else ""))
sys.exit(1 if fallos else 0)
