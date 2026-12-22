#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Quita el chino de todo lo que se le enseña a quien compra, en un entorno dado.

    python3 backend/scripts/limpia_mezcla_idiomas.py pre [--solo-auditar]

<b>Por qué existe.</b> El catálogo se carga desde 1688 y entra mezclado: la insignia de fabricante
con el nombre de la fábrica en chino, el eje de variante como «颜色», la procedencia como
«广东省揭阳市», el título de la pestaña del navegador con la fábrica pegada detrás. No es un
arreglo de una vez: **cada carga vuelve a meter casos nuevos** —en una sola tarde entraron 2.445
productos—, así que esto se ejecuta después de cada carga. Lo definitivo es que no entren así.

<b>Qué NO toca, y es deliberado.</b> Las columnas `*_zh`, `product_translation` con `language='zh'`,
`product_attribute`/`product_specification` con `locale='zh'` y `category_1688_name` guardan el
ORIGINAL a propósito: son procedencia y trazabilidad, no mezcla. Borrarlas perdería el dato con el
que se cruzan las marcas y se resuelve el mapeo de categorías al importar.

<b>De dónde sale cada traducción</b>, en orden de preferencia:
  1. De la propia base, sin inventar nada: la marca se cruza por su texto chino contra
     `supplier.name_zh` para tomar el `supplier.name` latino, y el `meta_title` se recompone desde
     el `title` ya traducido más la marca, con la misma regla que `ProductSeoMetadata`.
  2. De un diccionario de componentes para lo que se repite (colores, matices, formas jurídicas,
     topónimos, unidades), aplicado de más largo a más corto.
  3. De pinyin, solo para nombres propios.
Lo que no se resuelve se DEJA y se informa, que es mejor que escribir algo falso.
"""
import json, re, subprocess, sys, gzip, base64
from pathlib import Path

RAIZ = Path(__file__).resolve().parents[2]
SSH = RAIZ / 'infra' / 'vps' / 'ssh.sh'
CHINO = re.compile(r'[一-鿿]')
IDIOMAS = ['es', 'en', 'pt', 'fr', 'de', 'it', 'nl']

sys.path.insert(0, str(Path(__file__).parent))
from traduce_variantes_zh import traduce as traduce_valor          # noqa: E402
from romaniza_empresas_zh import romaniza, lugar                    # noqa: E402


def psql(entorno, sql, tsv=False):
    """Una sola conexión SSH por llamada: fail2ban banea a quien abre muchas."""
    payload = base64.b64encode(gzip.compress(sql.encode())).decode()
    fmt = '-t -A -F\\|' if tsv else ''
    cmd = (f"echo {payload} | base64 -d | gunzip | "
           f"docker exec -i nexadrop-{entorno}-postgres psql -U nexadrop -d nexadrop -v ON_ERROR_STOP=1 {fmt}")
    r = subprocess.run([str(SSH), cmd], capture_output=True, text=True, timeout=600)
    if r.returncode != 0:
        raise SystemExit(f"psql falló: {r.stderr[-800:]}")
    return r.stdout


def q(x):
    return "'" + str(x).replace("'", "''") + "'"


AUDITORIA = """
SELECT 'product.brand' AS donde, count(*) FROM product WHERE brand ~ '[一-鿿]'
UNION ALL SELECT 'supplier.name', count(*) FROM supplier WHERE name ~ '[一-鿿]'
UNION ALL SELECT 'variant_option.name', count(*) FROM variant_option WHERE name_zh ~ '[一-鿿]' AND coalesce(name,'')=''
-- Las CLAVES de options_json: el encabezado de la báscula. El traductor de lectura solo toca los
-- valores, así que una clave en chino se pinta en chino.
UNION ALL SELECT 'options_json (clave)', count(*) FROM product_variant pv
   WHERE EXISTS (SELECT 1 FROM jsonb_object_keys(pv.options_json) k WHERE k ~ '[一-鿿]')
UNION ALL SELECT 'variant_value (sin traducir)', count(*) FROM variant_value vv WHERE vv.value_zh ~ '[一-鿿]'
   AND NOT EXISTS (SELECT 1 FROM variant_value_translation t WHERE t.variant_value_id=vv.id AND t.language='es')
