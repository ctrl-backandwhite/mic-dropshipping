--liquibase formatted sql

--changeset nexadrop:v199-bultos-de-2-kg
--comment Cada bulto pesa 2 kg como maximo, en todos los canales: una guia por bulto.
--
-- DECISION DEL TITULAR (13-dic-2026): los pedidos se reparten en bultos de 2 kg y cada bulto lleva su guia,
-- aunque los canales reales admitan 20-30 kg. Asi la tarifa guardada (medida hasta 2 kg) cotiza siempre y
-- ninguna compra se bloquea por peso. Cada bulto paga su registro y sus 5 EUR por partida, y el checkout se
-- los cobra al comprador (el reparto es el mismo para cotizar, cobrar, declarar y emitir).
--
-- LEAST y no un 2000 fijo: un destino con tope menor (si lo hubiera) conserva el suyo.
SET lock_timeout = '10s';

UPDATE carrier_channel_limit
   SET max_weight_grams = LEAST(max_weight_grams, 2000),
       updated_at = now(),
       updated_by = 'v199'
 WHERE carrier IN ('YUNEXPRESS', 'FOURPX')
   AND max_weight_grams > 2000;
