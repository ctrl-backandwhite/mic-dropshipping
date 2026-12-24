--liquibase formatted sql

--changeset nexadrop:v204-codigo-de-recuperacion
--comment password_reset_token: codigo numerico de 6 cifras (hash + intentos) ademas del enlace.
--
-- POR QUE. La app movil no abre el enlace del correo de «olvide mi contrasena»: el usuario teclea un codigo de 6
-- cifras que llega en el MISMO correo, junto al enlace de siempre.
--
-- QUE HACE. Dos columnas nuevas en la misma fila del token: code_hash (sha256 hex, nunca el codigo en claro; NULL en
-- los tokens anteriores, que solo valen por enlace) y code_attempts (intentos fallidos; al 5.o la fila se consume).
--
-- SIN CERROJO LARGO. ADD COLUMN con DEFAULT constante es solo metadatos desde PostgreSQL 11, y la tabla es
-- pequena y de escritura rara; aun asi lock_timeout evita encolar a la tienda detras de una consulta lenta.
--
-- Idempotente: IF NOT EXISTS.
SET lock_timeout = '10s';

ALTER TABLE password_reset_token ADD COLUMN IF NOT EXISTS code_hash VARCHAR(128);
ALTER TABLE password_reset_token ADD COLUMN IF NOT EXISTS code_attempts INT NOT NULL DEFAULT 0;

--rollback ALTER TABLE password_reset_token DROP COLUMN IF EXISTS code_attempts;
--rollback ALTER TABLE password_reset_token DROP COLUMN IF EXISTS code_hash;