UNION ALL SELECT 'product_translation.meta_title', count(*) FROM product_translation WHERE language<>'zh' AND meta_title ~ '[一-鿿]'
UNION ALL SELECT 'product.ship_from', count(*) FROM product WHERE ship_from ~ '[一-鿿]'
UNION ALL SELECT 'product_attribute.attr_value', count(*) FROM product_attribute WHERE attr_value ~ '[一-鿿]' AND locale<>'zh'
UNION ALL SELECT 'product_specification.spec_value', count(*) FROM product_specification WHERE spec_value ~ '[一-鿿]' AND locale<>'zh'
-- El SKU se le ENSEÑA a quien compra, así que cuenta por las dos: chino y escapado HTML. Las
-- columnas del proveedor (supplier_sku_id, external_id) quedan fuera a propósito: son identidad.
UNION ALL SELECT 'product_variant.sku', count(*) FROM product_variant
   WHERE sku ~ '[一-鿿]' OR sku ~ '&(gt|lt|amp|quot|#3[49]|nbsp);'
-- La fila CHINA al revés: lo que debería llevar ideogramas y no lleva ninguno. El raspado dejó ahí
-- restos de la página de origen —JSON de widgets, JavaScript suelto, texto de otra tienda—.
UNION ALL SELECT 'zh.description (sin chino)', count(*) FROM product_translation
   WHERE language='zh' AND description !~ '[一-鿿]'
UNION ALL SELECT 'zh.short_description (sin chino)', count(*) FROM product_translation
   WHERE language='zh' AND coalesce(btrim(short_description),'')<>'' AND short_description !~ '[一-鿿]'
UNION ALL SELECT 'zh.meta_description (sin chino)', count(*) FROM product_translation
   WHERE language='zh' AND meta_description !~ '[一-鿿]'
