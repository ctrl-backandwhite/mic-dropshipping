--liquibase formatted sql

--changeset nexadrop:v195-estado-del-almacen
--comment El estado que el almacen de Yunfulfillment da de cada orden de consolidacion, consultado por cron.
--
-- QUE SE ROMPE SIN ESTO. El seguimiento automatico del almacen guarda en cada orden registrada lo que el
-- OMS responde (estado, bultos llegados, reempaquetado, salida, incidencia, tarifa) y desde cuando falla la
-- consulta. Sin estas columnas el cron revienta al leer/escribir la entidad y el panel vuelve a depender de
-- botones manuales para saber si el paquete llego o salio.
--
-- Todas las columnas son anulables y sin DEFAULT: en Postgres eso es solo un cambio de catalogo, sin
-- reescribir la tabla. Aun asi el ALTER pide un cerrojo exclusivo; el lock_timeout evita que se quede
-- encolado detras de una consulta larga y congele la tienda. Si no lo consigue en 5 s falla y el arranque
-- se reintenta. warehouse_status guarda el NOMBRE del enum EstadoDelAlmacen.
SET lock_timeout = '5s';
ALTER TABLE yunfulfillment_pack_order
    ADD COLUMN IF NOT EXISTS warehouse_status VARCHAR(30),
    ADD COLUMN IF NOT EXISTS arrived_count INT,
    ADD COLUMN IF NOT EXISTS expected_count INT,
    ADD COLUMN IF NOT EXISTS packed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS outbound_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS exception_info TEXT,
    ADD COLUMN IF NOT EXISTS warehouse_fee_cny_cents BIGINT,
    ADD COLUMN IF NOT EXISTS checked_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS check_error TEXT,
    ADD COLUMN IF NOT EXISTS check_failing_since TIMESTAMPTZ;
RESET lock_timeout;
