--liquibase formatted sql

--changeset nexadrop:v187-cargo-por-linea-ue-5-eur
--comment El cargo por linea de declaracion en la UE pasa de 3 a 5 EUR: lo que precobra el transportista.
--
--QUE SE ROMPE SIN ESTO. Desde el 1-nov-2026 los dos transportistas precobran 5 EUR por partida declarada
--en cada bulto a la Union: 3 del derecho fijo (Reglamento (UE) 2026/382) y 2 de la tasa de gestion de
--paquetes (Union Handling Fee), con la misma acumulacion por partida y por bulto. El checkout seguia
--cobrando los 3 de la v105, asi que 2 EUR por linea y por bulto salian del margen sin dar error.
--Decision del titular, 12-nov-2026: se cobran los 5.
--
--Solo se tocan las filas que siguen en 3,00 EUR: un importe ajustado a mano desde el panel se respeta.
--La mecanica (por partida, por bulto, solo hasta 150 EUR de valor intrinseco) no cambia: es la misma
--columna y el mismo calculo.
UPDATE country_customs_rule
   SET per_article_fee_amount = 5.00,
       updated_at = now()
 WHERE country_code IN ('AT','BE','BG','HR','CY','CZ','DK','EE','FI','FR','DE','GR','HU','IE','IT',
                        'LV','LT','LU','MT','NL','PL','PT','RO','SK','SI','ES','SE')
   AND per_article_fee_amount = 3.00
   AND per_article_fee_currency = 'EUR';
