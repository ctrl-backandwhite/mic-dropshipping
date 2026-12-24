#!/usr/bin/env python3
"""Completa los datos sin los que un producto se puede cobrar y no enviar: partida, peso, batería, caja, material y uso.

    python3 scripts/completa_aduana.py pre --origen origen.jsonl --informe /tmp/informe            # simula
    python3 scripts/completa_aduana.py pre --origen origen.jsonl --informe /tmp/informe --aplicar  # guarda

El 24-dic-2026 el titular ordenó que ni PRE ni PRO tengan productos sin partida o sin peso. Solo rellena huecos, con una
excepción decidida por él: los juegos de regalo (`ofi-reg-16`), que estaban casi todos a 200 g, llevan su peso real aunque
suba el precio, y los que llevan perfume o mechero se pausan, porque son mercancía peligrosa. No toca `verified`.

La partida de un juego no la da su categoría sino su contenido: se clasifica por la pieza que le da el carácter (regla general
interpretativa 3). El peso es el que declara el proveedor si es creíble frente a la suma de las piezas; si no, la suma.
"""
import argparse
import datetime
import re
import statistics
import tempfile
import uuid
from collections import defaultdict
from pathlib import Path

import pesos_realistas

JUEGOS = 'ofi-reg-16'

# Pieza: (expresión en el texto del proveedor, gramos). Las sumas se contrastaron con los juegos cuyo peso sí es fiable:
# ocho piezas suman 725 g y el proveedor declara 700; nueve suman 535 y declara 500.
PIEZAS = {
    'reloj': (r'手表|钢表', 60),
    'gafas': (r'墨镜', 35),
    'cartera': (r'钱包|皮夹|卡包', 90),
    'cinturón': (r'皮带(?!扣)', 150),
    'hebilla': (r'皮带扣|扣头', 60),
    'llavero': (r'钥匙扣', 30),
    'libreta': (r'笔记本', 300),
    'bolígrafo': (r'(?<!水)笔(?!记本|芯)', 20),
    'pasador': (r'领带夹', 10),
    'corbata': (r'领带(?!夹)', 50),
    'gemelos': (r'袖扣', 15),
    'cuentas': (r'念珠|手串|串珠', 40),
    'pulsera': (r'手链|手环', 20),
    'collar': (r'项链', 20),
    'pendientes': (r'耳环|耳钉', 10),
    'anillo': (r'戒指', 10),
    'perfume': (r'香水', 130),
    'mechero': (r'打火机', 40),
    'termo': (r'保温杯', 300),
    'memoria': (r'[uU]盘', 15),
}
PELIGROSAS = {'perfume', 'mechero'}
ESTUCHE_GRANDE, ESTUCHE_PEQUENO = 200, 110
CAJA_GRANDE, CAJA_PEQUENA = (295, 215, 50), (180, 140, 60)
# Medidas que declara el propio proveedor.
CAJA_DECLARADA = {'1081940457474': (295, 215, 40), '835941903060': (290, 210, 50)}
# Fuera de esta banda, lo declarado es un relleno (30 g) o la caja de transporte entera (6 kg).
CREIBLE = (0.6, 2.6)

# partida: (material, uso) declarados, en inglés: los lee la aduana de destino.
DECLARACION = {
    '910211': ('Alloy case and PU strap', 'Gift set with quartz wrist watch'),
    '900410': ('Plastic frame and PU leather', 'Gift set with sunglasses'),
    '960810': ('Paper and plastic', 'Gift set with ballpoint pen and notebook'),
    '420232': ('Synthetic PU leather', 'Gift set with wallet'),
}

CAJA_BANADOR = (200, 150, 30)
# Huecos por partida en las familias sin perfil: (material, uso, caja).
POR_PARTIDA = {
    '611241': ('Knitted polyester and elastane', 'Womens swimwear', CAJA_BANADOR),
    '611430': ('Knitted synthetic fabric', 'Womens beachwear', CAJA_BANADOR),
    '620892': ('Polyester woven fabric', 'Womens beach cover-up', CAJA_BANADOR),
    '621143': ('Polyester woven fabric', 'Womens beach cover-up', CAJA_BANADOR),
    '620293': ('Polyester woven fabric', 'Womens coat, daily wear', (320, 240, 50)),
    '620423': ('Polyester woven fabric', 'Womens casual set, daily wear', (320, 240, 50)),
    '640419': ('Textile upper and rubber sole', 'Womens casual shoes', (320, 200, 120)),
    '630790': ('Polyester textile', 'Christmas bottle cover', (200, 120, 20)),
    '711719': ('Synthetic leather and alloy', 'Fashion choker', (120, 100, 30)),
}


