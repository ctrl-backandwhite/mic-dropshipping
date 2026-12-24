--liquibase formatted sql

--changeset nexadrop:v192-numero-de-casa
--comment Numero de casa como campo propio de la direccion (direccion de pedido y direccion guardada del usuario).
--
-- Dos ADD COLUMN nulos y sin valor por defecto: instantaneos. lock_timeout evita que el ALTER se encole
-- detras de una consulta larga y congele la tienda; si no obtiene el cerrojo en 5 s, falla y se reintenta.
SET lock_timeout = '5s';

ALTER TABLE address ADD COLUMN IF NOT EXISTS house_number varchar(50);
ALTER TABLE user_address ADD COLUMN IF NOT EXISTS house_number varchar(50);
ALTER TABLE user_address ADD COLUMN IF NOT EXISTS email varchar(100);
