--liquibase formatted sql

--changeset nexadrop:v191-registro-pedido-almacen-yunfulfillment
--comment Registro automatico (API SOAP) del pedido de consolidacion/reempaquetado en Yunfulfillment: una fila por pedido de cliente.
--
-- Tabla NUEVA a proposito: no se toca ni `orders` ni `supplier_purchase`, que estan en el camino caliente
-- de la tienda. Crear una tabla no pide cerrojo exclusivo sobre ninguna existente (sin FK para no tomarlo
-- tampoco sobre `orders`), asi que no hay cola de consultas que congelar.
--
-- `order_id` es UNICO: es la garantia de idempotencia. Un pedido solo puede tener una fila, y quien la
-- reserva primero (INSERT) es quien llama al almacen. El almacen rechaza un YT duplicado, pero pagar el
-- intento y ensuciar el estado no es gratis.
SET lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS yunfulfillment_pack_order (
    id              uuid          PRIMARY KEY,
    order_id        uuid          NOT NULL,
    status          varchar(24)   NOT NULL,
    order_code      varchar(64),
    service_type    varchar(40),
    yt_number       varchar(64),
    domestic_numbers text,
    draft           boolean       NOT NULL DEFAULT false,
    attempts        integer       NOT NULL DEFAULT 0,
    last_error      text,
    next_attempt_at timestamptz,
    pending_since   timestamptz,
    cancel_reason   varchar(200),
    claimed_at      timestamptz,
    registered_at   timestamptz,
    created_at      timestamptz   NOT NULL DEFAULT now(),
    updated_at      timestamptz   NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_yunfulfillment_pack_order_order ON yunfulfillment_pack_order (order_id);
CREATE INDEX IF NOT EXISTS idx_yunfulfillment_pack_order_status ON yunfulfillment_pack_order (status, next_attempt_at);

COMMENT ON TABLE yunfulfillment_pack_order IS
  'Pedido de consolidacion/reempaquetado registrado por API en Yunfulfillment. Una fila por pedido de cliente (un YT).';
COMMENT ON COLUMN yunfulfillment_pack_order.status IS
  'X';
COMMENT ON COLUMN yunfulfillment_pack_order.pending_since IS 'Cuando el cron detecto el pedido listo; base del aviso por dias pendiente.';
COMMENT ON COLUMN yunfulfillment_pack_order.order_code IS 'order_code que devuelve el almacen al crear la orden.';
