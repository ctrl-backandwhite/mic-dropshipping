--liquibase formatted sql

--changeset nexadrop:v198-subsidio-de-arancel-en-euros
--comment El subsidio de arancel de cada producto pasa de yuanes a euros fijos, con tope de 5 EUR.
--
-- POR QUE. El cargo que cubre es fijo y en euros: 5 EUR por partida y bulto en la UE (v187,
-- country_customs_rule). Guardado en yuanes (duty_user_cny, v158), lo que cubria de esos 5 EUR cambiaba
-- con el tipo de cambio: los 37 CNY generales eran 5,14 EUR el 13-dic-2026 y otro dia no llegaban.
--
-- QUE SE GUARDA. Lo que hoy pasa de 5 EUR queda en 5,00 (decision del titular, 13-dic-2026): cubrir mas
-- que el cargo no abarata nada y se queda como ganancia. Lo que es menor se convierte al tipo del dia
-- como valor provisional; el titular lo ajusta a mano desde el panel.
--
-- EXPANDIR Y DESPUES CONTRAER. duty_user_cny NO se borra aqui: durante el despliegue las replicas viejas
-- siguen leyendola, y renombrarla las tumbaria. Se retira en una version posterior, cuando ya no la lea
-- nadie.
SET lock_timeout = '10s';

ALTER TABLE product ADD COLUMN IF NOT EXISTS duty_user_eur numeric(12, 2) NOT NULL DEFAULT 0;

-- El tipo sale de currency_rate (rate_vs_usd: unidades de la moneda por dolar). Sin fila, el del 13-dic.
UPDATE product p
   SET duty_user_eur = least(5.00, round(p.duty_user_cny * t.eur_por_cny, 2))
  FROM (SELECT coalesce((SELECT rate_vs_usd FROM currency_rate WHERE code = 'EUR' AND rate_vs_usd > 0)
                        / (SELECT rate_vs_usd FROM currency_rate WHERE code = 'CNY' AND rate_vs_usd > 0),
                        1 / 7.2044) AS eur_por_cny) t
 WHERE p.duty_user_cny > 0;
