#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Baja a un valor realista los pesos exagerados del catálogo. Nunca sube ninguno (decisión del titular, 23-dic-2026).

    python3 backend/scripts/pesos_realistas.py pre --origen origen.jsonl                   # simula y escribe informe
    python3 backend/scripts/pesos_realistas.py pre --origen origen.jsonl --aplicar         # guarda, con copia
    python3 backend/scripts/pesos_realistas.py pre --origen origen.jsonl --excluir ids.txt # deja fuera esos external_id

La estimación del 28-oct-2026 puso a cada producto la mediana de su categoría: 1.344 zapatillas a 900 g, y con ellas las de
niño que estaban mal colgadas. Aquí el peso sale, por este orden:

  1. del que declara el proveedor en 1688 para cada variante, si es creíble para su tipo;
  2. de su «毛重» (peso bruto), si el anterior no lo es;
  3. de la mediana de productos SEMEJANTES con peso declarado (mismo tipo, niño o adulto), con 5 referencias o más;
  4. de ningún sitio: no se toca.

PRO tiene pocos productos: compararlos entre sí dejaba 28 chaquetas acolchadas de 1.150 g en 396. Por eso las referencias
se calculan en PRE y PRO las recibe con `--referencias <informe de pre>/referencias.json`.

`--origen` es un volcado del `crawler`, un JSON por línea: {e: external_id, b: [毛重…], t: [tallas], s: [[sku, gramos]…]}.

