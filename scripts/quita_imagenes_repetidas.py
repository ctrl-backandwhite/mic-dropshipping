#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Quita las fotos REPETIDAS dentro de una misma ficha, dejando la primera.

    python3.12 backend/scripts/quita_imagenes_repetidas.py pre [DETAIL|GALLERY|MAIN] [--solo-auditar]

<b>Qué es un repetido.</b> Dos filas del MISMO producto y el MISMO papel que apuntan al MISMO
fichero. Y no coinciden por la URL de origen: 1688 sirve la misma foto bajo direcciones distintas y
es el espejado quien las unifica, porque nombra el objeto por el HASH DE SU CONTENIDO. Por eso el
duplicado solo se ve mirando `cdn_url`:

    position 28 | …c8e38fdff18a1cf5b7dca7a4303f8ca2e0cebe.jpg | origen N01ireG4e1ZIMs0HCnsF_!!…
    position 31 | …c8e38fdff18a1cf5b7dca7a4303f8ca2e0cebe.jpg | origen N01GlLr1a1ZIMs4kK2MC_!!…

<b>Se queda la de MENOR posición.</b> El orden de la galería es el de la ficha de origen y la regla
de carga es explícita: solo se QUITAN fotos, nunca se reordenan. Conservar la primera deja la tira
exactamente como estaba, con un hueco menos.

<b>Por qué es seguro borrar la fila.</b> Comprobado: NINGUNA clave externa apunta a `product_image`.
Y el fichero de MinIO no se toca —sigue referenciado por la fila que se queda—, que es justo la
trampa de [[objeto-compartido-por-varias-filas]]: varias filas comparten un objeto, así que borrar
el objeto al borrar una fila dejaría ciegas a las demás.

<b>Copia antes de borrar</b> en `respaldo_imagenes_repetidas`, con la fecha. Deshacerlo es un
INSERT ... SELECT desde esa tabla.
"""
import base64, gzip, subprocess, sys
from pathlib import Path

RAIZ = Path(__file__).resolve().parents[2]
SSH = RAIZ / 'infra' / 'vps' / 'ssh.sh'
PAPELES = ('DETAIL', 'GALLERY', 'MAIN')


def psql(entorno, sql):
    payload = base64.b64encode(gzip.compress(sql.encode())).decode()
    cmd = (f"echo {payload} | base64 -d | gunzip | "
           f"docker exec -i nexadrop-{entorno}-postgres psql -U nexadrop -d nexadrop -v ON_ERROR_STOP=1")
    r = subprocess.run([str(SSH), cmd], capture_output=True, text=True, timeout=900)
    if r.returncode != 0:
        raise SystemExit(f"psql falló: {r.stderr[-800:]}")
    return r.stdout


# La foto de una fila: el fichero espejado si lo hay y, mientras no lo esté, la del origen.
IMAGEN = "coalesce(nullif(btrim(cdn_url),''), source_url)"

AUDITA = f"""
SELECT role,
       count(*) FILTER (WHERE veces > 1) AS imagenes_repetidas,
       coalesce(sum(veces - 1) FILTER (WHERE veces > 1), 0) AS filas_sobrantes,
       count(DISTINCT product_id) FILTER (WHERE veces > 1) AS productos
  FROM (SELECT role, product_id, {IMAGEN} AS img, count(*) AS veces
          FROM product_image GROUP BY 1, 2, 3) t
 GROUP BY role ORDER BY 3 DESC;
"""


def main():
    if len(sys.argv) < 2 or sys.argv[1] not in ('des', 'pre', 'pro'):
        raise SystemExit(__doc__)
    entorno = sys.argv[1]
    papel = next((a for a in sys.argv[2:] if a in PAPELES), 'DETAIL')
    print(f"=== ANTES ({entorno}) ===")
    print(psql(entorno, AUDITA))
    if '--solo-auditar' in sys.argv:
        return

    # Se marcan por `id` —no por URL— para no depender de que el texto se repita igual, y porque es
    # lo que hace único a cada fila. ROW_NUMBER sobre (producto, papel, foto) ordenando por posición:
    # la número 1 es la que se queda.
    psql(entorno, f"""
        CREATE TABLE IF NOT EXISTS respaldo_imagenes_repetidas
            (LIKE product_image INCLUDING DEFAULTS, retirada_el timestamptz DEFAULT now());

        CREATE TEMP TABLE sobrantes AS
        SELECT id FROM (
          SELECT id, row_number() OVER (PARTITION BY product_id, role, {IMAGEN}
                                            ORDER BY position, created_at, id) AS n
            FROM product_image WHERE role = '{papel}') t
         WHERE n > 1;

        INSERT INTO respaldo_imagenes_repetidas
        SELECT i.*, now() FROM product_image i JOIN sobrantes s ON s.id = i.id;

        DELETE FROM product_image i USING sobrantes s WHERE s.id = i.id;

        SELECT concat('{papel}: filas retiradas = ', count(*)) FROM sobrantes;""")

    print(f"=== DESPUÉS ({entorno}) ===")
    print(psql(entorno, AUDITA))
    print(psql(entorno, """SELECT concat('en la copia de hoy: ', count(*)) FROM respaldo_imagenes_repetidas
                            WHERE retirada_el::date = current_date;"""))


if __name__ == '__main__':
    main()
