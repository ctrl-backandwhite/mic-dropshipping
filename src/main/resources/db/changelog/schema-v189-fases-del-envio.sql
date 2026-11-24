--liquibase formatted sql

--changeset nexadrop:v189-fases-del-envio
--comment Fase del envio por bulto y por hito, incidencias de envio y registro de avisos por (bulto, fase).
--
-- QUE SE ROMPE SIN ESTO. El seguimiento solo distinguia FORWARDED / SHIPPED / DELIVERED: aduana, en reparto,
-- incidencia y devuelto eran todo «enviado», y el comprador recibia un correo por CADA hito del transportista.
--
-- Las columnas nuevas son NULABLES y sin DEFAULT: asi el ALTER no reescribe la tabla (solo toca el
-- catalogo) y un INSERT que no las nombra sigue valiendo. NULL = pedido anterior a las fases o hito sin
-- clasificar. lock_timeout hace que la migracion FALLE en 5 s en vez de congelar la tienda detras de una
-- consulta larga.
SET lock_timeout = '5s';

ALTER TABLE order_shipment ADD COLUMN IF NOT EXISTS phase VARCHAR(30);
ALTER TABLE order_tracking_event ADD COLUMN IF NOT EXISTS phase VARCHAR(30);

-- Una incidencia por (bulto, codigo): el sondeo recorre la trayectoria entera cada vez, asi que el mismo
-- hito se ve decenas de veces y solo puede abrir UNA fila. El indice unico es lo que lo garantiza aunque
-- dos replicas lo intenten a la vez.
CREATE TABLE IF NOT EXISTS shipment_incident (
    id             UUID PRIMARY KEY,
    shipment_id    UUID         NOT NULL REFERENCES order_shipment(id) ON DELETE CASCADE,
    order_id       UUID         NOT NULL,
    carrier        VARCHAR(64),
    code           VARCHAR(64)  NOT NULL,
    cause          TEXT,
    carrier_text   VARCHAR(500),
    our_fault      BOOLEAN      NOT NULL DEFAULT FALSE,
    status         VARCHAR(16)  NOT NULL DEFAULT 'OPEN',
    occurred_at    TIMESTAMPTZ,
    opened_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    resolved_at    TIMESTAMPTZ,
    resolved_by    VARCHAR(120),
    note           TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_shipment_incident_shipment_code ON shipment_incident(shipment_id, code);
CREATE INDEX IF NOT EXISTS idx_shipment_incident_status ON shipment_incident(status, opened_at DESC);
CREATE INDEX IF NOT EXISTS idx_shipment_incident_order ON shipment_incident(order_id);

-- Un aviso por (bulto, fase). Se PERSISTE (y no se recuerda en memoria) porque hay dos replicas y un
-- reinicio: la clave primaria es lo que impide el segundo aviso.
CREATE TABLE IF NOT EXISTS shipment_phase_notice (
    shipment_id UUID        NOT NULL REFERENCES order_shipment(id) ON DELETE CASCADE,
    phase       VARCHAR(30) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (shipment_id, phase)
);

--rollback DROP TABLE IF EXISTS shipment_phase_notice;
--rollback DROP TABLE IF EXISTS shipment_incident;
--rollback ALTER TABLE order_tracking_event DROP COLUMN IF EXISTS phase;
--rollback ALTER TABLE order_shipment DROP COLUMN IF EXISTS phase;
