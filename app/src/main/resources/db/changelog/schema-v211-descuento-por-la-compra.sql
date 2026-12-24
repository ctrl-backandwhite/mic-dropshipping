--liquibase formatted sql

--changeset nexadrop:v211-descuento-por-la-compra
--comment customer_order: descuento por la compra (sobrante de la subvencion del arancel), desglosado.
--
-- QUE HACE (19-dic-2026). La subvencion del arancel va dentro del precio de CADA unidad, pero la aduana de la
-- UE cobra 5 EUR por partida y bulto. Con varias unidades de la misma partida el comprador pagaba de mas y el
-- sobrante se quedaba como ganancia. Desde hoy ese sobrante se descuenta del total antes del IVA y el comprador
-- lo ve como «descuento por tu compra». El importe YA va sumado en `discount_cents` (lo que resta el total);
-- esta columna solo lo desglosa.
--
-- NULLABLE y sin DEFAULT: NULL = pedido anterior, sin desglose.
-- lock_timeout: ADD COLUMN sin DEFAULT es instantaneo pero pide cerrojo exclusivo; mejor fallar en 10 s que
-- congelar la tienda detras de una consulta larga. Idempotente (IF NOT EXISTS).
SET lock_timeout = '10s';

ALTER TABLE customer_order
    ADD COLUMN IF NOT EXISTS descuento_compra_cents integer;

COMMENT ON COLUMN customer_order.descuento_compra_cents IS
    'Descuento por la compra: sobrante de la subvencion del arancel devuelto antes del IVA, en centimos USD. Ya incluido en discount_cents. NULL = pedido anterior.';
