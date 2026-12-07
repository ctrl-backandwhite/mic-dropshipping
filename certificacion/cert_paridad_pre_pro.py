#!/usr/bin/env python3
"""Mide si PRO es una RÉPLICA FIEL de lo que PRE tiene verificado.

El catálogo de PRO se alimenta solo del bus de Kafka: lo que no llega, o llega distinto, no avisa a
nadie. Este script lo mide leyendo las DOS bases —solo lectura, ninguna escritura— y comparando:

  * las tablas de referencia de las que dependen el envío y la aduana
    (category_customs_profile, category, country_customs_rule, carrier_channel_rule);
  * producto a producto, por `external_id`: partida, batería, origen, material, uso, pesos del
    producto, variantes sin peso, slug de categoría, estado, nº de variantes y variantes inactivas;
  * los verificados de PRE que no existen en PRO, con el estado de su anuncio (`bus_estado`): un
    ANUNCIADO que no llegó es el síntoma de un descarte que nadie vio.

Salida legible y CÓDIGO DE SALIDA: 0 = sin diferencias, 1 = hay diferencias, 2 = una consulta falló
(sin datos fiables no se afirma nada). `infra/vps/psql.sh` devuelve 0 aunque la consulta falle, así que
aquí se valida a mano que cada salida no esté vacía ni lleve un `ERROR`.

    python3 cert_paridad_pre_pro.py                   # PRE contra PRO
    python3 cert_paridad_pre_pro.py --muestra 25      # más ejemplos por diferencia
    python3 cert_paridad_pre_pro.py --ids-fuera-de-paridad fuera.txt
                                                      # los external_id que difieren, uno por línea:
                                                      # es la lista que se da a POST /bus/reanunciar

Se lanza antes y después de promover, por una persona. No se ejecuta solo.
"""
import argparse
import collections
import csv
import io
import json
import os
import subprocess
import sys
import tempfile

RAIZ = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
PSQL = os.path.join(RAIZ, "infra", "vps", "psql.sh")

# Columnas que difieren entre bases por construcción y no dicen nada de la réplica.
RUIDO = ("id", "created_at", "updated_at")


class ConsultaFallida(Exception):
    """La consulta no devolvió datos fiables: ni vacío ni con ERROR de psql."""


class TablaAusente(Exception):
    """La tabla no existe en ese entorno (p. ej. PRO sin las migraciones recientes)."""


def lanzar(entorno, consulta):
    """Ejecuta `consulta` (un SELECT) en el entorno y devuelve sus filas como dicts."""
    sql = f"COPY ({consulta}) TO STDOUT WITH (FORMAT csv, HEADER true);\n"
    with tempfile.NamedTemporaryFile("w", suffix=".sql", delete=False) as f:
        f.write(sql)
        ruta = f.name
    try:
        r = subprocess.run([PSQL, entorno, ruta], capture_output=True, text=True, timeout=240)
    finally:
        os.unlink(ruta)
    salida, errores = r.stdout, r.stderr
    texto = salida + errores
    if "does not exist" in texto and "relation" in texto:
        raise TablaAusente(entorno)
    if "ERROR" in texto or r.returncode != 0:
        raise ConsultaFallida(f"{entorno}: {texto.strip()[:300]}")
    # Con cabecera una consulta buena nunca sale vacía: vacío es que algo no llegó (VPS caído, SSH…).
    if not salida.strip():
        raise ConsultaFallida(f"{entorno}: salida vacía (¿VPS inaccesible?) {errores.strip()[:200]}")
    return list(csv.DictReader(io.StringIO(salida)))


def sin_ruido(fila_json):
    datos = json.loads(fila_json)
    return {k: v for k, v in datos.items() if k not in RUIDO}


# ───────────────────────────────────────────────────────────── tablas de referencia

REFERENCIAS = [
    ("category_customs_profile", "category_slug",
     "SELECT category_slug AS clave, to_jsonb(t) AS fila FROM category_customs_profile t"),
    ("category", "slug",
     "SELECT c.slug AS clave, jsonb_build_object('slug', c.slug, 'padre', p.slug, 'activa', c.active) AS fila "
     "FROM category c LEFT JOIN category p ON p.id = c.parent_id"),
    ("country_customs_rule", "country_code",
     "SELECT country_code AS clave, to_jsonb(t) AS fila FROM country_customs_rule t"),
    ("carrier_channel_rule", "carrier + channel_code",
     "SELECT carrier || '/' || channel_code AS clave, to_jsonb(t) AS fila FROM carrier_channel_rule t"),
]


