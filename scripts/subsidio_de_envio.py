#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Pone en cada producto su «Subsidio de envío»: lo que YunExpress cobra por llevar UNA unidad a un país.

    python3 backend/scripts/subsidio_de_envio.py pre                # simula: enseña qué cambiaría
    python3 backend/scripts/subsidio_de_envio.py pre --aplicar      # lo guarda, con copia de lo anterior
    python3 backend/scripts/subsidio_de_envio.py pre --pais FR      # con otro destino (por defecto ES)
    python3 backend/scripts/subsidio_de_envio.py pre --con-volumen  # incluye los que se cobran por volumen
    python3 backend/scripts/subsidio_de_envio.py pre --partida 42 --solo-peso --solo-vacios
                                     # bolsos sin subsidio, por su peso real aunque se cobren por volumen
    python3 backend/scripts/subsidio_de_envio.py pre --solo-bajar --productos cambiados.txt
                                     # tras `pesos_realistas.py`: solo esos productos, y ningún precio sube

No hace falta entrar en la web de YunExpress: los precios salen de `carrier_rate`, que el cron rellena
cada tres horas preguntándoselos a su API con nuestra cuenta. Son los mismos que da su calculadora.

Repite la cuenta que hace la tienda al cotizar (`CarrierRateService`, `CarrierEligibilityService` y
`chargeableWeightGrams`); si alguna cambia allí, hay que cambiarla aquí:

  · la línea más barata de las que admiten el producto, por su partida arancelaria y su batería;
  · el peso de la variante MÁS pesada, para no quedarse corto con ninguna talla;
  · el volumétrico, solo en las líneas que lo cobran (la de ropa no). Los que salen a cobrar por volumen
    se dejan APARTE salvo con `--con-volumen`: casi todos son bolsos y mochilas cuyas medidas son las de
    la pieza llena, y plegados cuestan mucho menos (una mochila de 350 g salía a 292 RMB);
  · redondeado hacia arriba al yuan.

Se saltan, y se dicen, los productos sin partida o sin peso: esos no se pueden enviar.

No toca nada más que `product.shipping_user_cny` y NO anuncia al bus: lo que ya esté en producción no
cambia hasta que se vuelva a verificar o a anunciar.
"""
import argparse
import datetime
import subprocess
import tempfile
from pathlib import Path

RAIZ = Path(__file__).resolve().parents[2]
PSQL = RAIZ / 'infra' / 'vps' / 'psql.sh'
EXEC = RAIZ / 'infra' / 'vps' / 'exec.sh'
#: A partir de este volumen (cm3) se cobra por volumen. El de `nexadrop.yunexpress.volumetric-min-cm3`.
VOLUMEN_MINIMO_CM3 = 6000
#: Si faltan tantos productos por calcular es que algo va mal (sin tarifas, sin reglas): no se guarda.
MAXIMO_SIN_CALCULAR = 0.02

CALCULO = """
create temp table calculo as
with unidad as (
  select p.id, p.external_id, p.verified, p.shipping_user_cny antes, nullif(trim(p.hs_code), '') hs,
         upper(coalesce(nullif(trim(p.battery_type), ''), '?')) <> 'NONE' con_bateria,
         max(coalesce(nullif(v.package_weight_grams, 0), nullif(v.weight_grams, 0),
                      nullif(p.package_weight_grams, 0), nullif(p.weight_grams, 0))) gramos,
         max(coalesce(nullif(p.length_mm, 0), v.length_mm)::numeric * coalesce(nullif(p.width_mm, 0), v.width_mm)
             * coalesce(nullif(p.height_mm, 0), v.height_mm) / 1000) cm3
    from product p left join product_variant v on v.product_id = p.id and v.active
   group by p.id),
canal as (
  select r.channel_code, r.admite_bateria,
         string_to_array(nullif(replace(r.capitulos_admitidos, ' ', ''), ''), ',') capitulos,
         coalesce(l.volumetric_divisor, 0) divisor, coalesce(l.min_billable_grams, 0) minimo
    from carrier_channel_rule r
    left join lateral (select * from carrier_channel_limit x
                        where x.carrier = r.carrier and x.channel_code = r.channel_code and x.active
                          and x.country_code in ('{pais}', '*') order by x.country_code = '*' limit 1) l on true
   where r.carrier = 'YUNEXPRESS' and r.active),
