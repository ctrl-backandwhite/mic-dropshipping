--liquibase formatted sql

--changeset nexadrop:v221-iva-incluido-en-el-precio
--comment El IVA va dentro de los precios donde lo liquidamos. Nulo = pedido anterior, con su linea de impuesto aparte.
SET LOCAL lock_timeout = '10s';
ALTER TABLE customer_order ADD COLUMN IF NOT EXISTS prices_include_tax boolean;
ALTER TABLE customer_order ADD COLUMN IF NOT EXISTS tax_rate_bps integer;
--rollback ALTER TABLE customer_order DROP COLUMN IF EXISTS prices_include_tax;
--rollback ALTER TABLE customer_order DROP COLUMN IF EXISTS tax_rate_bps;

--changeset nexadrop:v221-historial-sin-precio-antiguo
--comment Los precios guardados al ver una ficha no llevaban IVA: sin ellos, el historial los vuelve a calcular.
UPDATE product_view SET precio_visto = NULL, moneda_vista = NULL, precio_visto_formateado = NULL
 WHERE precio_visto IS NOT NULL;
--rollback SELECT 1;