def piezas(texto):
    """Cuenta las piezas que nombra el proveedor: «手链3串» y «手链*3» son tres pulseras."""
    cuenta = {}
    for pieza, (patron, _) in PIEZAS.items():
        m = re.search(patron, texto or '')
        if m:
            veces = re.match(r'[*×]?(\d)(?=[串条+＋)）]|$)', texto[m.end():])
            cuenta[pieza] = int(veces.group(1)) if veces else 1
    return cuenta


def contenido(opcion, titulo):
    """Lo que dice la variante; si no detalla las piezas («套装»), lo que dice el título."""
    c = piezas(opcion)
    return c if len(c) > 1 else piezas(titulo)


def es_grande(c):
    return bool({'cinturón', 'corbata', 'libreta'} & set(c)) or sum(c.values()) >= 6


def suma(c):
    return sum(PIEZAS[p][1] * n for p, n in c.items()) + (ESTUCHE_GRANDE if es_grande(c) else ESTUCHE_PEQUENO)


def peso_del_juego(c, declarado):
    """(gramos, de dónde sale)."""
    calculado = suma(c)
    if declarado and CREIBLE[0] * calculado <= declarado <= CREIBLE[1] * calculado:
        return declarado, 'declarado'
    return round(calculado, -1), 'suma de las piezas'


def partida_del_juego(contenidos):
    """La de la pieza principal, si está en más de la mitad de las variantes."""
    for pieza, partida in (('reloj', '910211'), ('gafas', '900410'), ('libreta', '960810'), ('cartera', '420232')):
        if sum(pieza in c for c in contenidos) * 2 > len(contenidos):
            return partida
    raise ValueError(f'juego sin pieza principal: {contenidos}')


def completa_juego(producto, variantes, origen):
    """Todos los datos de un juego. `origen` es {'w': gramos, 's': [[sku, gramos]]} del rastreador, o nada."""
    declarados = {str(s): g for s, g in (origen or {}).get('s', [])}
    general = (origen or {}).get('w')
    contenidos, pesos = [], {}
    fuentes = set()
    for v in variantes:
        c = contenido(v['opcion'], producto['titulo'])
        contenidos.append(c)
        pesos[v['id']], fuente = peso_del_juego(c, declarados.get(v['sku']) or general)
        fuentes.add(fuente)
    partida = partida_del_juego(contenidos)
    material, uso = DECLARACION[partida]
    # Peligro y batería fallan hacia el lado seguro: basta con que los nombre el título o UNA variante.
    todo = set(piezas(producto['titulo'])).union(*contenidos, *(piezas(v['opcion']) for v in variantes))
    grande = sum(map(es_grande, contenidos)) * 2 > len(contenidos)
    return {'partida': partida, 'bateria': 'BUILT_IN' if 'reloj' in todo else 'NONE', 'material': material, 'uso': uso,
            'caja': CAJA_DECLARADA.get(producto['ext']) or (CAJA_GRANDE if grande else CAJA_PEQUENA),
            'peso': min(pesos.values()), 'variantes': pesos, 'fuente': ' y '.join(sorted(fuentes)),
            'pausar': bool(PELIGROSAS & todo)}


def completa_huecos(producto, variantes):
    """Solo lo que falta. Un producto sin partida y sin perfil no se adivina: se devuelve en `falta`."""
    r = {'variantes': {}, 'falta': []}
    con_peso = [v for v in variantes if v['peso']]
    for v in variantes:
        if not v['peso']:
            iguales = [o['peso'] for o in con_peso if o['talla'] and o['talla'] == v['talla']]
            g = round(statistics.median(iguales)) if iguales else max([o['peso'] for o in con_peso], default=0)
            g = g or producto['peso']
            if g:
                r['variantes'][v['id']] = g
            else:
                r['falta'].append('peso de variante')
    if not producto['peso']:
        # Como en todo el catálogo, el producto lleva el peso de su variante más ligera.
        r['peso'] = min([o['peso'] for o in con_peso], default=0)
        if not r['peso']:
            r['falta'].append('peso')
    if not producto['partida']:
        r['falta'].append('partida')
        return r
    if not (producto['material'] and producto['uso'] and all(producto['caja'])):
        if producto['partida'] not in POR_PARTIDA:
            r['falta'].append(f'material, uso o caja de la partida {producto["partida"]}')
            return r
        r['material'], r['uso'], r['caja'] = POR_PARTIDA[producto['partida']]
    return r


