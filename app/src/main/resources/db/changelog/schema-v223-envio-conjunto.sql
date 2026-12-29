--liquibase formatted sql

--changeset nexadrop:v223-envio-conjunto
--comment Varios pedidos del mismo comprador y direccion en un solo paquete. Un pedido solo puede tener una decision vigente.
SET LOCAL lock_timeout = '10s';
CREATE TABLE IF NOT EXISTS joint_shipment (
    id                   uuid PRIMARY KEY,
    host_order_id        uuid NOT NULL REFERENCES customer_order (id) ON DELETE CASCADE,
    status               varchar(20) NOT NULL,
    channel_code         varchar(40),
    deadline_at          timestamptz,
    weight_grams         integer NOT NULL DEFAULT 0,
    declared_value_cents integer NOT NULL DEFAULT 0,
    separate_cost_cents  integer NOT NULL DEFAULT 0,
    joint_cost_cents     integer NOT NULL DEFAULT 0,
    dissolve_reason      varchar(30),
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS joint_shipment_order (
    joint_shipment_id uuid NOT NULL REFERENCES joint_shipment (id) ON DELETE CASCADE,
    order_id          uuid NOT NULL REFERENCES customer_order (id) ON DELETE CASCADE,
    position          integer NOT NULL,
    active            boolean NOT NULL DEFAULT true,
    PRIMARY KEY (joint_shipment_id, order_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_joint_shipment_order_active ON joint_shipment_order (order_id) WHERE active;
CREATE INDEX IF NOT EXISTS idx_joint_shipment_status ON joint_shipment (status);
--rollback DROP TABLE IF EXISTS joint_shipment_order; DROP TABLE IF EXISTS joint_shipment;