opcion as (
  select u.id, c.channel_code, greatest(u.gramos, c.minimo,
           case when not {solo_peso} and u.cm3 >= {cm3} and c.divisor > 0 then round(u.cm3 / c.divisor * 1000)::int else 0 end) facturable
    from unidad u join canal c
      on (c.admite_bateria or not u.con_bateria)
     and (c.capitulos is null
          or exists (select 1 from unnest(c.capitulos) cap
                      where starts_with(regexp_replace(u.hs, '[^0-9]', '', 'g'), cap)))
   where u.hs is not null and u.gramos > 0),
precio as (
  select o.id, o.channel_code, o.facturable,
         round(t.registro_rmb + t.precio_rmb_kg * greatest(
           case when t.escalon_gramos > 0 then ceil(o.facturable::numeric / t.escalon_gramos) * t.escalon_gramos
                else o.facturable end, t.min_gramos) / 1000, 2) rmb
    from opcion o
    join lateral (select * from carrier_rate t where t.carrier = 'YUNEXPRESS' and t.activo
                     and t.country_code = '{pais}' and t.channel_code = o.channel_code
                     and t.hasta_gramos >= o.facturable order by t.hasta_gramos limit 1) t on true),
mejor as (select distinct on (id) * from precio order by id, rmb)
select u.id, u.external_id, u.verified, u.antes, u.hs, u.gramos, m.channel_code linea, m.facturable, m.rmb,
       ceil(m.rmb) calculado, coalesce(m.facturable > u.gramos, false) por_volumen
  from unidad u left join mejor m on m.id = u.id;
alter table calculo add column nuevo numeric;
update calculo set nuevo = calculado
 where ({con_volumen} or not por_volumen) and ({partida} = '' or starts_with(regexp_replace(hs, '[^0-9]', '', 'g'), {partida}))
   and (not {solo_vacios} or coalesce(antes, 0) = 0)
   and (not {solo_bajar} or calculado < antes)
   and ({productos} = '' or external_id = any(string_to_array({productos}, ',')));
"""

RESUMEN = """
select case when calculado is null then 'SIN CALCULAR' when nuevo is null and por_volumen then 'APARTE, POR VOLUMEN'
            when nuevo is null then 'NO SE TOCA' else linea end linea,
       count(*) productos, min(nuevo) minimo, round(avg(nuevo)) medio,
       max(nuevo) maximo from calculo group by 1 order by 2 desc;
select case when nuevo is null then 'no se toca' when coalesce(antes, 0) = 0 then 'estaba vacío'
            when nuevo < antes then 'baja' when nuevo > antes then 'sube' else 'igual' end cambio,
       count(*) productos, count(*) filter (where verified) verificados from calculo group by 1 order by 2 desc;
select external_id, hs, gramos from calculo where calculado is null order by 1 limit 60;
"""

GUARDA = """
do $$
declare total int; huecos int;
begin
  select count(*), count(*) filter (where calculado is null) into total, huecos from calculo;
  if huecos > total * {tope} then
    raise exception 'sin calcular % de %: no se guarda nada', huecos, total;
  end if;
end $$;
create table {copia} as
  select c.id, c.external_id, c.antes, c.nuevo, c.linea, c.gramos, now() guardado_el
    from calculo c where c.nuevo is not null and c.antes is distinct from c.nuevo;
