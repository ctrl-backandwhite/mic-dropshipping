--liquibase formatted sql

--changeset nexadrop:v217-pedido-de-tienda-unico
--comment Un aviso repetido de una tienda conectada devuelve el pedido que ya creo, en vez de otro.
--
-- La referencia de la tienda se guardaba en external_order_id sin decir de QUE tienda era, y nadie la miraba al llegar
-- otro aviso igual: cada reintento creaba un pedido. Dos tiendas distintas si pueden repetir numero.
--
-- Los pedidos anteriores quedan con la tienda a nulo y fuera del indice, asi que no puede fallar por duplicados viejos.
SET lock_timeout = '10s';

ALTER TABLE customer_order ADD COLUMN IF NOT EXISTS shop_connection_id UUID;
CREATE UNIQUE INDEX IF NOT EXISTS ux_order_shop_external
    ON customer_order(shop_connection_id, external_order_id)
    WHERE shop_connection_id IS NOT NULL;

--rollback DROP INDEX IF EXISTS ux_order_shop_external;
--rollback ALTER TABLE customer_order DROP COLUMN IF EXISTS shop_connection_id;
