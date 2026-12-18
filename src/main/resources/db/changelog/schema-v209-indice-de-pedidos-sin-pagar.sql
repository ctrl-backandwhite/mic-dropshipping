--liquibase formatted sql

--changeset nexadrop:v209-indice-de-pedidos-sin-pagar
--comment customer_order: indice parcial sobre created_at de los pedidos sin pagar (caducidad de 24 h).
--
-- QUE HACE (18-dic-2026). La caducidad de pedidos sin pagar busca, cada 15 min, los PENDING / AWAITING_PAYMENT
-- creados antes de un instante (los mas antiguos primero). Sin indice recorria la tabla de pedidos entera en
-- cada pasada. El indice es PARCIAL: solo contiene los pedidos sin pagar, que son una fraccion minima y
-- se vacian solos al pagarse o cancelarse, asi que no pesa ni frena las escrituras del resto.
--
-- SIN CERROJO LARGO. CREATE INDEX (sin CONCURRENTLY: Liquibase corre cada changeset en una transaccion y
-- CONCURRENTLY no puede) toma un cerrojo que bloquea las ESCRITURAS de la tabla mientras se construye. El
-- indice es parcial y la fraccion de pedidos sin pagar es pequena, asi que se construye en milisegundos;
-- lock_timeout hace que la migracion FALLE en 10 s en vez de encolarse detras de una consulta larga y
-- congelar la tienda. Idempotente (IF NOT EXISTS).
SET lock_timeout = '10s';

CREATE INDEX IF NOT EXISTS idx_customer_order_sin_pagar_created_at
    ON customer_order (created_at)
    WHERE status IN ('PENDING', 'AWAITING_PAYMENT');
