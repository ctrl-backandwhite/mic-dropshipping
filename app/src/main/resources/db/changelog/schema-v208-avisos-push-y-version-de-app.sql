--liquibase formatted sql

--changeset nexadrop:v208-avisos-push-y-version-de-app
--comment users: dos interruptores de push; user_device: version de la app; tabla app_release.
--
-- QUE HACE (17-dic-2026). (1) users.push_marketing / users.push_orders: los dos interruptores de la app
-- («ofertas y novedades» y «mis pedidos»). Los push de marketing ademas respetan marketing_opt_out. (2)
-- user_device.app_version_code: la version (versionCode entero) que informa la app en la cabecera
-- X-App-Version; permite avisar solo a quien tiene una version vieja. Nullable: los dispositivos ya
-- registrados no la tienen y cuentan como «version vieja». (3) app_release: ultima version y minima por
-- plataforma, editables desde el panel.
--
-- SIN CERROJO LARGO. ADD COLUMN con DEFAULT constante (o sin default) es solo metadatos en PostgreSQL 11+,
-- pero pide un cerrojo exclusivo breve: lock_timeout hace que la migracion FALLE en 10 s en vez de
-- encolarse detras de una consulta larga y congelar la tienda. NOT NULL DEFAULT true NO protege de un NULL
-- explicito: la entidad usa boolean primitivo para que nunca lo escriba. Idempotente.
SET lock_timeout = '10s';

ALTER TABLE users ADD COLUMN IF NOT EXISTS push_marketing BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE users ADD COLUMN IF NOT EXISTS push_orders BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE user_device ADD COLUMN IF NOT EXISTS app_version_code INT;

-- Los avisos dejan de pasar por el servicio de Expo y van directos a Firebase (FCM). Los testigos guardados hasta
-- hoy son de Expo (ExponentPushToken[...]) y no sirven para FCM: en Android nunca llego a funcionar ninguno. Se
-- borran; la app registrara el testigo de FCM la proxima vez que abra sesion. Es una tabla de entrega, no de
-- datos del usuario: no se pierde nada que no se vuelva a crear solo.
DELETE FROM user_device WHERE push_token LIKE 'ExponentPushToken[%' OR push_token LIKE 'ExpoPushToken[%';

CREATE TABLE IF NOT EXISTS app_release (
    platform            VARCHAR(16)  PRIMARY KEY,
    latest_version_code INT          NOT NULL,
    min_version_code    INT          NOT NULL,
    store_url           TEXT         NOT NULL,
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_by          VARCHAR(255)
);

INSERT INTO app_release (platform, latest_version_code, min_version_code, store_url, updated_by)
VALUES ('android', 8, 0, 'https://play.google.com/store/apps/details?id=com.nx036.app', 'migracion-v208')
ON CONFLICT (platform) DO NOTHING;

--rollback DROP TABLE IF EXISTS app_release;
--rollback -- los testigos de Expo borrados no se restauran: no servian para FCM.
--rollback ALTER TABLE user_device DROP COLUMN IF EXISTS app_version_code;
--rollback ALTER TABLE users DROP COLUMN IF EXISTS push_orders;
--rollback ALTER TABLE users DROP COLUMN IF EXISTS push_marketing;
