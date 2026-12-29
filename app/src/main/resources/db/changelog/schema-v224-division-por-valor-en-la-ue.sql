--liquibase formatted sql

--changeset nexadrop:v224-limite-de-valor-por-bulto
--comment Mercancia maxima por bulto con la que se cobro el envio: la emision de guias reparte con ella. Nulo = pedido anterior.
SET LOCAL lock_timeout = '10s';
ALTER TABLE customer_order ADD COLUMN IF NOT EXISTS max_parcel_value_cents integer;
--rollback ALTER TABLE customer_order DROP COLUMN IF EXISTS max_parcel_value_cents;

--changeset nexadrop:v224-la-ue-divide-por-encima-de-150
--comment Los 27 pasan de rechazar los pedidos de mas de 150 EUR a dividirlos en paquetes por debajo del tope (decision del titular).
UPDATE country_customs_rule SET over_threshold_policy = 'SPLIT', updated_at = now()
 WHERE over_threshold_policy = 'BLOCK'
   AND country_code IN ('AT','BE','BG','CY','CZ','DE','DK','EE','ES','FI','FR','GR','HR','HU','IE','IT','LT','LU','LV','MT',
                        'NL','PL','PT','RO','SE','SI','SK');
--rollback UPDATE country_customs_rule SET over_threshold_policy = 'BLOCK', updated_at = now() WHERE over_threshold_policy = 'SPLIT';
