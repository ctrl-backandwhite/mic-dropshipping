--liquibase formatted sql

--changeset nexadrop:v225-peso-facturable-maximo-por-destino
--comment Hasta que peso facturable (real o volumetrico) hay tarifa en el destino. 2000 = se parte por volumen a partir de 2 kg, como antes.
SET LOCAL lock_timeout = '10s';
ALTER TABLE carrier_shipping_zone ADD COLUMN IF NOT EXISTS max_billable_grams integer NOT NULL DEFAULT 2000;
--rollback ALTER TABLE carrier_shipping_zone DROP COLUMN IF EXISTS max_billable_grams;
