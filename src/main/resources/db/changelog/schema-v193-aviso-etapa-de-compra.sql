--liquibase formatted sql

--changeset nexadrop:v193-aviso-etapa-de-compra
--comment Registro de avisos del camino al almacen, uno por (pedido, etapa).
--
-- QUE SE ROMPE SIN ESTO. Marcar «enviado» o «recibido» en una compra no tiene guarda de estado y se puede
-- repetir (doble clic, dos replicas): sin una clave en la base el comprador recibiria el mismo aviso varias
-- veces. La clave primaria (order_id, stage) es lo que impide el segundo.
--
-- Tabla nueva: no toca ninguna existente. lock_timeout hace que la migracion FALLE en 5 s en vez de
-- congelar la tienda detras de una consulta larga.
SET lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS order_stage_notice (
    order_id   UUID        NOT NULL,
    stage      VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (order_id, stage)
);

--rollback DROP TABLE IF EXISTS order_stage_notice;
