--liquibase formatted sql

--changeset nexadrop:v200-pedido-de-almacen-por-grupo
--comment Un pedido de cliente puede tener VARIOS pedidos de almacen (uno por grupo de salida): el indice unico pasa a (order_id, grupo).
--
-- DECISION DEL TITULAR (13-dic-2026): cada pedido se reparte en bultos de 2 kg y cada bulto lleva su guia YT.
-- El almacen solo admite un servicio por pedido de almacen (reempaquetar, dividir o consolidar), asi que un
-- pedido de cliente se parte en grupos de salida y cada grupo es una fila aqui. Los pedidos de un solo
-- bulto siguen teniendo UNA fila, con grupo = 1: nada cambia para ellos.
--
-- Orden de las sentencias, y por que:
--  1. `grupo` primero. Con DEFAULT constante el ADD COLUMN no reescribe la tabla (PostgreSQL 11 o superior)
--     y la tabla es pequena (una fila por pedido de almacen), asi que el cerrojo dura milisegundos.
--  2. yt_number pasa a text: ahora lleva TODAS las guias del grupo separadas por comas y varchar(64)
--     reventaba con la cuarta (cada YT son 18 caracteres). varchar -> text no reescribe la tabla.
--  3. Indice nuevo ANTES de quitar el viejo: no hay ni un instante sin garantia de unicidad.
SET lock_timeout = '10s';

ALTER TABLE yunfulfillment_pack_order ADD COLUMN IF NOT EXISTS grupo integer NOT NULL DEFAULT 1;

ALTER TABLE yunfulfillment_pack_order ALTER COLUMN yt_number TYPE text;

CREATE UNIQUE INDEX IF NOT EXISTS uq_yunfulfillment_pack_order_order_grupo
    ON yunfulfillment_pack_order (order_id, grupo);

DROP INDEX IF EXISTS uq_yunfulfillment_pack_order_order;

COMMENT ON COLUMN yunfulfillment_pack_order.grupo IS
  'Grupo de salida dentro del pedido de cliente (1 en adelante): cada grupo es un pedido de almacen.';
COMMENT ON COLUMN yunfulfillment_pack_order.yt_number IS
  'Guias YT del grupo, separadas por comas.';
