--liquibase formatted sql

--changeset nexadrop:v206-codigo-de-activacion
--comment users: intentos fallidos del codigo de activacion de 6 cifras.
--
-- POR QUE (17-dic-2026). La cuenta se activaba con un ENLACE a la web. La app pedia un codigo que el correo no
-- traia y el usuario acababa en la web. Ahora el correo trae solo un codigo de 6 cifras, en la web y en la app.
--
-- QUE HACE. activation_attempts cuenta los fallos con el codigo vigente; al 5.o deja de valer y hay que pedir otro.
-- activation_code sigue igual de ancho (64): ahora guarda el sha256 hex del codigo, nunca el codigo en claro. Las
-- filas con un testigo de enlace anterior siguen valiendo hasta que caduquen (24 h).
--
-- SIN CERROJO LARGO. ADD COLUMN con DEFAULT constante es solo metadatos desde PostgreSQL 11; aun asi lock_timeout
-- evita encolar a la tienda detras de una consulta lenta sobre users.
--
-- Idempotente: IF NOT EXISTS.
SET lock_timeout = '10s';

ALTER TABLE users ADD COLUMN IF NOT EXISTS activation_attempts INT NOT NULL DEFAULT 0;

--rollback ALTER TABLE users DROP COLUMN IF EXISTS activation_attempts;