Cambia `weight_grams`; en calzado infantil, además, la caja si es de adulto y la categoría si no es infantil. NO cambia el precio: para eso, después,
`subsidio_de_envio.py <entorno> --solo-bajar --productos <carpeta del informe>/cambiados.txt`.
"""
import argparse
import csv
import datetime
import json
import re
import statistics
import subprocess
import tempfile
import uuid
from collections import Counter, defaultdict
from pathlib import Path

RAIZ = Path(__file__).resolve().parents[2]
PSQL = RAIZ / 'infra' / 'vps' / 'psql.sh'

#: Pesados en el almacén: mandan sobre todo lo demás.
MEDIDOS = {'991640094778': 613, '788126138422': 54}
#: Lo que se teclea para rellenar la casilla. Es una pista, no una prueba: solo entra dentro de su banda.
REDONDOS = {50, 100, 150, 200, 250, 300, 350, 400, 450, 500, 550, 600, 650, 700, 750, 800, 850, 900, 950, 1000, 1100,
            1200, 1300, 1500, 1800, 2000, 2500, 3000, 5000}
#: Por debajo de esto un bulto no baja: bolsita, etiqueta y protección ya pesan.
MINIMO = 30
#: Una diferencia menor no compensa mover el precio.
BAJADA_MINIMA = 0.05
REFERENCIAS_MINIMAS = 5
#: Sin semejantes con los que comparar no se cree un desplome: veinte rollos de papel «pesaban» 5 g.
DESPLOME = 0.25
#: Las botas compradas declaraban 500 g y la báscula dio 613: los pesos redondos de calzado de adulto se quedan cortos.
CORRECCION_CALZADO_ADULTO = 1.2
#: Gramos creíbles de un par infantil CON su embalaje, por tipo.
BANDA_INFANTIL = {'sandalia': (180, 450), 'zapato': (250, 600), 'bota': (350, 750)}
#: Gramos creíbles de un par de adulto. El suelo evita que un relleno deje el envío por debajo de su coste.
BANDA_ADULTO = {'sandalia': (250, 1100), 'zapato': (450, 1500), 'bota': (550, 2000)}
CAJA_DE_ADULTO = {(330, 210, 130), (320, 200, 120), (360, 240, 140)}
CAJA_INFANTIL = {'sandalia': (280, 180, 90), 'zapato': (280, 180, 100), 'bota': (270, 190, 105)}
CATEGORIA_INFANTIL = {'zapatilla de casa': 'Pantuflas para niños', 'sandalia': 'Sandalias para niños',
                      'bota': 'Botas para niños', 'cuero': 'Zapatos de cuero para niños',
                      'deportiva': 'Zapatillas deportivas para niños'}

NINO = re.compile(r'童|宝宝|婴|幼儿|学步|\binfantil(?:es)?\b|\bniñ[oa]s?\b|\bbebés?\b', re.I)
FAMILIA = re.compile(r'亲子|成人')


def es_calzado(hs):
    return (hs or '').startswith('64')


def tallas(valores):
    """Tallas europeas que se leen en las opciones: «26码 内长17cm» es la 26."""
    salida = []
    for valor in valores:
        numero = re.search(r'(?<![\d.])(\d{2})(?![\d.])', valor)
        if numero and 14 <= int(numero[1]) <= 50:
            salida.append(int(numero[1]))
    return salida


def es_infantil(titulo, valores_de_talla):
    """Lo dice el título, y las tallas pueden desmentirlo: un modelo «padre e hijo» llega a la 44."""
    if not NINO.search(titulo) or FAMILIA.search(titulo):
        return False
    numeros = tallas(valores_de_talla)
    return not numeros or max(numeros) <= 41


def forma(titulo):
    if re.search(r'靴|雪地|\bbot(?:a|as|ín|ines)\b', titulo, re.I):
        return 'bota'
    if re.search(r'凉鞋|拖鞋|凉拖|拖|洞洞|\bsandalias?\b|\bchanclas?\b|\bzuecos?\b', titulo, re.I):
        return 'sandalia'
    return 'zapato'


def tipo(producto):
    prefijo = 'niño' if producto['infantil'] else 'adulto'
    if es_calzado(producto['hs']):
        # El infantil no mira la categoría, que es justo lo que está mal; el adulto sí.
        return f"{prefijo} {producto['forma']}" + ('' if producto['infantil'] else f" · {producto['categoria']}")
    return f"{prefijo} {producto['categoria']}"


def gramos(texto):
    m = re.search(r'(\d+(?:\.\d+)?)\s*(kg|千克|公斤|g|克)?', texto or '', re.I)
    if not m:
        return None
    valor, unidad = float(m[1]), (m[2] or '').lower()
    if unidad in ('kg', '千克', '公斤') or (not unidad and '.' in m[1] and valor < 20):
        valor *= 1000
    return valor if 2 <= valor <= 50000 else None


def referencias(productos):
    """Pesos declarados por tipo. Un producto cuenta una vez por peso distinto, no una por variante."""
    r = defaultdict(list)
    for p in productos:
        zapato_infantil = p['infantil'] and es_calzado(p['hs'])
        for g in {g for g in p['declarados'].values() if g and g >= 2}:
            # En calzado infantil todos los declarados son redondos: se aceptan dentro de su banda.
            if zapato_infantil:
                bajo, alto = BANDA_INFANTIL[p['forma']]
                if bajo <= g <= alto:
                    r[tipo(p)].append(g)
            elif g not in REDONDOS:
                r[tipo(p)].append(g)
    return {t: sorted(v) for t, v in r.items() if len(v) >= REFERENCIAS_MINIMAS}


def lee_referencias(ruta):
    return json.loads(Path(ruta).read_text(encoding='utf-8'))


def banda(producto, refs):
    """Entre qué gramos es creíble un peso declarado; None si no hay con qué compararlo."""
    if es_calzado(producto['hs']):
        return (BANDA_INFANTIL if producto['infantil'] else BANDA_ADULTO)[producto['forma']]
    if not refs:
        return None
    mediana = statistics.median(refs)
    return mediana * 0.45, mediana * 1.9


def realista(producto, declarado, refs):
    """(gramos, de dónde sale) para una variante, o (None, motivo)."""
    if producto['ext'] in MEDIDOS:
        return MEDIDOS[producto['ext']], 'medido en almacén'
    limites = banda(producto, refs)
    zapato_adulto = es_calzado(producto['hs']) and not producto['infantil']
    # El mayor de los dos que declara el proveedor: quedarse corto lo paga la tienda.
    candidatos = sorted((g for g in (declarado, producto['bruto']) if g and g >= 2), reverse=True)
    de_sobra = False
    for g in candidatos:
        redondo = g in REDONDOS
        if limites is None and redondo:
            continue
        if limites and g > limites[1]:
            if not redondo:
                return None, 'declara más de lo creíble'
            de_sobra = True
            continue
        if limites and g < limites[0]:
            continue
        if redondo and zapato_adulto:
            g *= CORRECCION_CALZADO_ADULTO
        elif redondo and refs and not es_calzado(producto['hs']):
            g = max(g, refs[len(refs) // 4])
        return max(MINIMO, round(g)), 'declarado redondo' if redondo else 'declarado'
    if refs:
        # Si el proveedor declara de más puede ser relleno o una pieza pesada de verdad: se compara con las pesadas.
        g = refs[len(refs) * 3 // 4] if de_sobra else statistics.median(refs)
        return max(MINIMO, round(g)), f'semejantes ({len(refs)})'
    return None, 'sin dato fiable'


def baja(actual, nuevo):
    return bool(actual and nuevo and nuevo <= actual * (1 - BAJADA_MINIMA))


def categoria_infantil(producto):
    """Categoría infantil que le toca a un calzado de niño colgado en una de adulto; None si ya está bien."""
    if not (es_calzado(producto['hs']) and producto['infantil']) or producto['padre'] == 'Ropa infantil':
        return None
    if producto['forma'] == 'zapato':
        deportiva = re.search(r'运动|板鞋|跑步|德训|老爹|网鞋', producto['titulo'])
        vestir = re.search(r'皮鞋|乐福|豆豆|玛丽珍|勃肯|公主鞋', producto['titulo'])
        clave = 'cuero' if vestir or ('单鞋' in producto['titulo'] and not deportiva) else 'deportiva'
    elif producto['forma'] == 'sandalia':
        casa = re.search(r'棉拖|居家|室内|家居|浴室', producto['titulo'])
        clave = 'zapatilla de casa' if casa or ('拖' in producto['titulo'] and '凉鞋' not in producto['titulo']) else 'sandalia'
    else:
        clave = 'bota'
    return CATEGORIA_INFANTIL[clave]


def caja_corregida(producto):
    if es_calzado(producto['hs']) and producto['infantil'] and producto['caja'] in CAJA_DE_ADULTO:
        return CAJA_INFANTIL[producto['forma']]
    return None


CONSULTA = r"""
\pset format unaligned
\pset fieldsep '\t'
\pset tuples_only on
select 'P', p.id, translate(p.external_id, E'\t\n\r', '   '), coalesce(p.weight_grams, 0), coalesce(p.length_mm, 0), coalesce(p.width_mm, 0),
       coalesce(p.height_mm, 0), coalesce(p.hs_code, ''), p.verified, coalesce(ct.name, ''), coalesce(pt.name, ''),
       translate(coalesce(p.title_zh, ''), E'\t\n\r', '   '), translate(coalesce(t.title, ''), E'\t\n\r', '   ')
  from product p left join category c on c.id = p.category_id
  left join category_translation ct on ct.category_id = c.id and ct.language = 'es'
  left join category_translation pt on pt.category_id = c.parent_id and pt.language = 'es'
  left join product_translation t on t.product_id = p.id and t.language = 'es';
