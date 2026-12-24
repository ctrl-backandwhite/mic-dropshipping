--liquibase formatted sql

--changeset nexadrop:v190-servicios-de-almacen
--comment Etiquetado y reempaquetado del almacen de YunExpress: importe global y valor propio por producto, en CNY por unidad.
--
-- Contrato: docs/precio/CONTRATO-SERVICIOS-DE-ALMACEN-2026-11-27.md
--
-- En `product` las dos columnas son NULABLES y SIN DEFAULT a proposito, y aqui nulo NO es cero: nulo
-- significa «este producto no declara valor propio, usa el global». Un DEFAULT 0 reescribiria la tabla
-- entera con la tienda abierta y ademas convertiria a todos los productos en «propio = 0», que anula
-- el global. Sin DEFAULT el ADD COLUMN es solo metadatos (instantaneo) y el lock_timeout evita que se
-- quede encolado tras una consulta larga y bloquee a todas las demas.
--
-- La tabla global SI es NOT NULL DEFAULT 0: es una sola fila, sembrada aqui, y nace a 0 para que el
-- precio de todo el catalogo sea identico al de antes del cambio.
SET lock_timeout = '5s';

ALTER TABLE product ADD COLUMN IF NOT EXISTS etiquetado_cny numeric(12,4);
ALTER TABLE product ADD COLUMN IF NOT EXISTS reempaquetado_cny numeric(12,4);

COMMENT ON COLUMN product.etiquetado_cny IS
  'Etiquetado (almacen), CNY por unidad vendida. NULO = hereda el global de warehouse_service_setting; CERO = cero propio.';
COMMENT ON COLUMN product.reempaquetado_cny IS
  'Reempaquetado (almacen), CNY por unidad vendida. NULO = hereda el global de warehouse_service_setting; CERO = cero propio.';

CREATE TABLE IF NOT EXISTS warehouse_service_setting (
    id                smallint      PRIMARY KEY DEFAULT 1,
    etiquetado_cny    numeric(12,4) NOT NULL DEFAULT 0,
    reempaquetado_cny numeric(12,4) NOT NULL DEFAULT 0,
    updated_at        timestamptz   NOT NULL DEFAULT now(),
    CONSTRAINT warehouse_service_setting_singleton CHECK (id = 1),
    CONSTRAINT warehouse_service_setting_no_negativo CHECK (etiquetado_cny >= 0 AND reempaquetado_cny >= 0)
);

COMMENT ON TABLE warehouse_service_setting IS
  'Servicios de almacen (etiquetado y reempaquetado): importe GLOBAL en CNY por unidad. Fila unica (id = 1). No viaja por el bus: cada entorno tiene el suyo.';

INSERT INTO warehouse_service_setting (id, etiquetado_cny, reempaquetado_cny)
VALUES (1, 0, 0)
ON CONFLICT (id) DO NOTHING;

--rollback DROP TABLE IF EXISTS warehouse_service_setting;
--rollback ALTER TABLE product DROP COLUMN IF EXISTS reempaquetado_cny;
--rollback ALTER TABLE product DROP COLUMN IF EXISTS etiquetado_cny;
