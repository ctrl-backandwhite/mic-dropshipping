--liquibase formatted sql

--changeset nexadrop:v207-tope-diario-de-activacion
--comment users: tope de intentos de activacion por cuenta y 24 h, que no se reinicia al pedir otro codigo.
--
-- POR QUE (17-dic-2026, revision de seguridad de la v206). Cada codigo admite 5 intentos, pero pedir otro los
-- devolvia: con reenvios sin fin desde IP distintas se podian probar 5 codigos de cada uno. Ademas, varias
-- peticiones A LA VEZ leian el contador antes de que subiera y probaban mas de 5.
--
-- QUE HACE. Dos columnas que solo toca la reserva atomica del intento (UPDATE ... WHERE contador < tope):
-- activation_attempts_day (intentos en la ventana) y activation_attempts_since (cuando empezo la ventana de 24 h).
-- No pasan por el modelo de dominio a proposito: una escritura normal del usuario no puede pisarlas.
--
-- SIN CERROJO LARGO: ADD COLUMN con DEFAULT constante (o sin default) es solo metadatos. Idempotente.
SET lock_timeout = '10s';

ALTER TABLE users ADD COLUMN IF NOT EXISTS activation_attempts_day INT NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN IF NOT EXISTS activation_attempts_since TIMESTAMP WITH TIME ZONE;

--rollback ALTER TABLE users DROP COLUMN IF EXISTS activation_attempts_since;
--rollback ALTER TABLE users DROP COLUMN IF EXISTS activation_attempts_day;
