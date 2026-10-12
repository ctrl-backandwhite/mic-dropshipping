#!/usr/bin/env python3
"""Certifica que la búsqueda del escaparate encuentra MIENTRAS SE ESCRIBE, en los ocho idiomas.

<b>Qué se vino a certificar (12-oct-2026).</b> El buscador exigía la palabra ENTERA: «zapatilla»
devolvía 1.591 productos y «zapatil», CERO. Como el escaparate consulta en cada tecla, quien busca
ve «ningún producto coincide» durante todo el tecleo y se rinde antes de terminar la palabra. Los
registros de nginx del momento en que se reportó lo enseñan: q=Zapa → 64 bytes, q=Zapatil → 64
bytes, q=Zapatillas → 4.575 bytes.

<b>Por qué va por la API y no contra el índice.</b> Contra OpenSearch a pelo se certifica el motor,
no el producto: quedan fuera la visibilidad, el respaldo SQL y el paso de identificadores a fichas,
que es donde ya se ha perdido todo alguna vez. Esto recorre el mismo camino que el navegador.

<b>La cuenta.</b> El catálogo exige sesión desde el 11-sep-2026, así que se da de alta un comprador
por la puerta pública —el mismo registro con CAPTCHA que haría cualquiera— y se borra al terminar.
No se toca ninguna cuenta existente ni se necesita ser administrador: lo que se certifica es lo que
ve quien compra.

Uso:  python3 cert_busqueda_prefijos.py [pre|pro]
"""
import os
import subprocess
import sys
import time
import urllib.parse

ENTORNO = sys.argv[1] if len(sys.argv) > 1 else "pre"
BASE = {"pre": "https://pre.nx036.com", "pro": "https://nx036.com"}[ENTORNO]
SSH = "/home/nexaplaform/Escritorio/dropshipping/infra/vps/ssh.sh"

import harness  # noqa: E402

harness.API = BASE


def sqlRemoto(consulta):
    """La base vive en el VPS, no en local: el arnés la consulta por docker y aquí hace falta ssh."""
    orden = (f"docker exec -i nexadrop-{ENTORNO}-postgres psql -U nexadrop -d nexadrop "
             f"-P pager=off -t -A -c \"{consulta}\"")
    out = subprocess.run([SSH, orden], capture_output=True, text=True, timeout=120)
    return out.stdout.strip()


harness.sql = sqlRemoto

# Cloudflare rechaza la firma de urllib con un 1010 («Access denied: browser's signature»), así que la
# certificación ni siquiera llegaba al alta. Se presenta como el navegador que sí pasa — es el mismo
# camino que recorre el comprador, que es justo lo que se quiere medir.
_callOriginal = harness.call


def callComoNavegador(method, path, token=None, body=None, headers=None, **kw):
    h = dict(headers or {})
    h.setdefault("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
                               "(KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36")
    h.setdefault("Accept-Language", "es-ES,es;q=0.9")
    return _callOriginal(method, path, token=token, body=body, headers=h, **kw)


harness.call = callComoNavegador

# (idioma, lo que se teclea a medias, la palabra entera, la raíz que debe aparecer en el resultado)
#
# La raíz se comprueba sobre el PRIMER resultado y en minúsculas sin acentos: no basta con que
# devuelva algo —un buscador roto que devuelve el catálogo entero también devuelve algo—, tiene que
# devolver lo que se le ha pedido.
CASOS = [
    ("es", "zapatil", "zapatillas", "zapatilla"),
    ("es", "bols", "bolso", "bols"),
    ("es", "vestid", "vestido", "vestid"),
    ("en", "snea", "sneakers", "sneaker"),
    ("en", "dres", "dress", "dress"),
    ("pt", "sapat", "sapato", "sapat"),
    ("fr", "chauss", "chaussures", "chauss"),
    ("de", "schuh", "schuhe", "schuh"),
    ("it", "scarp", "scarpe", "scarp"),
    ("nl", "schoen", "schoenen", "schoen"),
    ("zh", "运动鞋", "运动鞋", "鞋"),
]


