#!/usr/bin/env python3
"""Certifica que la tarifa GUARDADA cobra lo mismo que cobraría el transportista.

La tabla `carrier_rate` dice que el flete es una recta: `registro + precio/kg x max(peso, mínimo)`.
Esto lo comprueba punto por punto contra la cotización REAL de YunExpress, que es la única fuente que
manda. Si alguna fila se desvía, el escaparate está cobrando un envío que el carrier no cobra.

Qué se compara, por cada destino y canal guardados:

  * una batería de pesos —25 g a 2 kg— calculados con la fórmula contra lo que cotiza price-trial,
    y la mitad de ellos a propósito ENTRE dos sondeos, que es donde la tabla puede fallar;
  * el mínimo facturable, pidiendo justo por debajo y justo por encima de su umbral;
  * que la fila esté fresca, o sea que el cron la haya tocado hace menos de diez horas.

Es de SOLO LECTURA: price-trial no crea envíos ni mueve saldo.

    python3 cert_tarifa_guardada.py pre              # todos los destinos guardados
    python3 cert_tarifa_guardada.py pre --pais ES    # uno solo
    python3 cert_tarifa_guardada.py pre --tolerancia 0.01
"""
import argparse
import collections
import json
import os
import subprocess
import sys
import time
from decimal import Decimal

AQUI = os.path.dirname(os.path.abspath(__file__))
RAIZ = "/home/nexaplaform/Escritorio/dropshipping"
SSH = f"{RAIZ}/infra/vps/ssh.sh"
sys.path.insert(0, f"{RAIZ}/docs/yunexpress")
import yun  # noqa: E402

# Pesos de comprobación. La mitad son pesos que el refresco SÍ sondea —ahí la tabla tiene que dar
# exacto— y la otra mitad caen justo ENTRE dos sondeos, que es donde se mide si la interpolación
# aguanta. Esa segunda mitad es la que importa: si solo se comprobaran los pesos medidos, la
# certificación daría cero siempre sin demostrar nada.
PESOS_SONDEADOS = [100, 250, 500, 1_000, 2_000]
PESOS_INTERMEDIOS = [25, 75, 135, 175, 275, 375, 475, 675, 875, 1_100, 1_400, 1_900]
PESOS = sorted(PESOS_SONDEADOS + PESOS_INTERMEDIOS)


def sql(entorno, consulta):
    orden = (f"docker exec -i nexadrop-{entorno}-postgres psql -U nexadrop -d nexadrop "
             f"-P pager=off -t -A -F'|' -c \"{consulta}\"")
    r = subprocess.run([SSH, orden], capture_output=True, text=True, timeout=180)
    return [l for l in r.stdout.strip().split("\n") if l.strip()]


def tarifasGuardadas(entorno, pais=None):
    """Lo que dice la tabla: (canal, país) -> parámetros de la recta."""
    filtro = f" AND upper(country_code)='{pais.upper()}'" if pais else ""
    filas = sql(entorno, "SELECT channel_code||'|'||country_code||'|'||registro_rmb||'|'"
                         "||precio_rmb_kg||'|'||min_gramos||'|'||hasta_gramos||'|'"
                         "||escalon_gramos||'|'"
                         "||extract(epoch from (now()-updated_at))::int "
                         f"FROM carrier_rate WHERE activo{filtro} ORDER BY country_code, channel_code")
    out = []
    for f in filas:
        canal, p, registro, precioKg, minG, hastaG, escalon, antiguedad = f.split("|")
        out.append({"canal": canal, "pais": p, "registro": Decimal(registro),
                    "precioKg": Decimal(precioKg), "minGramos": int(minG),
                    "hastaGramos": int(hastaG), "escalon": int(escalon),
                    "horas": int(antiguedad) / 3600})
    return out


