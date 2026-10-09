#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Rellena en CHINO las descripciones de la ficha china que quedaron sin un solo ideograma.

    NEXADROP_CHAT_API_KEY=... python3.12 backend/scripts/traduce_descripciones_zh.py pre [--limite N]

<b>Qué arregla.</b> La fila `product_translation` con `language='zh'` debería llevar la ficha en
chino y en 523 productos de PRE y 49 de PRO llevaba restos del raspado de 1688: descriptores de
widget (`{"styleType":"offer-type-1","items":"1044957431501,..."}`), JavaScript suelto
(`var desc=' '; null null null`), texto de otra tienda en inglés y hasta teclazos (`fghdhd ghfdhfg`).
Un comprador chino veía ese pegote como descripción del producto.

<b>Por qué hay que traducir y no basta SQL.</b> Se buscó de dónde restaurarlo y no hay original
chino: `product.description_zh` NO guarda chino —medido, 0 de 9.742 filas en PRE y 0 de 1.555 en
PRO—, sino el texto en español. Esa columna es la FUENTE del proyecto, y el propio modelo la traduce
a los ocho idiomas, el chino incluido; por eso 9.220 filas `zh` de PRE sí están bien. A estas les
falló. Así que el chino hay que volver a producirlo desde el español.

<b>La meta sí salió por SQL</b> y no pasa por aquí: `ProductSeoMetadata` la compone del TÍTULO, que
en esas filas ya es chino correcto. La recompone `paso_meta_description` de `limpia_mezcla_idiomas`.

<b>Mismo contrato que el backend</b> —modelo, temperatura 0 e instrucción -, copiado de
`DeepSeekTranslationProvider`: si las dos vías tradujeran distinto, el mismo producto diría una cosa
según quién lo escribió. La clave sale del entorno; NO se escribe en ningún sitio.

<b>Se puede repetir.</b> Cada pasada vuelve a consultar lo que sigue sin chino, así que si se corta a
la mitad basta con lanzarlo otra vez. Y solo escribe lo que el modelo devolvió CON ideogramas: una
respuesta vacía o que devuelve el español tal cual no pisa lo que había.
"""
import base64, gzip, json, os, subprocess, sys, urllib.error, urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

RAIZ = Path(__file__).resolve().parents[2]
SSH = RAIZ / 'infra' / 'vps' / 'ssh.sh'
CHINO = __import__('re').compile(r'[一-鿿]')
MODELO = os.environ.get('NEXADROP_CHAT_MODEL', 'deepseek-v4-flash')
BASE = os.environ.get('NEXADROP_CHAT_BASE_URL', 'https://api.deepseek.com')
# Copiada de DeepSeekTranslationProvider.instruccion(): si las dos vías divergen, el mismo producto
# acaba diciendo una cosa u otra según quién lo tradujo.
INSTRUCCION = """Traduce del español de España al chino simplificado. Es el texto de una tienda de \
ropa y complementos: puede ser el título de un producto, su descripción o la reseña que ha escrito \
un cliente.