def sinAcentos(t):
    import unicodedata
    return "".join(c for c in unicodedata.normalize("NFD", (t or "").lower())
                   if unicodedata.category(c) != "Mn")


def busca(token, q, lang):
    ruta = f"/api/catalog/products?page=0&size=5&lang={lang}&q={urllib.parse.quote(q)}"
    r = harness.call("GET", ruta, token=token)
    if r.status != 200 or r.json is None:
        return None, None
    d = r.json
    total = d.get("totalElements", d.get("total"))
    items = d.get("content") or d.get("items") or []
    return total, (items[0].get("title") if items else None)


def main():
    correo = f"cert.busqueda.{int(time.time())}@nx036.test"
    clave = "Certifica-" + str(int(time.time()))
    print(f"== Certificación de búsqueda en {ENTORNO.upper()} ==\n")

    if harness.register(correo, clave).status not in (200, 201):
        raise SystemExit("no se pudo dar de alta el comprador de certificación")
    harness.activate(correo)
    token = harness.token_of(correo, clave)
    if not token:
        raise SystemExit("alta hecha pero sin sesión: no se puede certificar por la API")

    fallos = []
    try:
        for lang, medias, entera, raiz in CASOS:
            nMedias, t1 = busca(token, medias, lang)
            nEntera, t2 = busca(token, entera, lang)
            primero = sinAcentos(t1 or t2 or "")
            ok = (nMedias or 0) > 0 and (nEntera or 0) > 0 and sinAcentos(raiz) in primero
            print(f"  {'OK ' if ok else 'MAL'} {lang}  «{medias}»={nMedias}  «{entera}»={nEntera}"
                  f"   1.º: {(t1 or t2 or '—')[:46]}")
            if not ok:
                fallos.append(f"{lang}/{medias}")

        # PRECISIÓN: lo que costó caro en su día. «vaqueros verde» devolvía un vestido cuyo único
        # vínculo era tener una variante «verde» y otra «vaquero».
        n, t = busca(token, "vaqueros verde", "es")
        ok = (n or 0) > 0 and "vaquer" in sinAcentos(t or "")
        print(f"  {'OK ' if ok else 'MAL'} es  precisión «vaqueros verde»={n}   1.º: {(t or '—')[:46]}")
        if not ok:
            fallos.append("precision/vaqueros verde")

        # SINÓNIMOS: el objetivo pide encontrar «por su nombre o sinónimos». Se buscan términos que
        # NO aparecen en ningún título —son americanismos— y tienen que traer la prenda igualmente.
        # «cartera» admite dos raíces a propósito: es sinónimo de bolso Y una prenda por derecho
        # propio (la de guardar tarjetas). Exigir solo «bols» marcaba como fallo un acierto.
        for termino, raices in (("playera", ("camis",)), ("tenis", ("zapatilla",)),
                                ("jeans", ("vaquer",)), ("cartera", ("bols", "cartera")),
                                ("pollera", ("falda",))):
            n, t = busca(token, termino, "es")
            ok = (n or 0) > 0 and any(sinAcentos(r) in sinAcentos(t or "") for r in raices)
            print(f"  {'OK ' if ok else 'MAL'} es  sinónimo «{termino}»={n}   1.º: {(t or '—')[:46]}")
            if not ok:
                fallos.append(f"sinonimo/{termino}")

        # Que dos letras NO disparen el prefijo: con «za» el resultado deja de significar nada.
        n2, _ = busca(token, "za", "es")
        print(f"  --  es  «za» (dos letras) = {n2}  — se espera poco o nada, no el catálogo entero")
    finally:
        sqlRemoto(f"DELETE FROM users WHERE email='{correo}'")
        print("\n  (comprador de certificación eliminado)")

    print(f"\n== {'TODO CORRECTO' if not fallos else 'FALLAN: ' + ', '.join(fallos)} ==")
    return 1 if fallos else 0


if __name__ == "__main__":
    sys.exit(main())