def leer_referencia(entorno, consulta):
    filas = lanzar(entorno, consulta)
    return {f["clave"]: sin_ruido(f["fila"]) for f in filas}


def comparar_referencia(nombre, clave, consulta, muestra):
    """Devuelve (lineas, diferencias)."""
    try:
        pre = leer_referencia("pre", consulta)
    except TablaAusente:
        return [f"  {nombre}: la tabla NO existe en PRE"], 1
    try:
        pro = leer_referencia("pro", consulta)
    except TablaAusente:
        return [f"  {nombre}: la tabla NO existe en PRO ({len(pre)} filas en PRE)"], 1
    solo_pre = sorted(set(pre) - set(pro))
    solo_pro = sorted(set(pro) - set(pre))
    distintas = []
    for k in sorted(set(pre) & set(pro)):
        campos = sorted(c for c in set(pre[k]) | set(pro[k]) if pre[k].get(c) != pro[k].get(c))
        if campos:
            distintas.append((k, campos))
    lineas = [f"  {nombre} ({len(pre)} en PRE, {len(pro)} en PRO; clave: {clave})"]
    if not (solo_pre or solo_pro or distintas):
        return lineas[:1] + ["    idénticas"], 0
    if solo_pre:
        lineas.append(f"    solo en PRE: {len(solo_pre)}  p. ej. {', '.join(solo_pre[:muestra])}")
    if solo_pro:
        lineas.append(f"    solo en PRO: {len(solo_pro)}  p. ej. {', '.join(solo_pro[:muestra])}")
    if distintas:
        por_campo = collections.Counter(c for _, cs in distintas for c in cs)
        lineas.append(f"    filas con valores distintos: {len(distintas)}  columnas: "
                      + ", ".join(f"{c} ({n})" for c, n in por_campo.most_common()))
        for k, campos in distintas[:muestra]:
            detalle = "; ".join(f"{c}: PRE={pre[k].get(c)!r} PRO={pro[k].get(c)!r}" for c in campos)
            lineas.append(f"      {k}  {detalle}")
    return lineas, len(solo_pre) + len(solo_pro) + len(distintas)


# ───────────────────────────────────────────────────────────── productos

PRODUCTOS = """
SELECT p.external_id AS clave, p.status AS estado, p.verified AS verificado, p.bus_estado,
       p.hs_code AS partida, p.battery_type AS bateria, p.country_of_origin AS origen,
       p.customs_material AS material, p.customs_usage AS uso,
       p.weight_grams AS peso_producto, p.package_weight_grams AS peso_paquete,
       c.slug AS categoria,
       (SELECT count(*) FROM product_variant v WHERE v.product_id = p.id) AS n_variantes,
       (SELECT count(*) FROM product_variant v WHERE v.product_id = p.id AND NOT v.active) AS n_inactivas,
       (SELECT count(*) FROM product_variant v WHERE v.product_id = p.id
          AND coalesce(v.weight_grams, 0) = 0 AND coalesce(v.package_weight_grams, 0) = 0) AS n_sin_peso
FROM product p LEFT JOIN category c ON c.id = p.category_id
"""

# (campo, etiqueta) en el orden en que se muestran.
CAMPOS = [
    ("partida", "partida arancelaria"), ("bateria", "batería"), ("origen", "país de origen"),
    ("material", "material"), ("uso", "uso aduanero"), ("peso_producto", "peso del producto"),
    ("peso_paquete", "peso del paquete"), ("categoria", "slug de categoría"), ("estado", "estado"),
    ("n_variantes", "nº de variantes"), ("n_inactivas", "variantes inactivas"),
    ("n_sin_peso", "variantes sin peso"),
]


def leer_productos(entorno):
    return {f["clave"]: f for f in lanzar(entorno, PRODUCTOS.replace("\n", " "))}