select 'V', v.id, translate(p.external_id, E'\t\n\r', '   '), translate(v.sku, E'\t\n\r', '   '), coalesce(v.weight_grams, 0) from product_variant v
  join product p on p.id = v.product_id where coalesce(v.package_weight_grams, 0) = 0;
"""


def psql(entorno, sql):
    with tempfile.NamedTemporaryFile('w', suffix='.sql') as f:
        f.write(sql)
        f.flush()
        r = subprocess.run([str(PSQL), entorno, f.name], capture_output=True, text=True, stdin=subprocess.DEVNULL,
                           timeout=600)
    # psql.sh puede salir con 0 aunque la sentencia falle: el error se busca en la salida.
    if r.returncode != 0 or 'ERROR:' in r.stdout + r.stderr:
        raise SystemExit(f'la consulta falló y no se ha guardado nada:\n{(r.stdout + r.stderr)[-1500:]}')
    return r.stdout


def lee_origen(ruta):
    origen = {}
    for linea in Path(ruta).read_text(encoding='utf-8').splitlines():
        if linea.startswith('{'):
            d = json.loads(linea)
            origen[d['e']] = d
    return origen


def monta(salida, origen):
    productos, variantes = {}, defaultdict(list)
    # `split('\n')` y no `splitlines()`, que también corta por separadores que pueden venir dentro de un título.
    for linea in salida.split('\n'):
        c = linea.split('\t')
        if c[0] == 'P' and len(c) == 13:
            o = origen.get(c[2], {})
            titulo = f'{c[11]} {c[12]}'
            brutos = [g for g in map(gramos, o.get('b', [])) if g]
            productos[c[2]] = {
                'id': str(uuid.UUID(c[1])), 'ext': c[2], 'peso': int(c[3]), 'caja': tuple(int(x) for x in c[4:7]), 'hs': c[7],
                'verificado': c[8] == 't', 'categoria': c[9], 'padre': c[10], 'titulo': titulo,
                'infantil': es_infantil(titulo, o.get('t', [])), 'forma': forma(titulo),
                'bruto': max(brutos, default=None), 'declarados': {s: g for s, g in o.get('s', [])}}
        elif c[0] == 'V' and len(c) == 5:
            variantes[c[2]].append((str(uuid.UUID(c[1])), c[3], int(c[4])))
    return productos, variantes


def decide(productos, variantes, refs, excluidos=frozenset()):
    cambios, cortos = [], []
    for ext, p in productos.items():
        suyas = variantes.get(ext, [])
        if ext in excluidos or not suyas:
            continue
        r = refs.get(tipo(p), [])
        mayor = max((g for g in p['declarados'].values() if g), default=None)
        nuevas = []
        for vid, sku, actual in suyas:
            nuevo, fuente = realista(p, p['declarados'].get(sku) or mayor, r)
            if nuevo and nuevo < actual * DESPLOME and not r and ext not in MEDIDOS:
                nuevo, fuente = None, 'desplome sin semejantes'
            nuevas.append((vid, actual, nuevo, fuente))
        bajan = [n for n in nuevas if baja(n[1], n[2])]
        if bajan:
            cambios.append((p, bajan, nuevas))
        antes, despues = max(n[1] for n in nuevas), max((n[2] or 0) for n in nuevas)
        if antes and despues > antes * 1.1:
            cortos.append((p, antes, despues, nuevas[0][3]))
    return cambios, cortos


def escribe_sql(cambios, cajas, movidos, sello):
    v = ',\n'.join(f"('{vid}'::uuid,{n})" for _, bajan, _ in cambios for vid, _, n, _ in bajan)
    # El producto lleva el peso de su variante más ligera, que es el «desde» de la ficha.
    p = ',\n'.join(f"('{p['id']}'::uuid,{min((n if baja(a, n) else a) for _, a, n, _ in todas if a)})"
                   for p, _, todas in cambios)
    sql = f"""\\set ON_ERROR_STOP on