Reglas:
- Responde ÚNICAMENTE con la traducción. Nada de saludos, comillas, notas ni comentarios.
- Conserva las cifras, las unidades, las tallas y los nombres de marca tal cual.
- Mantén el registro del original: una reseña de un cliente suena a persona, no a folleto.
- Si el texto ya está en chino simplificado, devuélvelo sin cambios.
- No inventes ni añadas información que no esté en el original."""


def psql(entorno, sql, tsv=False):
    """Una sola conexión SSH por llamada: fail2ban banea a quien abre muchas."""
    payload = base64.b64encode(gzip.compress(sql.encode())).decode()
    fmt = '-t -A -F\\|' if tsv else ''
    cmd = (f"echo {payload} | base64 -d | gunzip | "
           f"docker exec -i nexadrop-{entorno}-postgres psql -U nexadrop -d nexadrop -v ON_ERROR_STOP=1 {fmt}")
    r = subprocess.run([str(SSH), cmd], capture_output=True, text=True, timeout=900)
    if r.returncode != 0:
        raise SystemExit(f"psql falló: {r.stderr[-800:]}")
    return r.stdout


def q(x):
    return "'" + str(x).replace("'", "''") + "'"


def traduce(texto, clave):
    """Un texto al chino. Devuelve None si no se pudo: quien llama NO escribe nada entonces."""
    if not texto or not texto.strip():
        return None
    cuerpo = json.dumps({
        'model': MODELO,
        # Temperatura 0, igual que el backend: el mismo texto tiene que dar la misma traducción en
        # cada entorno y en cada pasada, o PRE y PRO dirían cosas distintas del mismo producto.
        'temperature': 0,
        'messages': [{'role': 'system', 'content': INSTRUCCION},
                     {'role': 'user', 'content': texto}],
    }).encode()
    pet = urllib.request.Request(f'{BASE}/chat/completions', data=cuerpo, headers={
        'Content-Type': 'application/json', 'Authorization': f'Bearer {clave}'})
    for intento in range(3):
        try:
            with urllib.request.urlopen(pet, timeout=120) as r:
                salida = json.load(r)['choices'][0]['message']['content'].strip()
            return salida if CHINO.search(salida) else None
        except (urllib.error.URLError, KeyError, IndexError, json.JSONDecodeError, TimeoutError) as e:
            if intento == 2:
                print(f"  fallo tras 3 intentos: {type(e).__name__}", file=sys.stderr)
                return None
    return None


def pendientes(entorno, limite):
    """Lo que sigue sin chino, con su fuente en español. El `limit` permite una pasada de prueba."""
    tope = f"LIMIT {int(limite)}" if limite else ""
    filas = psql(entorno, f"""
        SELECT t.id::text,
               replace(coalesce(p.description_zh, ''), '|', '§BARRA§'),
               replace(coalesce(p.short_description_zh, ''), '|', '§BARRA§')
          FROM product_translation t JOIN product p ON p.id = t.product_id
         WHERE t.language = 'zh'
           AND (t.description !~ '[一-鿿]'
                OR (coalesce(btrim(t.short_description),'') <> '' AND t.short_description !~ '[一-鿿]'))
         ORDER BY t.id {tope};""", tsv=True).splitlines()
    salida = []
    for linea in filas:
        if not linea.strip():
            continue
        partes = linea.split('|')
        if len(partes) < 3:
            continue
        tid, desc, corta = partes[0], partes[1].replace('§BARRA§', '|'), partes[2].replace('§BARRA§', '|')
        salida.append((tid, desc, corta))
    return salida


def escribe(entorno, hechas):
    for i in range(0, len(hechas), 40):
        lote = ",".join(f"({q(a)}::uuid,{q(b)},{q(c)})" for a, b, c in hechas[i:i + 40])
        psql(entorno, f"""
            WITH t(id, descripcion, corta) AS (VALUES {lote})
            UPDATE product_translation p
               SET description = coalesce(nullif(t.descripcion,''), p.description),
                   short_description = coalesce(nullif(t.corta,''), p.short_description),
                   updated_at = now(), updated_by = 'traduce-descripciones-zh'
              FROM t WHERE p.id = t.id;""")


def main():
    if len(sys.argv) < 2 or sys.argv[1] not in ('des', 'pre', 'pro'):
        raise SystemExit(__doc__)
    entorno = sys.argv[1]
    clave = os.environ.get('NEXADROP_CHAT_API_KEY', '').strip()
    if not clave:
        raise SystemExit("Falta NEXADROP_CHAT_API_KEY en el entorno.")
    limite = None
    if '--limite' in sys.argv:
        limite = int(sys.argv[sys.argv.index('--limite') + 1])

    filas = pendientes(entorno, limite)
    print(f"{entorno}: {len(filas)} fichas chinas sin chino")
    if not filas:
        return

    # Mismo texto, una sola llamada: muchos productos comparten la descripción corta del proveedor.
    memoria = {}

    def deMemoria(texto):
        if texto not in memoria:
            memoria[texto] = traduce(texto, clave)
        return memoria[texto]

    def una(fila):
        tid, desc, corta = fila
        return tid, deMemoria(desc) or '', deMemoria(corta) or ''

    hechas, fallos = [], 0
    with ThreadPoolExecutor(max_workers=4) as pool:
        for n, (tid, d, c) in enumerate(pool.map(una, filas), 1):
            if d or c:
                hechas.append((tid, d, c))
            else:
                fallos += 1
            if n % 50 == 0:
                print(f"  {n}/{len(filas)} traducidas ({fallos} sin respuesta)")
    print(f"traducidas: {len(hechas)}  sin respuesta: {fallos}")
    escribe(entorno, hechas)

    quedan = psql(entorno, """SELECT count(*) FROM product_translation
          WHERE language='zh' AND (description !~ '[一-鿿]'
             OR (coalesce(btrim(short_description),'')<>'' AND short_description !~ '[一-鿿]'));""")
    print(f"=== quedan sin chino en {entorno}: {quedan.strip()}")


if __name__ == '__main__':
    main()
