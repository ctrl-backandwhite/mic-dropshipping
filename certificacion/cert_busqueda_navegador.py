#!/usr/bin/env python3
"""Lanza la certificación de búsqueda EN EL NAVEGADOR contra un entorno real.

Prepara lo que la prueba no puede prepararse sola —una cuenta de comprador y el título exacto de un
producto que exista en ese entorno—, ejecuta Playwright y borra la cuenta pase lo que pase.

Por qué una cuenta propia: el catálogo exige sesión desde el 11-sep-2026. Se da de alta por la
puerta pública, como cualquier comprador, y se borra al terminar. No se toca ninguna cuenta real.

Uso:  python3 cert_busqueda_navegador.py [pre|pro]
"""
import os
import subprocess
import sys
import time

ENTORNO = sys.argv[1] if len(sys.argv) > 1 else "pre"
BASE = {"pre": "https://pre.nx036.com", "pro": "https://nx036.com"}[ENTORNO]
RAIZ = "/home/nexaplaform/Escritorio/dropshipping"
SSH = f"{RAIZ}/infra/vps/ssh.sh"

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import harness  # noqa: E402

harness.API = BASE
_call = harness.call


def comoNavegador(method, path, token=None, body=None, headers=None, **kw):
    """Cloudflare rechaza la firma de urllib con un 1010; se presenta como el navegador que sí pasa."""
    h = dict(headers or {})
    h.setdefault("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
                               "(KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36")
    return _call(method, path, token=token, body=body, headers=h, **kw)


harness.call = comoNavegador


def sql(consulta):
    orden = (f"docker exec -i nexadrop-{ENTORNO}-postgres psql -U nexadrop -d nexadrop "
             f"-P pager=off -t -A -c \"{consulta}\"")
    return subprocess.run([SSH, orden], capture_output=True, text=True, timeout=180).stdout.strip()


harness.sql = sql


def main():
    correo = f"cert.navegador.{int(time.time())}@nx036.test"
    clave = "Certifica-" + str(int(time.time()))
    if harness.register(correo, clave).status not in (200, 201):
        raise SystemExit("no se pudo dar de alta el comprador de certificación")
    harness.activate(correo)
    if not harness.token_of(correo, clave):
        sql(f"DELETE FROM users WHERE email='{correo}'")
        raise SystemExit("alta hecha pero sin sesión")

    # Un título REAL del entorno: el caso de «nombre completo» no vale con uno inventado, y los
    # títulos difieren entre PRE y PRO.
    nombre = sql("SELECT t.title FROM product_translation t JOIN product p ON p.id=t.product_id "
                 "WHERE t.language='es' AND length(t.title) BETWEEN 25 AND 55 AND p.status='ACTIVE' "
                 "AND EXISTS (SELECT 1 FROM product_image i WHERE i.product_id=p.id AND i.cdn_url IS NOT NULL) "
                 "ORDER BY random() LIMIT 1").splitlines()
    entorno = dict(os.environ, CERT_BASE=BASE, CERT_EMAIL=correo, CERT_PASS=clave,
                   CERT_NOMBRE=(nombre[0] if nombre else ""))
    print(f"== Certificación en el navegador contra {ENTORNO.upper()} ==")
    print(f"   nombre completo de referencia: {entorno['CERT_NOMBRE'][:60]}\n")
    try:
        r = subprocess.run(["npx", "playwright", "test", "e2e/certificacion/busqueda.spec.ts",
                            "--reporter=list", "--workers=2"],
                           cwd=f"{RAIZ}/front-nx036", env=entorno, timeout=2400)
        return r.returncode
    finally:
        sql(f"DELETE FROM users WHERE email='{correo}'")
        print("\n  (comprador de certificación eliminado)")


if __name__ == "__main__":
    sys.exit(main())
