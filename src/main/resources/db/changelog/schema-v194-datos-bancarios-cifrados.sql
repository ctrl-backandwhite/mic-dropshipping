--liquibase formatted sql

--changeset nexadrop:v194-datos-bancarios-cifrados
--comment Los datos de cobro de los afiliados se guardan cifrados (AES-256-GCM, prefijo gcm:).
--
-- QUE SE ROMPE SIN ESTO. El IBAN, el titular y el email de PayPal pasan a guardarse cifrados por el
-- CifradoEnReposoConverter, y el texto cifrado de un IBAN ronda los 92 caracteres: en VARCHAR(40) el
-- primer afiliado que guardara su cuenta recibiria un error de la base.
--
-- Pasar de VARCHAR(n) a TEXT no reescribe la tabla (son tipos binariamente compatibles), pero el ALTER
-- pide un cerrojo exclusivo: el lock_timeout evita que se quede encolado detras de una consulta larga y
-- congele la tienda. Si no consigue el cerrojo en 5 s, falla y el arranque se reintenta.
SET lock_timeout = '5s';
ALTER TABLE affiliate
    ALTER COLUMN bank_holder TYPE TEXT,
    ALTER COLUMN bank_iban TYPE TEXT,
    ALTER COLUMN paypal_email TYPE TEXT;
ALTER TABLE affiliate_payout
    ALTER COLUMN dest_holder TYPE TEXT,
    ALTER COLUMN dest_iban TYPE TEXT,
    ALTER COLUMN dest_paypal_email TYPE TEXT;
RESET lock_timeout;