def comparar_productos(muestra):
    """Devuelve (lineas, total_diferencias, ids_fuera_de_paridad)."""
    pre = leer_productos("pre")
    pro = leer_productos("pro")
    lineas = [f"  {len(pre)} productos en PRE, {len(pro)} en PRO"]
    fuera = set()
    total = 0

    solo_pro = sorted(set(pro) - set(pre))
    if solo_pro:
        total += len(solo_pro)
        lineas.append(f"  en PRO y NO en PRE: {len(solo_pro)}  p. ej. {', '.join(solo_pro[:muestra])}")

    comunes = sorted(set(pre) & set(pro))
    for campo, etiqueta in CAMPOS:
        distintos = [k for k in comunes if pre[k][campo] != pro[k][campo]]
        if not distintos:
            lineas.append(f"  {etiqueta}: coincide en los {len(comunes)} comunes")
            continue
        total += len(distintos)
        fuera.update(distintos)
        lineas.append(f"  {etiqueta}: DIFIERE en {len(distintos)} de {len(comunes)}")
        for k in distintos[:muestra]:
            lineas.append(f"      {k}  PRE={pre[k][campo] or '∅'}  PRO={pro[k][campo] or '∅'}")

    # Lo verificado y activo en PRE que PRO no tiene: el hueco que no avisa.
    ausentes = [k for k, f in pre.items() if k not in pro and f["verificado"] == "t" and f["estado"] == "ACTIVE"]
    if ausentes:
        total += len(ausentes)
        fuera.update(ausentes)
        por_estado = collections.Counter(pre[k]["bus_estado"] or "(sin anunciar)" for k in ausentes)
        lineas.append(f"  verificados y ACTIVE en PRE que NO existen en PRO: {len(ausentes)}")
        lineas.append("      por estado del anuncio en PRE: "
                      + ", ".join(f"{e}={n}" for e, n in por_estado.most_common()))
        lineas.append("      (ANUNCIADO que no llegó = descartado en destino sin que nadie lo viera)")
        lineas.append("      p. ej. " + ", ".join(sorted(ausentes)[:muestra]))
    else:
        lineas.append("  todos los verificados y ACTIVE de PRE existen en PRO")

    # Verificados de PRE con la aduana incompleta: la puerta de origen no los anunciará.
    incompletos = [k for k, f in pre.items() if f["verificado"] == "t"
                   and (not f["partida"] or not f["origen"] or (not f["peso_producto"] and not f["peso_paquete"]))]
    lineas.append(f"  verificados en PRE con partida, origen o peso vacíos (no se anunciarán): {len(incompletos)}"
                  + (f"  p. ej. {', '.join(sorted(incompletos)[:muestra])}" if incompletos else ""))
    return lineas, total, sorted(fuera)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--muestra", type=int, default=8, help="ejemplos por diferencia (por defecto 8)")
    ap.add_argument("--ids-fuera-de-paridad", metavar="FICHERO",
                    help="escribe los external_id que difieren o faltan en PRO, uno por línea")
    args = ap.parse_args()
    if not os.access(PSQL, os.X_OK):
        print(f"No encuentro {PSQL}", file=sys.stderr)
        return 2

    total = 0
    fuera = []
    try:
        print("== Tablas de referencia ==")
        for nombre, clave, consulta in REFERENCIAS:
            lineas, n = comparar_referencia(nombre, clave, consulta, args.muestra)
            print("\n".join(lineas))
            total += n
        print("\n== Productos, por external_id ==")
        lineas, n, fuera = comparar_productos(args.muestra)
        print("\n".join(lineas))
        total += n
    except ConsultaFallida as e:
        print(f"\nCONSULTA FALLIDA, sin datos fiables: {e}", file=sys.stderr)
        return 2

    if args.ids_fuera_de_paridad:
        with open(args.ids_fuera_de_paridad, "w") as f:
            f.write("\n".join(fuera) + ("\n" if fuera else ""))
        print(f"\n{len(fuera)} external_id escritos en {args.ids_fuera_de_paridad}")

    print(f"\nRESULTADO: {'SIN diferencias' if total == 0 else f'{total} diferencias'}")
    return 0 if total == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
