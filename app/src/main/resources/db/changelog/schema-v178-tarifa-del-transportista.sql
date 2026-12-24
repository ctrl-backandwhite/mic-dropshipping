--liquibase formatted sql

--changeset nexadrop:v178-tarifa-del-transportista
--comment La tarifa de YunExpress se guarda y se refresca sola, para no preguntarla en cada cotización.
--
-- Hasta ahora cada cotización del checkout llamaba a `price-trial`. Funciona y es exacto, pero ata el
-- escaparate a la latencia y a la disponibilidad del transportista, y hace inviable enseñar el porte
-- en un listado: serían tantas llamadas como productos.
--
-- Lo que lo hace posible es que la tarifa es UNA RECTA. Medido el 16-oct-2026 contra España con 21
-- pesos entre 10 g y 20 kg, el importe responde exacto a:
--
--     flete = registro + precio_por_kg x max(peso_facturable, minimo)
--
--   FZZXR    18 + 69/kg            THPHR  18 + 74/kg          THZXR  18 + 99/kg
--   ZBZXRPH  23 + 110/kg, min 0,1  DHZXRPH  62 + 115/kg, min 0,1
--
-- De ahí que esta tabla NO guarde precios por peso sino los tres parámetros de la recta: con ellos se
-- calcula cualquier peso sin error, y son ~260 filas (52 destinos x 5 canales) que caben en memoria.
-- Guardar una fila por tramo de peso sería más grande, menos exacto y se desfasaría igual.
--
-- TRAMOS: la recta se quiebra en algunos canales —THZXR a los 2 kg, y DHZXRPH a los 5 kg, donde su
-- registro sube de 62 a 75—. Por eso la clave lleva `hasta_kg` y no solo (canal, país). En la
-- práctica casi todo cae en el primero, porque el contrato limita el bulto a 2 kg, pero modelarlo
-- ahora cuesta una columna y no modelarlo costaría cobrar de menos el día que suba el tope.
--
-- `updated_at` hace aquí de «cuándo se midió», y no es decoración: con él se sabe si el cron dejó de
-- correr. Una tarifa vieja no se distingue de una buena mirando el importe.
CREATE TABLE IF NOT EXISTS carrier_rate (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    channel_code     VARCHAR(32)   NOT NULL,
    country_code     VARCHAR(2)    NOT NULL,
    -- Techo del tramo en gramos. El tramo va desde donde acaba el anterior hasta aquí.
    hasta_gramos     INTEGER       NOT NULL,
    -- Los tres parámetros de la recta. En RMB, que es como tarifa el transportista; la conversión a
    -- la divisa del comprador la sigue haciendo currencyRateService al cotizar.
    registro_rmb     NUMERIC(10,2) NOT NULL,
    precio_rmb_kg    NUMERIC(10,2) NOT NULL,
    -- Peso mínimo facturable del canal. 0 = no tiene.
    min_gramos       INTEGER       NOT NULL DEFAULT 0,
    -- El nombre y el plazo del canal viajan con la tarifa porque el checkout los ENSEÑA junto al
    -- precio. Sin ellos habría que seguir llamando al transportista solo para rotular la opción, que
    -- es justo la llamada que esta tabla viene a quitar.
    nombre_canal     VARCHAR(160),
    dias_min         INTEGER       NOT NULL DEFAULT 0,
    dias_max         INTEGER       NOT NULL DEFAULT 0,
    -- Con qué desvío encajó la recta en los puntos medidos. Un desvío que crece avisa de que el
    -- transportista dejó de tarifar linealmente y esta tabla ya no lo representa.
    desvio_rmb       NUMERIC(10,2) NOT NULL DEFAULT 0,
    activo           BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by       VARCHAR(120),
    updated_by       VARCHAR(120),
    CONSTRAINT carrier_rate_unico UNIQUE (channel_code, country_code, hasta_gramos)
);

CREATE INDEX IF NOT EXISTS idx_carrier_rate_destino ON carrier_rate (country_code, channel_code);

COMMENT ON TABLE carrier_rate IS
    'Tarifa del transportista como recta (registro + precio/kg), refrescada por cron. Ver v178.';