update product p set shipping_user_cny = c.nuevo from {copia} c where c.id = p.id;
select count(*) productos_cambiados from {copia};
"""


def psql(entorno, sql):
    with tempfile.NamedTemporaryFile('w', suffix='.sql') as f:
        f.write(sql)
        f.flush()
        r = subprocess.run([str(PSQL), entorno, f.name], capture_output=True, text=True,
                           stdin=subprocess.DEVNULL, timeout=240)
    # psql.sh puede salir con 0 aunque la sentencia falle: el error se busca en la salida.
    if r.returncode != 0 or 'ERROR:' in r.stdout + r.stderr:
        raise SystemExit(f'la consulta falló y no se ha guardado nada:\n{(r.stdout + r.stderr)[-1500:]}')
    return r.stdout


def refresca_precios(entorno):
    """La tienda guarda los precios calculados hasta 20 minutos: se le avisa para que los recalcule ya."""
    subprocess.run([str(EXEC), f'docker exec nexadrop-{entorno}-redis sh -c "REDISCLI_AUTH=\\$REDIS_PASSWORD '
                    f'redis-cli PUBLISH nexadrop:precio:invalidado subsidio-de-envio"'],
                   stdin=subprocess.DEVNULL, capture_output=True, timeout=120, check=True)


def main():
    a = argparse.ArgumentParser(description='Subsidio de envío de cada producto según YunExpress.')
    a.add_argument('entorno', choices=['des', 'pre', 'pro'])
    a.add_argument('--pais', default='ES', help='país de destino, dos letras (ES por defecto)')
    a.add_argument('--con-volumen', action='store_true', help='incluye los que YunExpress cobraría por volumen')
    a.add_argument('--solo-peso', action='store_true',
                   help='calcula por el peso real aunque la línea cobre por volumen (p. ej. bolsos plegables)')
    a.add_argument('--partida', default='',
                   help='solo los que empiezan por esa partida: 42 = bolsos, 6403 = calzado de piel')
    a.add_argument('--solo-vacios', action='store_true', help='solo los que aún no tienen subsidio')
    a.add_argument('--solo-bajar', action='store_true', help='descarta los que saldrían más caros que ahora')
    a.add_argument('--productos', default='', help='fichero con los external_id a los que se limita, uno por línea')
    a.add_argument('--aplicar', action='store_true', help='guarda el resultado; sin esto solo simula')
    a.add_argument('--confirmo-produccion', action='store_true', help='obligatorio para guardar en pro')
    o = a.parse_args()
    pais = o.pais.strip().upper()
    if not (len(pais) == 2 and pais.isalpha()):
        a.error('--pais son dos letras, por ejemplo ES')
    if o.entorno == 'pro' and o.aplicar and not o.confirmo_produccion:
        a.error('en producción hace falta --confirmo-produccion')

    partida = o.partida.strip()
    if partida and not (2 <= len(partida) <= 6 and partida.isdigit()):
        a.error('--partida son de 2 a 6 cifras, por ejemplo 42 o 6403')
    productos = Path(o.productos).read_text().split() if o.productos else []
    if o.productos and not (productos and all(p.isalnum() for p in productos)):
        a.error('--productos es un fichero con un external_id por línea')
    calculo = CALCULO.format(pais=pais, cm3=VOLUMEN_MINIMO_CM3, con_volumen=str(o.con_volumen).lower(),
                             solo_peso=str(o.solo_peso).lower(), partida=f"'{partida}'",
                             solo_vacios=str(o.solo_vacios).lower(), solo_bajar=str(o.solo_bajar).lower(),
                             productos=f"'{','.join(productos)}'")
    if not o.aplicar:
        print(psql(o.entorno, '\\set ON_ERROR_STOP on\n' + calculo + RESUMEN))
        print('SIMULACIÓN: no se ha cambiado nada. Para guardarlo, añade --aplicar.')
        return
    copia = f'respaldo_subsidio_envio_{datetime.datetime.now():%Y%m%d_%H%M%S}'
    print(psql(o.entorno, '\\set ON_ERROR_STOP on\nbegin;\n' + calculo + RESUMEN
               + GUARDA.format(copia=copia, tope=MAXIMO_SIN_CALCULAR) + 'commit;\n'))
    refresca_precios(o.entorno)
    print(f'GUARDADO en {o.entorno}. Copia de lo anterior en la tabla {copia}. Para deshacerlo:\n'
          f'  update product p set shipping_user_cny = c.antes from {copia} c where c.id = p.id;')


if __name__ == '__main__':
    main()