CONSULTA = r"""
\pset format unaligned
\pset tuples_only on
\pset fieldsep '\x1f'
with afectados as (
  select p.* , c.slug cat from product p left join category c on c.id = p.category_id
  where c.slug = '""" + JUEGOS + r"""' or coalesce(trim(p.hs_code), '') = '' or coalesce(p.weight_grams, 0) <= 0
     or coalesce(p.length_mm, 0) <= 0 or coalesce(p.width_mm, 0) <= 0 or coalesce(p.height_mm, 0) <= 0
     or coalesce(trim(p.customs_material), '') = '' or coalesce(trim(p.customs_usage), '') = ''
     or exists (select 1 from product_variant v where v.product_id = p.id and coalesce(v.weight_grams, 0) <= 0))
select 'P', id, translate(coalesce(external_id, ''), E'\n\r\x1f', '   '), cat, translate(coalesce(hs_code, ''), E'\n\r\x1f', '   '), coalesce(weight_grams, 0), translate(coalesce(customs_material, ''), E'\n\r\x1f', '   '),
       translate(coalesce(customs_usage, ''), E'\n\r\x1f', '   '), coalesce(length_mm, 0), coalesce(width_mm, 0), coalesce(height_mm, 0),
       translate(coalesce(title_zh, ''), E'\n\r\x1f', '   ') from afectados;
select 'V', v.id, v.product_id, translate(coalesce(v.sku, ''), E'\n\r\x1f', '   '), coalesce(v.weight_grams, 0), translate(coalesce(v.options_json->>'Talla', ''), E'\n\r\x1f', '   '),
       translate(coalesce(v.options_json->>'Color', ''), E'\n\r\x1f', '   ')
from product_variant v join product p on p.id = v.product_id left join category c on c.id = p.category_id
where c.slug = '""" + JUEGOS + r"""' or coalesce(p.weight_grams, 0) <= 0
   or exists (select 1 from product_variant x where x.product_id = p.id and coalesce(x.weight_grams, 0) <= 0);
"""


def monta(salida):
    productos, variantes = {}, defaultdict(list)
    for linea in salida.split('\n'):
        c = linea.split('\x1f')
        if c[0] in ('P', 'V') and len(c) != (12 if c[0] == 'P' else 7):
            raise SystemExit(f'fila con {len(c)} columnas, no se sigue: {linea[:120]!r}')
        if c[0] == 'P':
            productos[c[1]] = {'id': c[1], 'ext': c[2], 'cat': c[3], 'partida': c[4], 'peso': int(c[5]), 'material': c[6],
                               'uso': c[7], 'caja': tuple(map(int, c[8:11])), 'titulo': c[11]}
        elif c[0] == 'V':
            variantes[c[2]].append({'id': c[1], 'sku': c[3], 'peso': int(c[4]), 'talla': c[5], 'opcion': c[6]})
    return productos, variantes


def texto_sql(valor):
    """Los textos salen de constantes de este fichero, nunca del catálogo; aun así se escapan."""
    return "'" + str(valor).replace("'", "''") + "'"


def uuid_sql(valor):
    return f"'{uuid.UUID(valor)}'::uuid"


def numero(valor):
    return 'null::int' if valor is None else str(int(valor))


def escribe_sql(resultados, sello):
    filas, pesos = [], []
    for p, r in resultados:
        caja = r.get('caja') or (None, None, None)
        filas.append(f"({uuid_sql(p['id'])}, {texto_sql(r.get('partida', ''))}, "
                     f"{texto_sql(r.get('bateria', ''))}, {texto_sql(r.get('material', ''))}, {texto_sql(r.get('uso', ''))}, "
                     f"{', '.join(map(numero, caja))}, {numero(r.get('peso'))}, {str(p['cat'] == JUEGOS).lower()}, "
                     f"{str(r.get('pausar', False)).lower()})")
        pesos += [f"({uuid_sql(v)}, {int(g)})" for v, g in r['variantes'].items()]
    variantes = f"""
create temp table nv(id uuid primary key, g int) on commit drop;
insert into nv values {', '.join(pesos)};
create table respaldo_aduana_variante_{sello} as
  select v.id, v.weight_grams antes, nv.g nuevo, now() guardado_el from product_variant v join nv on nv.id = v.id;
update product_variant v set weight_grams = nv.g from nv where nv.id = v.id and v.weight_grams is distinct from nv.g;
""" if pesos else ''
    return f"""\\set ON_ERROR_STOP on
begin;
set local lock_timeout = '10s';
create temp table np(id uuid primary key, hs text, bat text, mat text, uso text, l int, a int, h int, g int, juego bool,
                     pausar bool) on commit drop;
insert into np values {', '.join(filas)};
create table respaldo_aduana_producto_{sello} as
  select p.id, p.external_id, p.hs_code, p.battery_type, p.customs_material, p.customs_usage, p.length_mm, p.width_mm,
         p.height_mm, p.weight_grams, p.status, now() guardado_el from product p join np on np.id = p.id;
{variantes}
-- En los juegos manda lo calculado; en el resto solo se llena lo vacío.
update product p set
  hs_code = case when np.juego then np.hs else p.hs_code end,
  battery_type = case when np.juego and np.bat <> 'NONE' then np.bat else p.battery_type end,
  customs_material = case when np.juego then np.mat else coalesce(nullif(trim(p.customs_material), ''), nullif(np.mat, '')) end,
  customs_usage = case when np.juego then np.uso else coalesce(nullif(trim(p.customs_usage), ''), nullif(np.uso, '')) end,
  length_mm = coalesce(nullif(p.length_mm, 0), np.l),
  width_mm = coalesce(nullif(p.width_mm, 0), np.a),
  height_mm = coalesce(nullif(p.height_mm, 0), np.h),
  weight_grams = case when np.juego then np.g else coalesce(nullif(p.weight_grams, 0), np.g) end,
  status = case when np.pausar then 'PAUSED' else p.status end
from np where np.id = p.id;
commit;
select (select count(*) from respaldo_aduana_producto_{sello}) productos_revisados;
"""


