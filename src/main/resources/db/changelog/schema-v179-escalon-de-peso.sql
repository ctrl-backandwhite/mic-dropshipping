--liquibase formatted sql

--changeset nexadrop:v179-escalon-de-peso
--comment Algunos destinos redondean el peso hacia arriba antes de tarifar, y sin saberlo se cobra de menos.
--
-- La tarifa guardada (v178) daba el precio exacto en los pesos medidos y lo interpolaba entre ellos.
-- Certificándola contra la cotización real apareció por qué eso no basta en todos los destinos:
--
--   Emiratos, canal FZZXR     100 g -> 29,30     110 a 200 g -> 36,60     210 a 300 g -> 43,90
--
-- No es una rampa, es una ESCALERA: el transportista redondea el peso hacia arriba a múltiplos de
-- 100 g y cobra el del escalón. Interpolando, un bulto de 150 g se cotizaba en 32,95 cuando el
-- carrier pasa 36,60 — 3,65 RMB de menos en cada envío, y la diferencia sale del margen.
--
-- Medido el 16-oct-2026 comparando el precio justo antes y después del redondeo: de los destinos
-- comprobados solo Emiratos escalona; España, Alemania, Suecia, Francia y Estados Unidos cotizan de
-- forma continua. Por eso es una columna por (canal, país) y no una constante: el comportamiento
-- cambia de un destino a otro, y suponerlo igual en todos fue exactamente el error anterior.
--
-- 0 = no redondea, que es el caso de la mayoría y por eso es el valor por defecto: una fila que
-- todavía no se haya medido se comporta como hasta ahora en vez de inventarse un escalón.
ALTER TABLE carrier_rate ADD COLUMN IF NOT EXISTS escalon_gramos INTEGER NOT NULL DEFAULT 0;

COMMENT ON COLUMN carrier_rate.escalon_gramos IS
    'Múltiplo al que el canal redondea el peso hacia arriba antes de tarifar. 0 = no redondea.';
