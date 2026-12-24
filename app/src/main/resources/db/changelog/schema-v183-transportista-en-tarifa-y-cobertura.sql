--liquibase formatted sql

--changeset nexadrop:v183-carrier-en-tarifa-y-limites
--comment Las tablas de tarifa y de limites por canal no decian de que transportista era cada fila.
--
--Desde agosto de 2026 la plataforma admite mas de un transportista (FulfillmentProviderSelector), pero
--`carrier_rate` y `carrier_channel_limit` siguen identificando la fila por (canal, pais). Hoy no
--colisionan por casualidad: los canales de YunExpress son codigos largos (THPHR, FZZXR, ZBZXRPH) y los
--de 4PX son de dos caracteres (A6, QC). Nada lo impide, y si colisionaran NADIE PODRIA DISTINGUIRLOS
--mirando la fila: se pisarian en silencio y el checkout cotizaria el canal de un transportista con la
--tarifa del otro.
--
--Se anade la columna y se RECONSTRUYEN los indices unicos incluyendola. Sin reconstruir el unico, la
--columna no sirve de nada: el segundo transportista seguiria chocando al insertar su primer canal.
--
--OJO AL `DEFAULT`: solo actua cuando la columna NO se menciona. Un INSERT que la nombre con NULL falla
--igual, asi que el codigo tiene que rellenarla siempre. El default esta aqui solo para las filas que
--YA existen.
--
--Las dos operaciones son de METADATOS en Postgres 11+ (anadir columna con default constante y crear
--restriccion sobre tabla pequeña), asi que el cerrojo exclusivo se toma y se suelta en milisegundos.
--Aun asi aplicar esto con la tienda abierta encola cualquier consulta que llegue detras: ver la norma
--de ALTER TABLE.

ALTER TABLE carrier_rate
    ADD COLUMN IF NOT EXISTS carrier varchar(32) NOT NULL DEFAULT 'YUNEXPRESS';
ALTER TABLE carrier_channel_limit
    ADD COLUMN IF NOT EXISTS carrier varchar(32) NOT NULL DEFAULT 'YUNEXPRESS';

-- El unico de la tarifa pasa de (canal, pais, tramo) a (transportista, canal, pais, tramo).
ALTER TABLE carrier_rate DROP CONSTRAINT IF EXISTS carrier_rate_unico;
ALTER TABLE carrier_rate
    ADD CONSTRAINT carrier_rate_unico UNIQUE (carrier, channel_code, country_code, hasta_gramos);

-- Y el de los limites, de (canal, pais) a (transportista, canal, pais).
DROP INDEX IF EXISTS ux_carrier_channel_limit_canal_pais;
CREATE UNIQUE INDEX IF NOT EXISTS ux_carrier_channel_limit_canal_pais
    ON carrier_channel_limit (carrier, channel_code, country_code);

-- La busqueda de tarifa siempre entra por transportista + destino: el indice de lectura lo acompaña.
DROP INDEX IF EXISTS idx_carrier_rate_destino;
CREATE INDEX IF NOT EXISTS idx_carrier_rate_destino
    ON carrier_rate (carrier, country_code, channel_code);

--changeset nexadrop:v183-cobertura-por-transportista
--comment La cobertura de paises era GLOBAL y se llamaba como un transportista que no la usa.
--
--`cainiao_shipping_zone` es la fuente de verdad de a que paises se puede enviar, y tiene
--`country_code` UNIQUE: UNA fila por pais para toda la plataforma. Con dos transportistas de cobertura
--distinta eso no cabe —4PX llega a 17 destinos que YunExpress no cubre (Africa, Rusia, Kazajistan,
--Sri Lanka, Irak) y no llega a 17 que si cubre (Caribe, Turquia, Indonesia, microestados)—.
--
--Y el nombre miente dos veces: la tabla nacio de un intento de integracion con Cainiao que se retiro,
--hoy contiene la cobertura de YunExpress, y el transportista que se esta integrando ahora es 4PX. Se
--renombra a `carrier_shipping_zone`, que es lo que es.
--
--El RENAME es solo metadatos: no reescribe la tabla ni toca los datos. Postgres conserva los nombres de
--las restricciones, asi que el UNIQUE antiguo sigue llamandose `cainiao_shipping_zone_country_code_key`
--hasta que se sustituye aqui mismo. Ese nombre esta cableado en `ConstraintMessage`, que se actualiza
--en el mismo commit.
--
--El seed de la v59 y los UPDATE de cobertura de la v85/v130/v144 ya se aplicaron con el nombre viejo, y
--Liquibase no los repite. En una base nueva se ejecutan ANTES que esta migracion, en orden, asi que
--encuentran el nombre que esperaban.

ALTER TABLE cainiao_shipping_zone RENAME TO carrier_shipping_zone;

ALTER TABLE carrier_shipping_zone
    ADD COLUMN IF NOT EXISTS carrier varchar(32) NOT NULL DEFAULT 'YUNEXPRESS';

ALTER TABLE carrier_shipping_zone DROP CONSTRAINT IF EXISTS cainiao_shipping_zone_country_code_key;
ALTER TABLE carrier_shipping_zone
    ADD CONSTRAINT carrier_shipping_zone_unico UNIQUE (carrier, country_code);

CREATE INDEX IF NOT EXISTS idx_carrier_shipping_zone_habilitados
    ON carrier_shipping_zone (carrier, enabled);

--changeset nexadrop:v183-origen-del-hito-sin-default
--comment El origen del hito de seguimiento tenia por defecto el nombre de un transportista.
--
--`order_tracking_event.source` nacio con `DEFAULT 'CAINIAO'` en la v59, asi que los hitos de YunExpress
--se guardan con origen CAINIAO si quien escribe no lo pone. Con un segundo transportista de verdad ese
--valor por defecto deja de ser un nombre heredado y pasa a ser UNA MENTIRA sobre el origen del dato:
--imposible depurar despues por que un pedido avanzo cuando avanzo.
--
--Se quita el default y quien escribe lo pone siempre (FulfillmentService usa ya el `nombre()` del
--transportista). La columna sigue siendo NOT NULL: un INSERT que no la mencione falla en vez de mentir,
--que es justo lo que se quiere.
--
--Las filas historicas NO se tocan: decian CAINIAO cuando en realidad eran de YunExpress, pero
--reescribir el pasado para que parezca coherente es peor que dejarlo con su rastro. Si alguien investiga
--un pedido viejo, el valor raro es la pista de que esto existio.

ALTER TABLE order_tracking_event ALTER COLUMN source DROP DEFAULT;
