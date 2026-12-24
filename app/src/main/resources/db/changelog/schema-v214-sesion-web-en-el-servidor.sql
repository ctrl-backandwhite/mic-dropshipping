--liquibase formatted sql

--changeset nexadrop:v214-sesion-web-en-el-servidor
--comment Tabla web_session: los testigos de la web viven aqui, cifrados, y el navegador solo lleva una cookie.
--
-- POR QUE (22-dic-2026). La web guardaba el testigo de acceso y el de refresco en localStorage, donde los lee
-- cualquier script de la pagina. Con el patron Backend For Frontend (RFC 10017, 6.1) el navegador lleva un
-- identificador opaco en una cookie HttpOnly y el servidor recupera los testigos de esta tabla.
--
-- QUE GUARDA. El SHA-256 del identificador (nunca el identificador) y los dos testigos cifrados con AES-256-GCM: leer
-- la tabla, o una copia de seguridad, no permite entrar en ninguna cuenta.
--
-- Tabla nueva: no hay lecturas ni escrituras previas que puedan quedarse esperando.
SET lock_timeout = '10s';

CREATE TABLE IF NOT EXISTS web_session (
    id_hash           VARCHAR(64) PRIMARY KEY,
    user_id           UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    device_session_id UUID        NOT NULL REFERENCES user_session(id) ON DELETE CASCADE,
    access_token      TEXT        NOT NULL,
    refresh_token     TEXT        NOT NULL,
    access_issued_at  TIMESTAMPTZ NOT NULL,
    access_expires_at TIMESTAMPTZ NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL,
    last_used_at      TIMESTAMPTZ NOT NULL,
    expires_at        TIMESTAMPTZ NOT NULL,
    closed_at         TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS idx_web_session_user   ON web_session(user_id);
CREATE INDEX IF NOT EXISTS idx_web_session_device ON web_session(device_session_id);

COMMENT ON TABLE web_session IS
    'Sesiones de la web: testigos cifrados, buscados por el SHA-256 de la cookie __Host-nx_sesion.';

--rollback DROP TABLE IF EXISTS web_session;
