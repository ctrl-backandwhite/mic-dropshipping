--liquibase formatted sql

--changeset nexadrop:v210-porte-y-arancel-cobrados
--comment customer_order: porte y arancel cobrados por separado (base del valor declarado al transportista).
--
-- QUE HACE (19-dic-2026). YunExpress liquida el IVA de la UE (prepago V1) y el 33,5 % de Mexico SOLO sobre
-- el valor declarado, y hasta hoy declaramos solo la mercancia a precio de lista. El comprador paga el
-- impuesto sobre mercancia neta + porte cobrado + arancel cobrado, asi que el valor declarado tiene que
-- repartir tambien esos dos conceptos. El pedido guardaba su suma (`shipping_cents`) y el arancel SIN
-- restar la subvencion (`customs_duty_cents`): faltaba el porte y el arancel realmente cobrados.
--
-- NULLABLE y sin DEFAULT: un pedido anterior no los tiene, y un 0 por defecto diria «no se cobro nada».
-- Con NULL el codigo deriva los dos de lo que ya hay (arancel = min(customs_duty_cents, shipping_cents),
-- porte = shipping_cents - arancel).
--
-- SIN CERROJO LARGO. ADD COLUMN sin DEFAULT es un cambio de catalogo (instantaneo), pero pide cerrojo
-- exclusivo: lock_timeout hace que la migracion FALLE en 10 s en vez de encolarse detras de una consulta
-- larga y congelar la tienda. Idempotente (IF NOT EXISTS).
SET lock_timeout = '10s';

ALTER TABLE customer_order
    ADD COLUMN IF NOT EXISTS porte_cobrado_cents   integer,
    ADD COLUMN IF NOT EXISTS arancel_cobrado_cents integer;

COMMENT ON COLUMN customer_order.porte_cobrado_cents IS
    'Porte que se cobro al comprador (tarifa menos subvencion del porte), en centimos USD. NULL = pedido anterior.';
COMMENT ON COLUMN customer_order.arancel_cobrado_cents IS
    'Arancel y tasa de gestion que se cobraron al comprador (menos subvencion del arancel), en centimos USD. NULL = pedido anterior.';
