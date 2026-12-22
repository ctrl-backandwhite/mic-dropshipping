#!/usr/bin/env python3
"""Pentest NO MUTANTE contra un entorno desplegado (PRE o PRO).

A diferencia de los `sec_*.py`, que llevan casos destructivos y solo corren contra local, este script
comprueba la superficie que se puede medir SIN crear nada, SIN mover saldo y SIN tokens de actor: muros
de autenticación, fugas en endpoints públicos, cabeceras de seguridad, exposición del actuator y de la
documentación, CORS y que los webbooks de pago fallan cerrados. Es, además, la red que confirma que las
correcciones de seguridad desplegadas siguen vivas (la fuga de `by-external`, el coste fuera de la ficha).

Decisión del titular (23-oct-2026): activo a fondo en PRE; en PRO solo lo que NO deja rastro. Por eso el
único bloque intrusivo —martillear el limitador de login— lleva guardián y solo corre contra PRE.

    python3 sec_remoto.py pre --ext 1688/935529148905
    python3 sec_remoto.py pro --ext 1688/1036777291248     # no intrusivo, se salta el limitador

Solo lectura salvo el bloque de límite de peticiones (PRE), que hace logins fallidos —no crea nada—.
"""
import argparse
import http.client
import json
import ssl
import sys
import urllib.error
import urllib.request

# Dos hosts por entorno: el del ESCAPARATE (SPA) y el de la API/actuator. Importa distinguirlos: el
# front responde su `index.html` con 200 a CUALQUIER ruta desconocida, así que pedirle `/actuator/env`
# daría un falso 200. El actuator y la documentación solo son significativos contra el host de la API.
BASES = {
    "pre": {"front": "https://pre.nx036.com", "api": "https://api-pre.nx036.com"},
    "pro": {"front": "https://nx036.com", "api": "https://api.nx036.com"},
}

# `/api` va por el ESCAPARATE, que es como lo alcanza un cliente real (el front hace de proxy y ahí el
# limitador cablea bien la IP del cliente). Solo lo que el front NO proxya —actuator, docs, oauth— va
# directo al host de la API.
_API_PREFIJOS = ("/actuator", "/v3/api-docs", "/swagger", "/oauth2")


def _host(bases, path):
    return bases["api"] if any(path.startswith(p) for p in _API_PREFIJOS) else bases["front"]

VERDE = "\033[32m"
ROJO = "\033[31m"
GRIS = "\033[90m"
FIN = "\033[0m"

_CTX = ssl.create_default_context()


class Res:
    def __init__(self, status, body, headers):
        self.status = status
        self.body = body
        self.headers = {k.lower(): v for k, v in (headers or [])}

    @property
    def json(self):
        try:
            return json.loads(self.body)
        except Exception:  # noqa: BLE001
            return None


class _SinRedir(urllib.request.HTTPRedirectHandler):
    """No sigue los 3xx: un /actuator/env que responde 302 a /login PARECE un 200 si se sigue."""

    def redirect_request(self, *a, **k):
        return None


_OP = urllib.request.build_opener(_SinRedir, urllib.request.HTTPSHandler(context=_CTX))