def main():
    a = argparse.ArgumentParser(description='Completa partida, peso, batería, caja, material y uso.')
    a.add_argument('entorno', choices=['des', 'pre', 'pro'])
    a.add_argument('--origen', required=True, help='volcado del crawler, un JSON por línea')
    a.add_argument('--informe', default='', help='carpeta del informe')
    a.add_argument('--aplicar', action='store_true', help='guarda el resultado; sin esto solo simula')
    a.add_argument('--confirmo-produccion', action='store_true', help='obligatorio para guardar en pro')
    o = a.parse_args()
    if o.entorno == 'pro' and o.aplicar and not o.confirmo_produccion:
        a.error('en producción hace falta --confirmo-produccion')

    productos, variantes = monta(pesos_realistas.psql(o.entorno, CONSULTA))
    origen = pesos_realistas.lee_origen(o.origen)
    resultados = []
    for p in productos.values():
        r = completa_juego(p, variantes[p['id']], origen.get(p['ext'])) if p['cat'] == JUEGOS \
            else completa_huecos(p, variantes[p['id']])
        resultados.append((p, r))
    sello = f'{datetime.datetime.now():%Y%m%d_%H%M%S}'
    carpeta = Path(o.informe or tempfile.gettempdir()) / f'aduana-{o.entorno}-{sello}'
    carpeta.mkdir(parents=True)
    pesos_realistas.escribe_csv(carpeta / 'completados.csv', ['external_id', 'categoria', 'partida_antes', 'partida', 'bateria',
                                'peso_antes', 'peso', 'fuente', 'caja', 'variantes', 'pausado', 'falta', 'titulo'],
                                [[p['ext'], p['cat'], p['partida'], r.get('partida', ''), r.get('bateria', ''), p['peso'],
                                  r.get('peso', ''), r.get('fuente', ''), 'x'.join(map(str, r.get('caja', ()))),
                                  len(r['variantes']), 'sí' if r.get('pausar') else '', ' / '.join(r.get('falta', [])),
                                  p['titulo']] for p, r in resultados])
    (carpeta / 'con-precio.txt').write_text('\n'.join(p['ext'] for p, r in resultados
                                                     if r.get('peso') or r['variantes']) + '\n')
    faltan = [(p['ext'], r['falta']) for p, r in resultados if r.get('falta')]
    print(f'{len(resultados)} productos incompletos o juegos, {sum(len(r["variantes"]) for _, r in resultados)} variantes, '
          f'{sum(bool(r.get("pausar")) for _, r in resultados)} se pausan')
    print('informe en', carpeta)
    if faltan:
        raise SystemExit(f'sin dato fiable para {faltan}: complétalos a mano. No se ha guardado nada.')
    if not resultados:
        print('Nada que completar.')
        return
    if not o.aplicar:
        print('SIMULACIÓN: no se ha cambiado nada. Para guardarlo, añade --aplicar.')
        return
    print(pesos_realistas.psql(o.entorno, escribe_sql(resultados, sello)))
    print(f'GUARDADO en {o.entorno}. Lo anterior está en respaldo_aduana_producto_{sello} y respaldo_aduana_variante_{sello}.')
    print('Falta: subsidio_de_envio.py --productos con-precio.txt y reindexar.')


if __name__ == '__main__':
    main()