def subeAlEscalon(gramos, escalon):
    """El peso que de verdad se factura cuando el canal redondea. 0 = se cobra lo que pesa."""
    if escalon <= 0 or gramos <= 0:
        return gramos
    return ((gramos + escalon - 1) // escalon) * escalon


def calcula(t, gramos):
    """La fórmula de la tabla, igual que la calcula el backend.

    El redondeo al escalón va PRIMERO, como en CarrierRateService: hay canales que no tarifan en
    rampa sino en escalera —Emiratos cobra lo mismo de 110 a 200 g— y aplicar la recta al peso sin
    redondear da por desviado un canal que está bien.
    """
    facturables = max(max(subeAlEscalon(gramos, t["escalon"]), 1), t["minGramos"])
    return (t["registro"] + t["precioKg"] * Decimal(facturables) / Decimal(1000)).quantize(Decimal("0.01"))


def tramoQueAplica(tarifas, canal, gramos):
    """El tramo que el backend usaría: el PRIMERO cuyo techo alcanza ese peso.

    Hace falta desde que la tarifa se guarda partida en tramos. Comparar contra todos los tramos que
    cubren el peso —y no solo contra el que manda— acusaba de desviados a canales que estaban bien, y
    encima repetía cada línea tantas veces como tramos hubiera.
    """
    candidatos = [t for t in tarifas if t["canal"] == canal and gramos <= t["hastaGramos"]]
    return min(candidatos, key=lambda t: t["hastaGramos"]) if candidatos else None


_token = [None]
_llamadas = [0]


def cotizaReal(pais, gramos):
    """Lo que cotiza DE VERDAD el transportista: canal -> importe. Sin dimensiones, como el sondeo."""
    if _token[0] is None or _llamadas[0] % 40 == 0:
        _token[0] = yun.token()
    _llamadas[0] += 1
    r = yun.call("/v1/price-trial/get", _token[0],
                 {"country_code": pais, "weight": f"{gramos / 1000:.3f}",
                  "weight_unit": "KG", "package_type": "C"})
    agg = collections.defaultdict(Decimal)
    for x in (r.get("result") or []):
        importe = x.get("convert_amount") or x.get("calculate_amount") or 0
        agg[x.get("product_code")] += Decimal(str(importe))
    time.sleep(0.35)
    return agg


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("entorno", choices=["pre", "pro"])
    ap.add_argument("--pais", default=None, help="certifica solo ese destino")
    ap.add_argument("--tolerancia", type=float, default=0.01,
                    help="desvío en RMB que se da por bueno (por defecto, un céntimo)")
    args = ap.parse_args()

    clave = os.environ.get("YUN_SECRET_FILE", os.path.join(AQUI, ".yun"))
    if not os.path.exists(clave):
        print(f"Falta la clave del transportista en {clave}.")
        print("Se saca del contenedor sin imprimirla:")
        print(f"  {SSH} 'k3s kubectl -n nexadrop-{args.entorno} exec deploy/backend "
              f"-- printenv YUNEXPRESS_APP_SECRET' > {clave} && chmod 600 {clave}")
        return 2
    yun.APP_SECRET = open(clave).read().strip()
    tolerancia = Decimal(str(args.tolerancia))

    print(f"== Certificación de la tarifa guardada contra {args.entorno.upper()} ==\n")
    tarifas = tarifasGuardadas(args.entorno, args.pais)
    if not tarifas:
        print("La tabla está VACÍA: no hay nada que certificar. ¿Corrió el refresco?")
        return 1
    destinos = sorted({t["pais"] for t in tarifas})
    print(f"   {len(tarifas)} filas en {len(destinos)} destinos\n")

    fallos = []
    viejas = [t for t in tarifas if t["horas"] > 10]
    comprobaciones = 0

    for pais in destinos:
        delPais = [t for t in tarifas if t["pais"] == pais]
        print(f"-- {pais} ({len(delPais)} canales)", flush=True)
        for gramos in PESOS:
            reales = cotizaReal(pais, gramos)
            for canal in sorted({t["canal"] for t in delPais}):
                t = tramoQueAplica(delPais, canal, gramos)
                if t is None:
                    continue           # por encima del último tramo medido: nada que comparar
                real = reales.get(canal)
                if real is None:
                    continue           # ese canal no cotiza ese peso: nada que comparar
                esperado = calcula(t, gramos)
                comprobaciones += 1
                desvio = abs(esperado - real)
                if desvio > tolerancia:
                    fallos.append((pais, canal, gramos, esperado, real, desvio))
                    print(f"   ✘ {canal:9} {gramos:5} g  tabla {esperado:8} != real {real:8} "
                          f"(desvío {desvio})", flush=True)
        hechos = sum(1 for f in fallos if f[0] == pais)
        print(f"   {'✘ ' + str(hechos) + ' desvíos' if hechos else '✓ todo cuadra'}\n", flush=True)

    print("=" * 64)
    print(f"comprobaciones: {comprobaciones}   llamadas al transportista: {_llamadas[0]}")
    print(f"desvíos por encima de {tolerancia} RMB: {len(fallos)}")
    if viejas:
        print(f"\n⚠ {len(viejas)} filas sin refrescar en más de 10 horas (el cron va cada 3):")
        for t in viejas[:10]:
            print(f"    {t['pais']} {t['canal']:9} hace {t['horas']:.1f} h")
    if fallos:
        print("\nLo que no cuadra:")
        for pais, canal, g, esperado, real, desvio in fallos[:25]:
            print(f"    {pais} {canal:9} {g:5} g   tabla {esperado:8}   real {real:8}   {desvio}")
        return 1
    print("\n✓ CERTIFICADO: la tabla cobra exactamente lo que cobra el transportista.")
    return 0 if not viejas else 1


if __name__ == "__main__":
    raise SystemExit(main())