begin;
create temp table nv(id uuid primary key, g int); insert into nv values {v};
create temp table np(id uuid primary key, g int); insert into np values {p};
create table respaldo_peso_variante_{sello} as select v.id, v.weight_grams antes, nv.g nuevo, now() guardado_el
  from product_variant v join nv on nv.id = v.id where v.weight_grams > nv.g;
create table respaldo_peso_producto_{sello} as select p.id, p.external_id, p.weight_grams antes, np.g nuevo,
       p.length_mm, p.width_mm, p.height_mm, now() guardado_el from product p join np on np.id = p.id;
update product_variant v set weight_grams = r.nuevo from respaldo_peso_variante_{sello} r where r.id = v.id;
update product p set weight_grams = r.nuevo from respaldo_peso_producto_{sello} r where r.id = p.id and p.weight_grams > r.nuevo;
"""
    if cajas:
        c = ',\n'.join(f"('{i}'::uuid,{a},{b},{h})" for i, (a, b, h) in cajas)
        sql += f"""create temp table nc(id uuid primary key, l int, w int, h int); insert into nc values {c};
create table respaldo_caja_{sello} as select p.id, p.length_mm, p.width_mm, p.height_mm from product p join nc on nc.id = p.id;
update product p set length_mm = nc.l, width_mm = nc.w, height_mm = nc.h from nc where nc.id = p.id;
"""
    if movidos:
        m = ',\n'.join(f"('{p['id']}'::uuid,'{destino}')" for p, destino in movidos)
        sql += f"""create temp table nm(id uuid primary key, destino text); insert into nm values {m};
create table respaldo_categoria_{sello} as
  select p.id, p.external_id, p.category_id antes, c.id nueva, nm.destino from product p join nm on nm.id = p.id
    join category_translation ct on ct.name = nm.destino and ct.language = 'es'
    join category c on c.id = ct.category_id
    join category_translation pt on pt.category_id = c.parent_id and pt.language = 'es' and pt.name = 'Ropa infantil';
do $$ begin
  if (select count(*) from respaldo_categoria_{sello}) <> (select count(*) from nm) then
    raise exception 'alguna categoría infantil falta o está repetida: no se guarda nada';
  end if;
end $$;
update product p set category_id = r.nueva from respaldo_categoria_{sello} r where r.id = p.id;
"""
    return sql + f"""select (select count(*) from respaldo_peso_variante_{sello}) variantes,
       (select count(*) from respaldo_peso_producto_{sello}) productos;
