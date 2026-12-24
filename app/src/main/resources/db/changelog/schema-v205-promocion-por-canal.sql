--liquibase formatted sql

--changeset nexadrop:v205-promocion-por-canal
--comment promotion.audience: a que canal va cada promocion (WEB, APP o BOTH); y los cupones con codigo dejan de ser rebajas automaticas.
--
-- POR QUE. Decision del titular (16-dic-2026): cada promocion (rebaja automatica Y cupon) se dirige a la web, a la
-- app o a ambas, desde el panel. La app se identifica con la cabecera X-Client: mobile (ClienteDeLaPeticion).
--
-- QUE HACE.
--   1. promotion.audience varchar(8) NOT NULL DEFAULT 'BOTH' con CHECK ('WEB','APP','BOTH'). DEFAULT constante: solo
--      metadatos en PostgreSQL 11+; lock_timeout evita encolar a la tienda detras de una consulta lenta. Todo lo
--      existente queda en BOTH, que es lo que hacia hasta hoy.
--   2. Arregla DATOS: una fila con codigo y kind automatico (SEASONAL/FLASH/CLEARANCE) rebajaba el catalogo SIN
--      teclear el codigo, porque el escaparate filtra por kind. Con codigo, kind pasa a COUPON.
--
-- Idempotente: ADD COLUMN IF NOT EXISTS, la restriccion se recrea y el UPDATE solo toca filas aun mal.
SET lock_timeout = '10s';

ALTER TABLE promotion ADD COLUMN IF NOT EXISTS audience VARCHAR(8) NOT NULL DEFAULT 'BOTH';

ALTER TABLE promotion DROP CONSTRAINT IF EXISTS promotion_audience_check;
ALTER TABLE promotion ADD CONSTRAINT promotion_audience_check CHECK (audience IN ('WEB', 'APP', 'BOTH'));

UPDATE promotion SET kind = 'COUPON' WHERE code IS NOT NULL AND kind IN ('SEASONAL', 'FLASH', 'CLEARANCE');

--rollback ALTER TABLE promotion DROP CONSTRAINT IF EXISTS promotion_audience_check;
--rollback ALTER TABLE promotion DROP COLUMN IF EXISTS audience;
