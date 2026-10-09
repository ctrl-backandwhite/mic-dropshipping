#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Quita el vídeo de las fichas que lo COMPARTEN con otra, y opcionalmente uno concreto.

    python3.12 backend/scripts/quita_videos_repetidos.py pre [--tambien <trozo-de-url>] [--solo-auditar]

<b>Por qué un vídeo repetido es un error y no un ahorro.</b> El vídeo de una ficha es la prueba de
ESE artículo —el bulto en el almacén, la etiqueta con su número de modelo—. Cuando el mismo clip
aparece en 162 fichas distintas, en 161 está enseñando mercancía que no es la que se vende. Medido
el 9-oct-2026 en PRE: 88 vídeos repetidos repartidos por 618 productos.

<b>Se compara por las DOS urls.</b> `video_cdn_url` es el fichero espejado —nombrado por el hash de
su contenido, así que dos orígenes distintos convergen en él— y `video_url` es la dirección de
origen, que es lo único que hay mientras el espejado no ha terminado. Mirar solo una deja fuera a
las fichas del otro grupo: de las 162 de este caso, 156 coincidían por el espejado y 6 solo por el
origen.

<b>Se limpia la ficha, no el fichero.</b> Se vacían las siete columnas de vídeo del producto; el
objeto de MinIO no se toca, porque puede seguir siendo el vídeo legítimo de otra ficha.

<b>Esto se repite.</b> Es la tercera limpieza (7-oct y 9-oct) y el mismo clip ha vuelto dos veces:
la carga vuelve a adjuntarlo porque 1688 lo sirve en la ficha de cada producto del mismo proveedor.
Mientras el alta no rechace un vídeo que ya está en otro producto, volverá.
"""
import base64, gzip, subprocess, sys
from pathlib import Path

RAIZ = Path(__file__).resolve().parents[2]
SSH = RAIZ / 'infra' / 'vps' / 'ssh.sh'
HOY = 'respaldo_videos_20261009'


def psql(entorno, sql):
    payload = base64.b64encode(gzip.compress(sql.encode())).decode()
    cmd = (f"echo {payload} | base64 -d | gunzip | "
           f"docker exec -i nexadrop-{entorno}-postgres psql -U nexadrop -d nexadrop -v ON_ERROR_STOP=1")
    r = subprocess.run([str(SSH), cmd], capture_output=True, text=True, timeout=900)
    if r.returncode != 0:
        raise SystemExit(f"psql falló: {r.stderr[-800:]}")
    return r.stdout


AUDITA = """
WITH porCdn AS (SELECT video_cdn_url AS v, count(*) n FROM product
                 WHERE coalesce(btrim(video_cdn_url),'') <> '' GROUP BY 1 HAVING count(*) > 1),
     porOrigen AS (SELECT video_url AS v, count(*) n FROM product
                    WHERE coalesce(btrim(video_url),'') <> '' GROUP BY 1 HAVING count(*) > 1)
SELECT (SELECT count(*) FROM product WHERE has_video) AS fichas_con_video,
       (SELECT count(*) FROM porCdn) AS repetidos_por_espejado,
       (SELECT count(*) FROM porOrigen) AS repetidos_por_origen,
       (SELECT count(*) FROM product p WHERE p.video_cdn_url IN (SELECT v FROM porCdn)
                                          OR p.video_url IN (SELECT v FROM porOrigen)) AS fichas_afectadas;
"""


def main():
    if len(sys.argv) < 2 or sys.argv[1] not in ('des', 'pre', 'pro'):
        raise SystemExit(__doc__)
    entorno = sys.argv[1]
    trozo = None
    if '--tambien' in sys.argv:
        trozo = sys.argv[sys.argv.index('--tambien') + 1]
    print(f"=== ANTES ({entorno}) ===")
    print(psql(entorno, AUDITA))
    if '--solo-auditar' in sys.argv:
        return

    # El vídeo señalado a mano se quita AUNQUE esté en una sola ficha: «de donde esté» es la orden,
    # y un repetido que ya se limpió puede volver a entrar en un único producto con la recarga.
    extra = ""
    if trozo:
        t = trozo.replace("'", "''")
        extra = f" OR p.video_cdn_url LIKE '%{t}%' OR p.video_url LIKE '%{t}%'"

    print(psql(entorno, f"""
        CREATE TABLE IF NOT EXISTS {HOY} (
            product_id uuid, slug text, video_url text, video_cdn_url text, video_urls jsonb,
            video_mirror_status text, video_hash text, video_bytes bigint, retirado_el timestamptz DEFAULT now());

        CREATE TEMP TABLE aLimpiar AS
        WITH porCdn AS (SELECT video_cdn_url AS v FROM product
                         WHERE coalesce(btrim(video_cdn_url),'') <> '' GROUP BY 1 HAVING count(*) > 1),
             porOrigen AS (SELECT video_url AS v FROM product
                            WHERE coalesce(btrim(video_url),'') <> '' GROUP BY 1 HAVING count(*) > 1)
        SELECT p.id FROM product p
         WHERE p.video_cdn_url IN (SELECT v FROM porCdn)
            OR p.video_url IN (SELECT v FROM porOrigen){extra};

        INSERT INTO {HOY} (product_id, slug, video_url, video_cdn_url, video_urls,
                           video_mirror_status, video_hash, video_bytes)
        SELECT p.id, p.slug, p.video_url, p.video_cdn_url, p.video_urls,
               p.video_mirror_status, p.video_hash, p.video_bytes
          FROM product p JOIN aLimpiar a ON a.id = p.id;

        UPDATE product p
           SET video_url = NULL, video_cdn_url = NULL, video_urls = NULL, has_video = false,
               video_mirror_status = NULL, video_hash = NULL, video_bytes = NULL,
               video_mirrored_at = NULL, video_mirror_attempts = 0,
               updated_at = now(), updated_by = 'quita-videos-repetidos'
          FROM aLimpiar a WHERE a.id = p.id;

        SELECT concat('fichas limpiadas = ', count(*)) FROM aLimpiar;"""))

    print(f"=== DESPUÉS ({entorno}) ===")
    print(psql(entorno, AUDITA))


if __name__ == '__main__':
    main()
