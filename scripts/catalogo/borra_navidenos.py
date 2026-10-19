#!/usr/bin/env python3
"""Elimina los adornos navideños del catálogo, con un admin de usar y tirar.

Va por el endpoint del panel y NO por DELETE en la base, y no es un capricho: `deleteProduct`
borra las tablas hijas, quita la ficha del índice de búsqueda y rechaza el borrado si el producto
tiene pedidos. Un DELETE a mano dejaría el producto buscable y las imágenes huérfanas.

QUÉ BORRA, exactamente: fichas ACTIVE, SIN partida arancelaria, cuyo título es navideño. Las tres
condiciones a la vez. Es importante lo de «sin partida»: la lencería navideña (6114.30) y la corona
de flores (5806.32) son mercancía normal con tema navideño y NO se tocan.

Antes de borrar deja la lista en docs/catalogo/ELIMINADOS_POR_USUARIO_<fecha>.tsv, que es la
convención del repositorio: lo que se borra a petición del dueño queda anotado para que no se
vuelva a cargar.

  ENTORNO=pre python3 borra_navidenos.py          # enseña lo que haría
  ENTORNO=pre EJECUTA=1 python3 borra_navidenos.py
"""
import os
import secrets
import subprocess
import sys
import datetime

RAIZ = "/home/nexaplaform/Escritorio/dropshipping"
SSH = f"{RAIZ}/infra/vps/ssh.sh"
ENTORNO = os.environ.get("ENTORNO", "pre")
EJECUTA = os.environ.get("EJECUTA") == "1"
BASE = {"pre": "https://pre.nx036.com", "pro": "https://nx036.com"}[ENTORNO]

sys.path.insert(0, f"{RAIZ}/backend/certificacion")
import harness  # noqa: E402

harness.API = BASE
_call = harness.call


def comoNavegador(method, path, token=None, body=None, headers=None, **kw):
    h = dict(headers or {})
    h.setdefault("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
                               "(KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36")
    return _call(method, path, token=token, body=body, headers=h, **kw)


harness.call = comoNavegador


def _psql(consulta, sep=None):
    campos = f"-F'{sep}' " if sep else ""
    orden = (f"docker exec -i nexadrop-{ENTORNO}-postgres psql -U nexadrop -d nexadrop "
             f"-P pager=off -t -A {campos}-c \"{consulta}\"")
    r = subprocess.run([SSH, orden], capture_output=True, text=True, timeout=180)
    return r.stdout.strip()


def sql(consulta):
    """Con tabulador, para las consultas de varias columnas de este script."""
    return _psql(consulta, sep="\t")


# El arnés usa SU propio sql para leer el código de activación, y sin esta línea lo busca en el
# entorno que tuviera configurado: el alta salía bien y la sesión no llegaba nunca.
harness.sql = _psql


# El patrón es el mismo con el que se contaron los 20, para que lo que se borra sea exactamente lo
# que se enseñó. 'navide' cubre navideño/navideña/navideños/navideñas una vez quitado el acento.
CONSULTA = """
SELECT p.id, COALESCE(t.title,'(sin titulo)'),
       (SELECT count(*) FROM order_item oi WHERE oi.product_id = p.id)
  FROM product p
  LEFT JOIN LATERAL (SELECT title FROM product_translation pt
       WHERE pt.product_id=p.id AND pt.language='es' LIMIT 1) t ON true
 WHERE p.status='ACTIVE'
   AND (p.hs_code IS NULL OR btrim(p.hs_code)='')
   AND lower(unaccent(COALESCE(t.title,''))) ~ '(navide|navidad|arbol de mesa|portavela|guirnalda|reno|papa noel|santa claus|belen|nochebuena)'
 ORDER BY t.title
"""

filas = [l.split("\t") for l in sql(CONSULTA.replace("\n", " ")).split("\n") if l.strip()]
print(f"== {ENTORNO}: {len(filas)} adornos navideños ==\n")
for i, (pid, titulo, pedidos) in enumerate(filas, 1):
    print(f"  {i:3}. {titulo[:62]:<62} pedidos={pedidos}")

conPedidos = [f for f in filas if f[2] != "0"]
if conPedidos:
    raise SystemExit(f"\n{len(conPedidos)} tienen pedidos: el endpoint los rechaza. Archívalos.")

if not filas:
    raise SystemExit("\nNada que borrar.")

if not EJECUTA:
    raise SystemExit("\n(simulación: relanza con EJECUTA=1 para borrar de verdad)")

# ------------------------------------------------- constancia ANTES de borrar, no después
hoy = datetime.date.today().isoformat()
rastro = f"{RAIZ}/backend/docs/catalogo/ELIMINADOS_POR_USUARIO_{hoy}.tsv"
nuevo = not os.path.exists(rastro)
with open(rastro, "a", encoding="utf-8") as f:
    if nuevo:
        f.write("entorno\tid\ttitulo\tmotivo\n")
    for pid, titulo, _ in filas:
        f.write(f"{ENTORNO}\t{pid}\t{titulo}\tadorno navideño, eliminado a petición del dueño\n")
print(f"\nanotados en {rastro}")

# Credenciales de un solo uso, con azar criptográfico y NO derivadas del reloj.
#
# La cuenta vive menos de un minuto, pero mientras vive es ADMIN en un host público. Con la clave
# sacada de time.time() el espacio de búsqueda era de unos pocos miles de segundos: quien conociera
# el patrón —y está en el repositorio— la adivinaba. «Dura poco» no es una defensa cuando el ataque
# cuesta un bucle.
correo = f"borra.nav.{secrets.token_hex(8)}@nx036.test"
clave = f"Bn-{secrets.token_urlsafe(32)}aA1"
r = harness.register(correo, clave)
if r.status not in (200, 201):
    raise SystemExit(f"no se pudo dar de alta: {r.status} {r.body[:160]}")
harness.activate(correo)
sql(f"UPDATE users SET role='ADMIN' WHERE email='{correo}'")
tok = harness.token_of(correo, clave)
if not tok:
    sql(f"DELETE FROM users WHERE email='{correo}'")
    raise SystemExit("alta hecha pero sin sesión")
print(f"admin efímero listo ({correo})\n")

try:
    ok = fallos = 0
    for pid, titulo, _ in filas:
        r = harness.call("DELETE", f"/api/admin/catalog/products/{pid}", token=tok)
        if r.status in (200, 204):
            ok += 1
            print(f"  borrado  {titulo[:58]}")
        else:
            fallos += 1
            print(f"  FALLO {r.status}  {titulo[:50]} :: {r.body[:90]}")
    print(f"\nborrados: {ok}   fallos: {fallos}")
finally:
    sql(f"DELETE FROM users WHERE email='{correo}'")
    print("(admin efímero borrado)")

restan = sql(CONSULTA.replace("\n", " "))
print(f"quedan en {ENTORNO}: {len([l for l in restan.split(chr(10)) if l.strip()])}")