commit;
"""


def celda(valor):
    """Un texto del proveedor no puede ejecutarse como fórmula ni abrir otra columna al ver el informe en una hoja de cálculo."""
    if not isinstance(valor, str):
        return valor
    limpio = re.sub(r'[;\t\r\n]', ' ', valor)
    return "'" + limpio if limpio.lstrip(' "\'')[:1] in ('=', '+', '-', '@') else limpio


def escribe_csv(ruta, cabecera, filas):
    with open(ruta, 'w', newline='', encoding='utf-8') as f:
        w = csv.writer(f, quoting=csv.QUOTE_ALL)
        w.writerow(cabecera)
        w.writerows([celda(v) for v in fila] for fila in filas)


def informe(carpeta, cambios, cortos, movidos):
    carpeta.mkdir(parents=True, exist_ok=True)
    escribe_csv(carpeta / 'bajan.csv',
                ['external_id', 'tipo', 'verificado', 'antes_max', 'despues_max', 'variantes', 'fuente', 'titulo'],
                [[p['ext'], tipo(p), p['verificado'], max(a for _, a, _, _ in todas),
                  max((n if baja(a, n) else a) for _, a, n, _ in todas), len(bajan), bajan[0][3], p['titulo']]
                 for p, bajan, todas in cambios])
    escribe_csv(carpeta / 'por-debajo-de-su-peso.csv',
                ['external_id', 'tipo', 'verificado', 'actual', 'estimado', 'fuente', 'titulo'],
                [[p['ext'], tipo(p), p['verificado'], a, n, fuente, p['titulo']] for p, a, n, fuente in cortos])
    escribe_csv(carpeta / 'a-categoria-infantil.csv', ['external_id', 'de', 'a', 'titulo'],
                [[p['ext'], p['categoria'], destino, p['titulo']] for p, destino in movidos])
    (carpeta / 'cambiados.txt').write_text('\n'.join(p['ext'] for p, _, _ in cambios) + '\n')


def main():
    a = argparse.ArgumentParser(description='Baja a un valor realista los pesos exagerados del catálogo.')
    a.add_argument('entorno', choices=['des', 'pre', 'pro'])
    a.add_argument('--origen', required=True, help='volcado del crawler, un JSON por línea')
    a.add_argument('--referencias', default='',
                   help='referencias.json del informe de pre; obligatorio en pro, que tiene pocos productos para comparar')
    a.add_argument('--informe', default='', help='carpeta del informe')
    a.add_argument('--excluir', default='', help='fichero con los external_id que no se tocan')
    a.add_argument('--aplicar', action='store_true', help='guarda el resultado; sin esto solo simula')
    a.add_argument('--confirmo-produccion', action='store_true', help='obligatorio para guardar en pro')
    o = a.parse_args()
    if o.entorno == 'pro' and o.aplicar and not o.confirmo_produccion:
        a.error('en producción hace falta --confirmo-produccion')

    if o.entorno == 'pro' and not o.referencias:
        a.error('en producción hacen falta las --referencias calculadas en pre')

    sello = f'{datetime.datetime.now():%Y%m%d_%H%M%S}'
    productos, variantes = monta(psql(o.entorno, CONSULTA), lee_origen(o.origen))
    excluidos = frozenset(Path(o.excluir).read_text().split()) if o.excluir else frozenset()
    refs = lee_referencias(o.referencias) if o.referencias else referencias(productos.values())
    cambios, cortos = decide(productos, variantes, refs, excluidos)
    cajas = [(p['id'], caja_corregida(p)) for p in productos.values() if p['ext'] not in excluidos and caja_corregida(p)]
    movidos = [(p, categoria_infantil(p)) for p in productos.values()
               if p['ext'] not in excluidos and categoria_infantil(p)]
    carpeta = Path(o.informe or tempfile.gettempdir()) / f'pesos-{o.entorno}-{sello}'
    informe(carpeta, cambios, cortos, movidos)
    (carpeta / 'referencias.json').write_text(json.dumps(refs, ensure_ascii=False), encoding='utf-8')

    print(f'{len(productos)} productos: bajan {len(cambios)} ({sum(len(b) for _, b, _ in cambios)} variantes), '
          f'{len(cortos)} quedan por debajo de su peso y NO se tocan, {len(cajas)} cajas infantiles, '
          f'{len(movidos)} a categoría infantil')
    print('fuentes', dict(Counter(b[0][3].split(' (')[0] for _, b, _ in cambios)))
    print('informe en', carpeta)
    if not o.aplicar:
        print('SIMULACIÓN: no se ha cambiado nada. Para guardarlo, añade --aplicar.')
        return
    print(psql(o.entorno, escribe_sql(cambios, cajas, movidos, sello)))
    print(f'GUARDADO en {o.entorno}. Lo anterior está en respaldo_peso_variante_{sello}, respaldo_peso_producto_{sello}'
          f', respaldo_caja_{sello} y respaldo_categoria_{sello}.')
    print('Falta: reindexar los movidos de categoría y recalcular el subsidio de envío (subsidio_de_envio.py).')


if __name__ == '__main__':
    main()