ORDER BY 2 DESC;
"""


def audita(entorno):
    print(psql(entorno, AUDITORIA))


def distintos(entorno, sql):
    return [l for l in psql(entorno, sql, tsv=True).splitlines() if l.strip()]


def paso_proveedores(entorno):
    zh = distintos(entorno, "SELECT DISTINCT name FROM supplier WHERE name ~ '[一-鿿]';")
    if not zh:
        return 0, []
    pares = {n: romaniza(n) for n in zh}
    malos = [n for n, v in pares.items() if not v or CHINO.search(v)]
    filas = ",".join(f"({q(k)},{q(v)})" for k, v in pares.items() if v and not CHINO.search(v))
    if filas:
        psql(entorno, f"""
            WITH r(zh, latino) AS (VALUES {filas})
            UPDATE supplier s SET name_zh = CASE WHEN coalesce(s.name_zh,'')='' THEN s.name ELSE s.name_zh END,
                   name = r.latino, updated_at = now(), updated_by = 'limpia-mezcla-idiomas'
              FROM r WHERE r.zh = s.name AND s.name ~ '[一-鿿]';""")
    return len(pares) - len(malos), malos


def paso_marcas(entorno):
    # Primero lo que ya está en la base: el nombre latino del proveedor con ese mismo texto chino.
    psql(entorno, """
        WITH latino AS (SELECT DISTINCT ON (name_zh) name_zh, name FROM supplier
                         WHERE name_zh IS NOT NULL AND name_zh <> '' AND name !~ '[一-鿿]'
                         ORDER BY name_zh, updated_at DESC NULLS LAST)
        UPDATE product p SET brand = l.name, updated_at = now(), updated_by = 'limpia-mezcla-idiomas'
          FROM latino l WHERE l.name_zh = p.brand AND p.brand ~ '[一-鿿]';""")
    # Lo que ningún proveedor resuelve se romaniza igual que un nombre de empresa.
    zh = distintos(entorno, "SELECT DISTINCT brand FROM product WHERE brand ~ '[一-鿿]';")
    if not zh:
        return 0, []
    pares = {n: romaniza(n) for n in zh}
    malos = [n for n, v in pares.items() if not v or CHINO.search(v)]
    filas = ",".join(f"({q(k)},{q(v)})" for k, v in pares.items() if v and not CHINO.search(v))
    if filas:
        psql(entorno, f"""
            WITH r(zh, latino) AS (VALUES {filas})
            UPDATE product p SET brand = r.latino, updated_at = now(), updated_by = 'limpia-mezcla-idiomas'
              FROM r WHERE p.brand = r.zh;""")
    return len(pares) - len(malos), malos


def _ejesDelEnum():
    """El vocabulario de ejes SE LEE del enum de Java, no se copia aquí.

    <p>Tener dos copias costó caro: el enum decía «Tamaño» para «尺寸规格» y este diccionario decía
    «Medidas», así que el MISMO eje acababa con un nombre u otro según lo hubiera escrito el alta o
    el barrido. Medido el 11-oct-2026: 22 fichas con «Medidas» y 20 con «Tamaño», para el mismo
    término chino. Leyéndolo de un solo sitio no pueden volver a separarse.
    """
    java = (Path(__file__).resolve().parents[1] / 'src' / 'main' / 'java' / 'com' / 'nexaplatform'
            / 'dropshipping' / 'domain' / 'enums' / 'EjeDeVariante.java').read_text(encoding='utf-8')
    mapa, leidas = {}, 0
    # Sobre el texto entero y no línea a línea: el formateador junta varias constantes por línea, y
    # leyendo solo la primera de cada una quedaban 6 de 23 términos y 838 claves en chino (22-dic-2026).
    for m in re.finditer(r'\b[A-Z_]+\(\s*"([^"]+)"((?:\s*,\s*"[^"]+")+)\s*\)', java):
        leidas += 1
        for zh in re.findall(r'"([^"]+)"', m.group(2)):
            mapa[zh] = m.group(1)
    # La lista de constantes acaba en el primer «;» que no esté en un comentario.
    lista = re.sub(r'//[^\n]*', '', java.split('enum EjeDeVariante {', 1)[1]).split(';', 1)[0]
    constantes = len(re.findall(r'\b[A-Z_]+\(', lista))
    if not mapa or leidas < constantes:
        raise SystemExit(f"EjeDeVariante.java: leídas {leidas} de {constantes} constantes; el barrido no trabaja a medias")
    return mapa


EJES = _ejesDelEnum()


def paso_ejes(entorno):
    filas = ",".join(f"({q(k)},{q(v)})" for k, v in EJES.items())
    psql(entorno, f"""
        WITH e(zh, latino) AS (VALUES {filas})
        UPDATE variant_option vo SET name = e.latino, updated_at = now(), updated_by = 'limpia-mezcla-idiomas'
          FROM e WHERE e.zh = vo.name_zh AND coalesce(vo.name,'') = '';""")
    return distintos(entorno, "SELECT DISTINCT name_zh FROM variant_option WHERE name_zh ~ '[一-鿿]' AND coalesce(name,'')='';")


def paso_claves_de_opcion(entorno):
    """Las CLAVES de `options_json`, que son el encabezado de la báscula de pesos.

    <p>`VariantOptionTranslator` traduce los VALORES al leer y deja la clave tal cual —a propósito:
    la clave casa con el eje y con el diccionario del front, así que tiene que venir ya canónica de
    la base—. Una clave en chino se pinta en chino, y ahí se vio: «尺码» y «颜色» como encabezados.

    <p>Se limpiaron 179.000 filas el 3-oct-2026 y volvieron: el 11-oct eran 123.368 variantes en PRE
    y 5.998 en PRO. Lo reescribía la carga en cada pasada; desde el 11-oct el alta las canoniza.
    """
    filas = ",".join(f"({q(k)},{q(v)})" for k, v in EJES.items())
    psql(entorno, f"""
        WITH e(zh, latino) AS (VALUES {filas})
        UPDATE product_variant v
           SET options_json = (SELECT jsonb_object_agg(coalesce(e2.latino, t.k), t.v)
                                 FROM jsonb_each_text(v.options_json) AS t(k, v)
                                 LEFT JOIN (SELECT zh, latino FROM e) e2 ON e2.zh = t.k),
               updated_at = now(), updated_by = 'limpia-mezcla-idiomas'
         WHERE EXISTS (SELECT 1 FROM jsonb_object_keys(v.options_json) k
                        WHERE k IN (SELECT zh FROM e));""")
    return distintos(entorno, """SELECT DISTINCT k FROM product_variant pv, jsonb_object_keys(pv.options_json) k
          WHERE k ~ '[一-鿿]';""")


def paso_valores(entorno):
    zh = distintos(entorno, """SELECT DISTINCT vv.value_zh FROM variant_value vv WHERE vv.value_zh ~ '[一-鿿]'
          AND NOT EXISTS (SELECT 1 FROM variant_value_translation t WHERE t.variant_value_id=vv.id AND t.language='es');""")
    if not zh:
        return 0, []
    filas, malos = [], []
    for v in zh:
        trs = [traduce_valor(v, i) for i in range(7)]
        if any(CHINO.search(t) or not t for t in trs):
            malos.append(v)
            continue
        for i, idi in enumerate(IDIOMAS):
            filas.append(f"({q(v)},{q(idi)},{q(trs[i])})")
    if filas:
        # Por lotes: un INSERT con decenas de miles de VALUES no cabe en una sola sentencia cómoda.
        for i in range(0, len(filas), 3500):
            lote = ",".join(filas[i:i + 3500])
            psql(entorno, f"""
                INSERT INTO variant_value_translation (id, variant_value_id, language, value, created_at, updated_at, created_by)
                SELECT gen_random_uuid(), vv.id, t.lang, t.txt, now(), now(), 'limpia-mezcla-idiomas'
                  FROM variant_value vv JOIN (VALUES {lote}) AS t(zh, lang, txt) ON t.zh = vv.value_zh
                 WHERE NOT EXISTS (SELECT 1 FROM variant_value_translation x
                                    WHERE x.variant_value_id = vv.id AND x.language = t.lang);""")
    return len(zh) - len(malos), malos


ENTIDADES = {'&gt;': '>', '&lt;': '<', '&quot;': '"', '&#39;': "'", '&#34;': '"',
             '&nbsp;': ' ', '&amp;': '&'}


def limpia_entidades(texto):
    """Deshace el escapado HTML. `&amp;` va EL ÚLTIMO: si no, `&amp;gt;` quedaría como `>`."""
    for entidad, signo in ENTIDADES.items():
        if entidad != '&amp;':
            texto = texto.replace(entidad, signo)
    return texto.replace('&amp;', '&').replace('\u00a0', ' ').replace('\u200b', '').strip()


def paso_skus(entorno):
    """El SKU que se le ENSEÑA a quien compra: sin escapar, y sin duplicar la etiqueta.

    <p>En 1688 la variante no trae referencia propia: lo que llega como `sku` es la cadena de
    opciones —«红色&gt;S»— con el separador escapado para HTML. Se guardaba tal cual y la cesta
    pintaba «&amp;gt;» literal, porque la plantilla vuelve a escapar el ampersand.

    <p><b>Y entonces se vacía, no se traduce.</b> Medido el 8-oct-2026: de los 530 trozos de PRE y
    los 32 de PRO, los 562 son un valor de opción de su propia variante. O sea que ese SKU no dice
    nada que la etiqueta de la línea no diga ya —«Faldón de 180 x 200 cm / Amarillo mostaza»—, con
    dos diferencias a favor de la etiqueta: se traduce AL VUELO a los ocho idiomas, mientras que el
    SKU es una columna y solo puede estar en uno; y sale del diccionario de valores de variante, que
    acierta donde el traductor por componentes inventa pinyin («Dou verde» por 豆绿).

    <p>`supplier_sku_id` y `external_id` NO se tocan: son la identidad del proveedor, con ellas se
    compra, y con ellas se deshace esto si hiciera falta. Lo mismo que las columnas `*_zh`.

    <p>Un SKU que NO sea pura concatenación de opciones sí es una referencia: ese se queda, solo se
    le quita el escapado y, si trae chino, se traduce.
    """
    filas = psql(entorno, """
        SELECT v.id::text, coalesce(v.sku,''),
               (SELECT count(*) FROM unnest(string_to_array(replace(coalesce(v.sku,''),'&gt;','>'),'>')) AS t
                 WHERE NOT EXISTS (SELECT 1 FROM jsonb_each_text(v.options_json) e WHERE e.value = t))
          FROM product_variant v
         WHERE v.sku ~ '[一-鿿]' OR v.sku ~ '&(gt|lt|amp|quot|#3[49]|nbsp);';""", tsv=True).splitlines()
    aVaciar, pares, malos = [], [], []
    for linea in filas:
        if not linea.strip():
            continue
        # El separador es «|», y un SKU puede llevarlo dentro: se parte por los bordes, no por todo.
        vid, resto = linea.split('|', 1)
        sku, ajenos = resto.rsplit('|', 1)
        if int(ajenos) == 0:
            aVaciar.append(vid)
            continue
        limpio = limpia_entidades(sku)
        if CHINO.search(limpio):
            limpio = '>'.join(traduce_valor(t, 0) if CHINO.search(t) else t for t in limpio.split('>'))
        if CHINO.search(limpio) or not limpio:
            malos.append(sku)
        elif limpio != sku:
            pares.append((sku, limpio))
    for i in range(0, len(aVaciar), 2000):
        lote = ",".join(f"('{x}'::uuid)" for x in aVaciar[i:i + 2000])
        psql(entorno, f"""
            WITH t(id) AS (VALUES {lote})
            UPDATE product_variant v SET sku = NULL, updated_at = now(), updated_by = 'limpia-mezcla-idiomas'
              FROM t WHERE v.id = t.id;""")
    for i in range(0, len(pares), 2000):
        lote = ",".join(f"({q(a)},{q(b)})" for a, b in pares[i:i + 2000])
        psql(entorno, f"""
            WITH t(viejo, nuevo) AS (VALUES {lote})
            UPDATE product_variant v SET sku = t.nuevo, updated_at = now(), updated_by = 'limpia-mezcla-idiomas'
              FROM t WHERE v.sku = t.viejo;""")
    return len(aVaciar) + len(pares), malos


def paso_lugares(entorno):
    zh = distintos(entorno, "SELECT DISTINCT ship_from FROM product WHERE ship_from ~ '[一-鿿]';")
    if not zh:
        return 0, []
    pares = {n: lugar(n) for n in zh}
    malos = [n for n, v in pares.items() if not v or CHINO.search(v)]
    filas = ",".join(f"({q(k)},{q(v)})" for k, v in pares.items() if v and not CHINO.search(v))
    if filas:
        psql(entorno, f"""
            WITH l(zh, latino) AS (VALUES {filas})
            UPDATE product p SET ship_from = l.latino, updated_at = now(), updated_by = 'limpia-mezcla-idiomas'
              FROM l WHERE l.zh = p.ship_from;""")
    return len(pares) - len(malos), malos


TALLA = {'es': 'talla', 'en': 'size', 'pt': 'tamanho', 'fr': 'taille', 'de': 'Größe', 'it': 'taglia', 'nl': 'maat'}
NUM = {'es': 'n.º', 'en': 'no.', 'pt': 'n.º', 'fr': 'n°', 'de': 'Nr.', 'it': 'n.', 'nl': 'nr.'}


def _unidades(col, idioma_col):
    """kg/g/cm/mm son iguales en los siete idiomas; «码» (talla), «号» (número) y «斤» no.
    El jin son 500 g exactos: se convierte, porque «110斤» no le dice nada a quien compra aquí."""
    ramas = []
    for idi in IDIOMAS:
        ramas.append(f"""WHEN {idioma_col} = '{idi}' THEN
          regexp_replace(regexp_replace(regexp_replace(regexp_replace(regexp_replace(regexp_replace(regexp_replace(
            {col}, '(\\d[\\d.,]*)\\s*(千克|公斤)', '\\1 kg', 'g'),
            '(\\d[\\d.,]*)\\s*克', '\\1 g', 'g'),
            '(\\d[\\d.,-]*)\\s*厘米', '\\1 cm', 'g'),
            '(\\d[\\d.,-]*)\\s*毫米', '\\1 mm', 'g'),
            '(\\d[\\d.,-]*)\\s*米', '\\1 m', 'g'),
            '([0-9-]+)\\s*码', '{TALLA[idi]} \\1', 'g'),
            '([0-9]+)\\s*号', '{NUM[idi]} \\1', 'g')""")
    return "CASE " + " ".join(ramas) + f" ELSE {col} END"


def paso_unidades(entorno):
    for tabla, col in (('product_attribute', 'attr_value'), ('product_specification', 'spec_value')):
        psql(entorno, f"""
            UPDATE {tabla} SET {col} = {_unidades(col, 'locale')}
             WHERE {col} ~ '[一-鿿]' AND locale <> 'zh';
            UPDATE {tabla} SET {col} = regexp_replace({col},
                   '([0-9]+)\\s*-\\s*([0-9]+)\\s*斤',
                   (trim(to_char((regexp_match({col},'([0-9]+)\\s*-\\s*([0-9]+)\\s*斤'))[1]::numeric/2,'FM999990.99'))
                    || '-' ||
                    trim(to_char((regexp_match({col},'([0-9]+)\\s*-\\s*([0-9]+)\\s*斤'))[2]::numeric/2,'FM999990.99'))
                    || ' kg'), 'g')
             WHERE {col} ~ '[0-9]+\\s*-\\s*[0-9]+\\s*斤' AND locale <> 'zh';""")


def paso_meta_title(entorno):
    """El meta_title es «<título> | <marca>» y llevaba la marca en chino. Se recompone con la misma
    regla que ProductSeoMetadata: la marca solo si no está ya en el título y si cabe en 65."""
    psql(entorno, """
        UPDATE product_translation t
           SET meta_title = left(CASE
                 WHEN coalesce(p.brand,'') <> ''
                      AND position(lower(btrim(p.brand)) in lower(t.title)) = 0
                      AND length(t.title) + length(btrim(p.brand)) + 3 <= 65
                 THEN t.title || ' | ' || btrim(p.brand) ELSE t.title END, 200),
               updated_at = now(), updated_by = 'limpia-mezcla-idiomas'
          FROM product p
         WHERE p.id = t.product_id AND t.language <> 'zh'
           AND t.meta_title ~ '[一-鿿]' AND coalesce(t.title,'') <> '';""")


def paso_meta_description(entorno):
    """La meta en chino se recompone del TÍTULO, que ya está en chino: no hace falta traducir nada.

    <p>`ProductSeoMetadata.metaDescriptionOf` toma el primero no vacío de título, resumen y
    descripción —y el título nunca está vacío—, colapsa los espacios y recorta a 155 con puntos
    suspensivos. Aquí se aplica esa misma regla.

    <p>Hacía falta porque 522 filas `zh` de PRE y 60 de PRO tenían la meta sin un solo ideograma: el
    raspado dejó ahí restos de la página de origen. El título de esas mismas filas sí es correcto en
    las 9.751 de PRE, así que la meta sale de él y el arreglo es determinista.
    """
    psql(entorno, """
        WITH limpio AS (
          SELECT t.id, btrim(regexp_replace(t.title, '\\s+', ' ', 'g')) AS titulo
            FROM product_translation t
           WHERE t.language = 'zh' AND t.meta_description !~ '[一-鿿]' AND coalesce(t.title,'') <> '')
        UPDATE product_translation t
           SET meta_description = CASE WHEN length(l.titulo) > 155
                 THEN btrim(left(l.titulo, 152)) || '…' ELSE l.titulo END,
               updated_at = now(), updated_by = 'limpia-mezcla-idiomas'
          FROM limpio l WHERE l.id = t.id;""")


def main():
    if len(sys.argv) < 2 or sys.argv[1] not in ('des', 'pre', 'pro'):
        raise SystemExit(__doc__)
    entorno = sys.argv[1]
    print(f"=== ANTES ({entorno}) ===")
    audita(entorno)
    if '--solo-auditar' in sys.argv:
        return
    pendientes = {}
    n, malos = paso_proveedores(entorno); print(f"proveedores romanizados: {n}"); pendientes['proveedores'] = malos
    n, malos = paso_marcas(entorno);      print(f"marcas resueltas: {n}");       pendientes['marcas'] = malos
    malos = paso_ejes(entorno);           print(f"ejes sin mapa: {len(malos)}"); pendientes['ejes'] = malos
    malos = paso_claves_de_opcion(entorno); print(f"claves de opción sin mapa: {len(malos)}"); pendientes['claves'] = malos
    n, malos = paso_valores(entorno);     print(f"valores traducidos: {n}");     pendientes['valores'] = malos
    n, malos = paso_lugares(entorno);     print(f"lugares resueltos: {n}");      pendientes['lugares'] = malos
    n, malos = paso_skus(entorno);        print(f"skus arreglados: {n}");         pendientes['skus'] = malos
    paso_unidades(entorno);               print("unidades convertidas")
    # El meta_title va DESPUÉS de la marca: se compone con ella.
    paso_meta_title(entorno);             print("meta_title recompuesto")
    paso_meta_description(entorno);       print("meta_description recompuesta")
    print(f"\n=== DESPUÉS ({entorno}) ===")
    audita(entorno)
    sobra = {k: v for k, v in pendientes.items() if v}
    if sobra:
        print("SIN RESOLVER (hay que añadirlos al diccionario):")
        print(json.dumps(sobra, ensure_ascii=False, indent=2)[:3000])


if __name__ == '__main__':
    main()
