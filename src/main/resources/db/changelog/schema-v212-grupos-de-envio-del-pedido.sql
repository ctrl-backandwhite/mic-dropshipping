--liquibase formatted sql

--changeset nexadrop:v212-grupos-de-envio-del-pedido
--comment Tabla order_shipping_group: como viaja cada clase de bultos de un pedido dividido (general / con bateria).
--
-- POR QUE (19-dic-2026). Un carrito con bolsos (mercancia general) y relojes con pila no tenia canal comun: la
-- unica linea que admite la pila cuesta mas por kilo, y apilado el volumen pasaba de los 2 kg tarifados. El
-- titular decidio partirlo POR CLASE y llevar cada clase por la linea mas barata que admite SU mercancia, del
-- mismo transportista, cada bulto con su guia. El pedido tiene que recordar ese plan: la aduana cuenta los
-- derechos por bulto y la emision de guias elige el canal de cada bulto segun su clase.
--
-- QUE HACE. Crea la tabla, solo nueva: no toca ninguna existente (no hay cerrojo que temer en customer_order).
-- SOLO tiene filas en pedidos divididos (dos por pedido: GENERAL y BATERIA); el pedido que viaja junto sigue
-- usando customer_order.shipping_channel_code, que en uno dividido es el canal del grupo GENERAL. La clase se
-- guarda por NOMBRE (enum ClaseDeBulto). Unica por (pedido, clase).
--
-- Idempotente: IF NOT EXISTS.
SET lock_timeout = '10s';

CREATE TABLE IF NOT EXISTS order_shipping_group (
    id            UUID PRIMARY KEY,
    order_id      UUID NOT NULL REFERENCES customer_order(id) ON DELETE CASCADE,
    clase         VARCHAR(16) NOT NULL,
    carrier       VARCHAR(32) NOT NULL,
    channel_code  VARCHAR(64) NOT NULL,
    channel_name  VARCHAR(255),
    amount_cents  INTEGER NOT NULL DEFAULT 0,
    created_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    CONSTRAINT uq_order_shipping_group_order_clase UNIQUE (order_id, clase)
);

COMMENT ON TABLE order_shipping_group IS
    'Plan de envio de un pedido DIVIDIDO: una fila por clase de bultos (GENERAL/BATERIA) con su linea y su porte. Vacio en pedidos que viajan juntos.';
COMMENT ON COLUMN order_shipping_group.amount_cents IS
    'Porte de este grupo en centimos USD, antes de subvencion y derechos de aduana.';

--rollback DROP TABLE IF EXISTS order_shipping_group;
