#!/usr/bin/env python3
"""Lanza la certificación de búsqueda EN EL NAVEGADOR contra un entorno real.

Prepara lo que la prueba no puede prepararse sola —una cuenta de comprador y el título exacto de un
producto que exista en ese entorno—, ejecuta Playwright y borra la cuenta pase lo que pase.

Por qué una cuenta propia: el catálogo exige sesión desde el 11-sep-2026. Se da de alta por la
puerta pública, como cualquier comprador, y se borra al terminar. No se toca ninguna cuenta real.

Uso:  python3 cert_busqueda_navegador.py [pre|pro]
"""
import json
import os
import pathlib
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


# Las credenciales viven FUERA del repositorio: una contraseña commiteada es una contraseña
# publicada, aunque sea de una cuenta de usar y tirar.
#
# Y fuera de /tmp, que es compartido y escribible por todos: allí el fichero nacía legible por
# cualquier usuario de la máquina y expuesto a que otro dejara un enlace simbólico en su sitio. Va al
# caché del propio usuario, con el directorio y el fichero cerrados a su dueño.
BASE_ESTADO = pathlib.Path(os.environ.get("CERT_ESTADO", pathlib.Path.home() / ".cache" / "cert-busqueda"))
GUARDADO = BASE_ESTADO / f"{ENTORNO}.json"


def guardaCredenciales(correo, clave):
    BASE_ESTADO.mkdir(parents=True, exist_ok=True, mode=0o700)
    os.chmod(BASE_ESTADO, 0o700)
    # O_NOFOLLOW para que un enlace simbólico puesto en medio no desvíe la escritura a otro sitio.
    fd = os.open(GUARDADO, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "w") as f:
        json.dump({"correo": correo, "clave": clave}, f)


def credencialesGuardadas():
    """Lo guardado, solo si el directorio es NUESTRO: si no, se ignora y se da de alta otra cuenta."""
    if not GUARDADO.exists():
        return None
    if BASE_ESTADO.stat().st_uid != os.getuid() or GUARDADO.stat().st_uid != os.getuid():
        print("   (aviso: el estado guardado no es de este usuario — se ignora)")
        return None
    return json.loads(GUARDADO.read_text())


def compradorDeCertificacion():
    """Una sola cuenta para toda la certificación, reutilizada entre ejecuciones.

    <p>El alta real está limitada por IP con una ventana de UNA HORA —y es correcto que lo esté—, así
    que dar de alta una cuenta por ejecución agota el cupo a la tercera y deja la certificación sin
    poder correr. Se crea una, se guarda y se reutiliza mientras siga activa.
    """
    datos = credencialesGuardadas()
    if datos:
        if harness.token_of(datos["correo"], datos["clave"]):
            print(f"   (reutilizando el comprador {datos['correo']})")
            return datos["correo"], datos["clave"], False
    correo = f"cert.navegador.{int(time.time())}@nx036.test"
    # Con dígitos: la política los exige y sin ellos el alta responde 422 sin decir cuál es el campo.
    clave = f"Certifica-{int(time.time())}ab"
    r = harness.register(correo, clave)
    if r.status == 429:
        raise SystemExit("cupo de altas agotado (429): espera a que pase la ventana de una hora")
    if r.status not in (200, 201):
        raise SystemExit(f"no se pudo dar de alta el comprador: {r.status} {r.body[:160]}")
    harness.activate(correo)
    if not harness.token_of(correo, clave):
        sql(f"DELETE FROM users WHERE email='{correo}'")
        raise SystemExit("alta hecha pero sin sesión")
    guardaCredenciales(correo, clave)
    return correo, clave, True


def main():
    correo, clave, _ = compradorDeCertificacion()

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
    # `--solo <patron>` certifica solo los casos que encajan. Hace falta porque un entorno puede tener
    # el código al día y una parte del índice sin aplicar —los analizadores de sinónimos se añaden a
    # mano, con el índice cerrado unos segundos—, y entonces certificar el resto es más útil que una
    # certificación en rojo por algo que todavía no está puesto.
    # `--spec <ruta>` elige qué certificar; por defecto, la búsqueda. El alta del comprador, el
    # idioma de referencia y el borrado de la cuenta son los mismos para cualquier certificación que
    # entre como un comprador real, así que no merecen un lanzador propio por cada una.
    spec = "e2e/certificacion/busqueda.spec.ts"
    if "--spec" in sys.argv:
        spec = sys.argv[sys.argv.index("--spec") + 1]
    orden = ["npx", "playwright", "test", spec, "--reporter=list", "--workers=2"]
    if "--solo" in sys.argv:
        orden += ["-g", sys.argv[sys.argv.index("--solo") + 1]]
    r = subprocess.run(orden, cwd=os.environ.get("CERT_FRONT", f"{RAIZ}/front-nx036"), env=entorno, timeout=2400)
    if "--conserva" not in sys.argv:
        sql(f"DELETE FROM users WHERE email='{correo}'")
        GUARDADO.unlink(missing_ok=True)
        print("\n  (comprador de certificación eliminado)")
    return r.returncode


if __name__ == "__main__":
    sys.exit(main())
