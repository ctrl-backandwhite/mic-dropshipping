--liquibase formatted sql

--changeset nexadrop:v215-seguridad-de-accesos
--comment Revocaciones de testigos duraderas, intentos del codigo de baja y sitio para los secretos cifrados.
--
-- jwt_revocation: la revocacion vivia solo en Redis, que puede desalojar claves (allkeys-lru): una revocacion
-- desalojada devolvia la vida al testigo. Redis sigue siendo la via rapida y esta tabla, la que no olvida.
--
-- users.deletion_*: el codigo de baja se borraba al fallar DENTRO de la transaccion que luego se deshacia, asi que
-- admitia probar el millon de codigos. Ahora cada intento se reserva con un UPDATE condicionado.
--
-- secretos de webhook: cifrados ocupan mas que en claro.
--
-- user_session.authenticated_at: cuando se presento credencial de verdad en ese dispositivo. last_seen_at tambien lo
-- mueve la renovacion de un testigo sin dispositivo, asi que un refresco viejo robado contaba como recien entrado.
-- Nula = no reciente; las filas de antes y las que inserten replicas viejas quedan asi.
--
-- SIN CERROJO LARGO: tabla nueva, ADD COLUMN con DEFAULT constante y ensanchar un varchar son solo metadatos.
SET lock_timeout = '10s';

CREATE TABLE IF NOT EXISTS jwt_revocation (
    subject        VARCHAR(255) PRIMARY KEY,
    revoked_before BIGINT       NOT NULL
);

COMMENT ON TABLE jwt_revocation IS
    'Por sujeto (usuario o client_id): los testigos emitidos en o antes de revoked_before (epoch s) no valen.';

ALTER TABLE user_session ADD COLUMN IF NOT EXISTS authenticated_at TIMESTAMP WITH TIME ZONE;

ALTER TABLE users ADD COLUMN IF NOT EXISTS deletion_attempts INT NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN IF NOT EXISTS deletion_attempts_day INT NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN IF NOT EXISTS deletion_attempts_since TIMESTAMP WITH TIME ZONE;

ALTER TABLE webhook_subscription ALTER COLUMN secret TYPE VARCHAR(512);
ALTER TABLE partner_app ALTER COLUMN webhook_secret TYPE VARCHAR(512);

--rollback ALTER TABLE users DROP COLUMN IF EXISTS deletion_attempts_since;
--rollback ALTER TABLE users DROP COLUMN IF EXISTS deletion_attempts_day;
--rollback ALTER TABLE users DROP COLUMN IF EXISTS deletion_attempts;
--rollback DROP TABLE IF EXISTS jwt_revocation;
--rollback ALTER TABLE user_session DROP COLUMN IF EXISTS authenticated_at;
