#!/usr/bin/env python3
"""¿Cotizar desde la tabla es de verdad más rápido que preguntárselo al transportista?

La tabla existe para quitar una llamada externa del camino de compra. Esto lo mide en vez de
suponerlo, porque una caché que no acelera solo añade una cosa más que puede desfasarse.

**Se mide DENTRO del clúster, contra la IP del servicio.** Desde fuera, entre la red y el CDN se
cuelan cuatrocientos milisegundos que no son de la aplicación: el mismo listado tarda 505 ms desde
casa y 4 ms desde dentro. Midiendo por fuera, cualquier mejora del servidor queda enterrada bajo el
ruido de la red.

Se mira la MEDIANA y el percentil 90, no la media: un par de respuestas lentas mueven la media y
esconden cómo va el caso normal.

    python3 cert_rendimiento_tarifa.py pre
"""
import argparse
import os
import statistics
import subprocess
import sys
import time

AQUI = os.path.dirname(os.path.abspath(__file__))
RAIZ = "/home/nexaplaform/Escritorio/dropshipping"
SSH = f"{RAIZ}/infra/vps/ssh.sh"
sys.path.insert(0, f"{RAIZ}/docs/yunexpress")

REPETICIONES = 15

# Por encima de esto, la respuesta deja de ser imperceptible para quien compra. Es un objetivo de
# SERVIDOR: lo que tarde la red va aparte y no se arregla aquí.
OBJETIVO_MS = 150


def dentroDelCluster(entorno, rutas):
    """Mide cada ruta desde dentro del clúster y devuelve {ruta: [ms...]}.

    Todo en UNA conexión ssh: abrir una por medida falsearía el resultado y, de paso, fail2ban
    acabaría baneando la IP.
    """
    guion = (
        f'IP=$(k3s kubectl -n nexadrop-{entorno} get svc backend '
        f'-o jsonpath="{{.spec.clusterIP}}"); '
        'for ruta in ' + " ".join(f"'{r}'" for r in rutas) + '; do '
        f'for i in $(seq 1 {REPETICIONES}); do '
        'printf "%s %s %s\\n" "$ruta" '
        '"$(curl -s -o /dev/null -w "%{time_total}" "http://$IP:80$ruta")" '
        '"$(curl -s -o /dev/null -w "%{http_code}" "http://$IP:80$ruta")"; '
        'done; done')
    r = subprocess.run([SSH, guion], capture_output=True, text=True, timeout=900)
    out = {}
    for linea in r.stdout.strip().split("\n"):
        partes = linea.split()
        if len(partes) != 3:
            continue
        ruta, segundos, codigo = partes
        try:
            out.setdefault(ruta, {"ms": [], "codigos": set()})["ms"].append(float(segundos) * 1000)
            out[ruta]["codigos"].add(codigo)
        except ValueError:
            continue
    return out


def informa(nombre, datos):
    """Imprime mediana y p90, y devuelve la mediana. Un código que no sea 200 invalida la medida."""
    if not datos or not datos["ms"]:
        print(f"  {nombre:44} (sin medida)")
        return None
    ms = sorted(datos["ms"])
    p90 = ms[min(len(ms) - 1, int(len(ms) * 0.9))]
    codigos = ",".join(sorted(datos["codigos"]))
    aviso = "" if codigos == "200" else f"   <- HTTP {codigos}, la medida NO vale"
    print(f"  {nombre:44} mediana {statistics.median(ms):6.0f} ms   p90 {p90:6.0f} ms{aviso}")
    return statistics.median(ms) if codigos == "200" else None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("entorno", choices=["pre", "pro"])
    args = ap.parse_args()

    print(f"== Rendimiento de la tarifa guardada contra {args.entorno.upper()} ==\n")

    # 1. Lo que costaba cada cotización ANTES: una llamada al transportista. Esta sí va por internet
    #    porque el transportista está fuera — es justo el coste que la tabla viene a quitar.
    clave = os.path.join(AQUI, ".yun")
    conCarrier = None
    if os.path.exists(clave):
        import yun
        yun.APP_SECRET = open(clave).read().strip()
        tok = yun.token()
        tiempos = []
        for _ in range(8):
            t0 = time.perf_counter()
            try:
                yun.call("/v1/price-trial/get", tok, {"country_code": "ES", "weight": "0.500",
                                                      "weight_unit": "KG", "package_type": "C"})
            except Exception:                                      # noqa: BLE001
                pass
            tiempos.append((time.perf_counter() - t0) * 1000)
        conCarrier = statistics.median(tiempos)
        print("ANTES — una llamada al transportista por cada cotización:")
        print(f"  {'price-trial (YunExpress, por internet)':44} mediana {conCarrier:6.0f} ms\n")

    # 2. Lo que cuesta AHORA, de puertas adentro.
    rutas = ["/api/shipping/countries", "/api/catalog/welcome/examples?lang=es",
             "/api/catalog/home/sections?lang=es&perSection=8", "/actuator/health"]
    print("AHORA — el escaparate desde dentro del clúster, con la tabla:")
    medidas = dentroDelCluster(args.entorno, rutas)
    paises = informa("países a los que se envía", medidas.get("/api/shipping/countries"))
    guia = informa("productos de la guía", medidas.get("/api/catalog/welcome/examples?lang=es"))
    portada = informa("portada", medidas.get("/api/catalog/home/sections?lang=es&perSection=8"))
    informa("salud (la referencia de qué cuesta una petición)", medidas.get("/actuator/health"))
    print()

    print("=" * 76)
    utiles = [v for v in (paises, guia, portada) if v is not None]
    if not utiles:
        print("No se pudo medir nada: revisa que los endpoints respondan 200.")
        return 1
    peor = max(utiles)
    if conCarrier:
        print(f"Preguntar la tarifa al transportista cuesta {conCarrier:.0f} ms.")
        print(f"Lo más lento del escaparate son {peor:.0f} ms.")
        print(f"-> La tabla quita del camino de compra una espera de ~{conCarrier:.0f} ms por cotización.")
        print()
    if peor > OBJETIVO_MS:
        print(f"⚠ Algo pasa de {OBJETIVO_MS} ms de servidor: conviene mirarlo antes de subir a producción.")
        return 1
    print(f"✓ Todo por debajo de {OBJETIVO_MS} ms de servidor.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