def call(base, method, path, token=None, body=None, headers=None):
    url = path if path.startswith("http") else base + path
    data = None
    # UA de navegador a propósito: el borde (Cloudflare + nginx) bloquea con 403 los agentes tipo
    # `Python-urllib`, y ese 403 del borde enmascararía la respuesta real de la aplicación.
    h = {"Accept": "application/json",
         "User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                       "Chrome/141.0 Safari/537.36"}
    if body is not None:
        data = json.dumps(body).encode()
        h["Content-Type"] = "application/json"
    if token:
        h["Authorization"] = "Bearer " + token
    if headers:
        h.update(headers)
    req = urllib.request.Request(url, data=data, method=method, headers=h)
    try:
        r = _OP.open(req, timeout=30)
        return Res(r.status, r.read().decode("utf-8", "replace"), r.headers.items())
    except urllib.error.HTTPError as e:
        return Res(e.code, e.read().decode("utf-8", "replace"), e.headers.items())
    except Exception as e:  # noqa: BLE001
        return Res(0, f"<transporte: {e}>", [])


class Runner:
    def __init__(self, bloque):
        self.bloque = bloque
        self.casos = []
        print(f"\n══ {bloque} ══")

    def case(self, ident, descripcion, ok, detalle=""):
        ok = bool(ok)
        self.casos.append(ok)
        marca = f"{VERDE}PASA {FIN}" if ok else f"{ROJO}FALLA{FIN}"
        cola = f" {GRIS}{detalle}{FIN}" if detalle and not ok else ""
        print(f"  {marca} {ident}: {descripcion}{cola}")

    def ok(self):
        return all(self.casos)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("entorno", choices=["pre", "pro"])
    ap.add_argument("--ext", help="source/externalId de un producto real, p.ej. 1688/935529148905")
    args = ap.parse_args()
    bases = BASES[args.entorno]
    intrusivo = args.entorno == "pre"
    print(f"Objetivo: {bases['front']} / {bases['api']}  ({'activo' if intrusivo else 'NO intrusivo'})")

    def C(method, path, **kw):
        return call(_host(bases, path), method, path, **kw)

    r = Runner("SEC-EXPO · cabeceras y exposición")
    raiz = C("GET", "/")
    r.case("HDR-01", "X-Content-Type-Options: nosniff", raiz.headers.get("x-content-type-options") == "nosniff",
           raiz.headers.get("x-content-type-options"))
    r.case("HDR-02", "X-Frame-Options: DENY", (raiz.headers.get("x-frame-options") or "").upper() == "DENY",
           raiz.headers.get("x-frame-options"))
    r.case("HDR-03", "Referrer-Policy presente", bool(raiz.headers.get("referrer-policy")))
    r.case("HDR-04", "Content-Security-Policy presente", bool(raiz.headers.get("content-security-policy")),
           raiz.headers.get("content-security-policy"))
    r.case("HDR-05", "HSTS presente (https)", bool(raiz.headers.get("strict-transport-security")),
           raiz.headers.get("strict-transport-security"))

    # El actuator sensible NO debe responder 200 a un anónimo (sin seguir el 3xx a /login).
    for ep in ("/actuator/env", "/actuator/loggers", "/actuator/prometheus", "/actuator/heapdump"):
        a = C("GET", ep)
        r.case(f"ACT {ep}", f"{ep} no abierto a anónimos", a.status not in (0, 200), f"status={a.status}")

    # La documentación de la API, tras muro.
    for ep in ("/v3/api-docs", "/swagger-ui.html"):
        d = C("GET", ep)
        r.case(f"DOC {ep}", f"{ep} no público", d.status not in (0, 200), f"status={d.status}")

    # CORS: un origen cualquiera NO puede quedar reflejado, ni valer el comodín.
    co = C("GET", "/api/geo", headers={"Origin": "https://evil.example"})
    aco = co.headers.get("access-control-allow-origin")
    r.case("CORS-01", "no refleja un origen arbitrario ni usa *", aco not in ("https://evil.example", "*"),
           f"ACAO={aco}")

    a = Runner("SEC-AUTH · muros de autenticación")
    # El catálogo completo exige sesión (anti-volcado).
    cat = C("GET", "/api/catalog/products?page=0&size=1")
    a.case("WALL-01", "GET /api/catalog/products exige sesión", cat.status in (401, 403), f"status={cat.status}")
    # Zona de cliente: sin token y con token basura, 401.
    sin = C("GET", "/api/me/orders")
    a.case("WALL-02", "GET /api/me/orders sin token → 401", sin.status == 401, f"status={sin.status}")
    basura = C("GET", "/api/me/orders", token="a.b.c")
    a.case("WALL-03", "token con firma inválida → 401", basura.status == 401, f"status={basura.status}")
    # Sin enumeración de cuentas: clave mala a una cuenta inventada y a una plausible dan lo MISMO.
    l1 = C("POST", "/api/auth/login", body={"email": "no-existe-xyz@nx036.com", "password": "x"})
    l2 = C("POST", "/api/auth/login", body={"email": "admin@nx036.com", "password": "x"})
    mismocodigo = (l1.status == l2.status == 401) and ((l1.json or {}).get("code") == (l2.json or {}).get("code"))
    a.case("ENUM-01", "login no distingue cuenta inexistente de clave mala", mismocodigo,
           f"{l1.status}/{(l1.json or {}).get('code')} vs {l2.status}/{(l2.json or {}).get('code')}")

    f = Runner("SEC-FUGA · lo que no debe salir en público")
    if args.ext:
        be = C("GET", f"/api/catalog/products/by-external/{args.ext}?lang=es")
        j = be.json or {}
        sup = j.get("supplier")
        sup = sup.get("name") if isinstance(sup, dict) else sup
        f.case("LEAK-01", "by-external no entrega proveedor/origen a anónimos",
               be.status == 200 and not sup and not j.get("sourceUrl") and not j.get("source")
               and not j.get("externalId"),
               f"status={be.status} supplier={sup} sourceUrl={j.get('sourceUrl')}")
        f.case("LEAK-02", "by-external no entrega el coste (basePrice/costUsd)",
               j.get("basePrice") is None and j.get("costUsd") is None,
               f"basePrice={j.get('basePrice')} costUsd={j.get('costUsd')}")
    else:
        print(f"  {GRIS}(sin --ext: me salto la comprobación de by-external){FIN}")

    w = Runner("SEC-WEBHOOK · firma de los callbacks de pago (fallo cerrado)")
    for prov in ("stripe", "paypal", "coinbase"):
        # Cuerpo de pago FALSO con firma ausente/mala: debe rechazarse SIN procesar. No crea nada.
        bad = C("POST", f"/api/webhooks/{prov}",
                   headers={"Content-Type": "application/json"},
                   body={"type": "payment_intent.succeeded", "data": {"object": {"id": "falso"}}})
        w.case(f"WH-{prov}", f"webhook {prov} sin firma válida → rechazado", bad.status in (400, 401, 403),
               f"status={bad.status}")

    bloques = [r, a, f, w]

    if intrusivo:
        lim = Runner("SEC-RATE · límite de peticiones (INTRUSIVO, solo PRE)")
        vistos = []
        # Todo por UNA conexión: el límite cuenta por IP y hay redes que salen con una distinta en cada conexión
        # nueva (visto el 22-dic-2026). Abriendo catorce, cada intento estrenaba cupo y parecía que no había límite.
        conexion = http.client.HTTPSConnection(bases["front"].removeprefix("https://"), timeout=30, context=_CTX)
        for _ in range(14):
            conexion.request("POST", "/api/auth/login",
                             json.dumps({"email": "no-existe-xyz@nx036.com", "password": "x"}),
                             {"Content-Type": "application/json", "User-Agent": "nx036-certificacion"})
            respuesta = conexion.getresponse()
            respuesta.read()
            vistos.append(respuesta.status)
        conexion.close()
        lim.case("RATE-01", "el login corta con 429 antes del intento 14", 429 in vistos,
                 f"estados={vistos}")
        bloques.append(lim)
    else:
        print(f"\n{GRIS}(PRO: se salta el bloque intrusivo del limitador para no dejar rastro){FIN}")

    total_ok = all(b.ok() for b in bloques)
    print(f"\n{'═' * 50}")
    print(f"RESULTADO: {VERDE+'TODO VERDE'+FIN if total_ok else ROJO+'HAY FALLOS'+FIN}")
    return 0 if total_ok else 1


if __name__ == "__main__":
    sys.exit(main())
