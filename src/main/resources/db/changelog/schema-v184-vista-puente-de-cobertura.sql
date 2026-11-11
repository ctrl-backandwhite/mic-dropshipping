--liquibase formatted sql

--changeset nexadrop:v184-vista-puente-cobertura
--comment Puente para que el relevo de replicas no deje la tienda sin cotizar envio.
--
--QUE SE ROMPE SIN ESTO. La v183 RENOMBRA `cainiao_shipping_zone` a `carrier_shipping_zone`. Liquibase
--corre al arrancar el pod NUEVO, pero las replicas VIEJAS siguen sirviendo durante todo el relevo —en
--PRO son dos— y su codigo consulta la tabla por el nombre anterior. Desde que la migracion renombra
--hasta que cae la ultima replica vieja, esas peticiones fallan.
--
--No es hipotetico: medido en PRE el 11-nov-2026 durante el despliegue de la v183, **7 de cada 10
--peticiones devolvieron 500**. En PRE da igual; en PRO es el checkout sin cotizacion de envio, que es
--el checkout sin venta.
--
--COMO SE ARREGLA. Es un `expand/contract` de manual: mientras convivan las dos versiones del codigo,
--los DOS nombres tienen que resolver. La vista deja el nombre viejo apuntando a la tabla nueva, asi
--que la replica vieja sigue leyendo lo suyo y la nueva lee la tabla de verdad.
--
--EL FILTRO POR TRANSPORTISTA NO ES ADORNO. El codigo viejo no conoce la columna `carrier` y consulta
--sin filtrar: si la vista expusiera todas las filas, una replica vieja ofreceria los destinos de 4PX
--COMO SI FUERAN de YunExpress, y tras cobrar habria que despachar por un canal que ese transportista
--no tiene. Es exactamente el fallo que ya ocurrio el 11-nov al sembrar la tarifa encendida.
--
--Las columnas son las de la tabla vieja, SIN `carrier`: la vista tiene que parecerse a lo que el
--codigo viejo espera, no a lo que hay ahora.
--
--Es AUTOACTUALIZABLE (una sola tabla, sin agregados), asi que si alguna replica vieja escribiera,
--tambien funciona: `carrier` tiene DEFAULT 'YUNEXPRESS' y se rellena sola.
--
--SE RETIRA EN LA SIGUIENTE ENTREGA, cuando no quede ninguna replica con el codigo anterior. Dejarla
--para siempre es peor que no tenerla: esconde a quien siga leyendo el nombre viejo.
CREATE OR REPLACE VIEW cainiao_shipping_zone AS
SELECT id, country_code, country_name, zone, base_cents, per_kg_cents,
       eta_min_days, eta_max_days, enabled, created_at, updated_at, created_by, updated_by
  FROM carrier_shipping_zone
 WHERE carrier = 'YUNEXPRESS';

COMMENT ON VIEW cainiao_shipping_zone IS
  'PUENTE TEMPORAL de la v184: el nombre viejo de carrier_shipping_zone, para que las replicas con el '
  'codigo anterior sobrevivan al relevo. Se retira cuando no quede ninguna. No escribir codigo nuevo '
  'contra esta vista.';

--rollback DROP VIEW IF EXISTS cainiao_shipping_zone;
