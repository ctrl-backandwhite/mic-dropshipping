--liquibase formatted sql

--changeset nexadrop:v222-arancel-sin-cubrir-por-linea
--comment El arancel se ensena a 5,00 EUR y su IVA va en el precio de la linea. Cero = pedido anterior, con el IVA en el arancel.
SET LOCAL lock_timeout = '10s';
ALTER TABLE order_item ADD COLUMN IF NOT EXISTS uncovered_duty_cents integer NOT NULL DEFAULT 0;
--rollback ALTER TABLE order_item DROP COLUMN IF EXISTS uncovered_duty_cents;

--changeset nexadrop:v222-historial-sin-precio-antiguo
--comment Los precios guardados al ver una ficha no llevaban el IVA del arancel: sin ellos, el historial los recalcula.
UPDATE product_view SET precio_visto = NULL, moneda_vista = NULL, precio_visto_formateado = NULL
 WHERE precio_visto IS NOT NULL;
--rollback SELECT 1;
