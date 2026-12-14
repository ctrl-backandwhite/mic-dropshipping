--liquibase formatted sql

--changeset nexadrop:v203-categorias-ocultas-en-la-app
--comment category.oculta_en_app: categorias que la app movil no ensena (politicas de Google Play); la web no cambia.
--
-- POR QUE. Las politicas de Google Play no admiten ensenar en la app ciertas categorias (lenceria erotica, juguetes
-- con forma de arma, cuchillos plegables). DECISION DEL TITULAR, 14-dic-2026: se ocultan SOLO en la app movil; la
-- web sigue exactamente igual. La app se identifica con la cabecera X-Client: mobile y el servicio
-- CategoriasOcultasEnLaApp aplica la regla en un unico sitio.
--
-- QUE HACE.
--   1. Columna oculta_en_app boolean NOT NULL DEFAULT false (DEFAULT constante: solo metadatos en PostgreSQL 11+;
--      lock_timeout evita encolar a la tienda detras de una consulta lenta).
--   2. La marca a true por SLUG (iguales en PRE y PRO) en cuatro categorias Y EN TODAS SUS DESCENDIENTES
--      (category.parent_id, recursivo):
--        moda-int-04   性感内衣套装   conjuntos de lenceria erotica
--        moda-int-14   性感内衣       lenceria erotica
--        bebe-rc-06    玩具枪         pistolas de juguete
--        ind-fer-07    折叠刀         cuchillos plegables
--
-- Un slug que no exista en un entorno no marca nada (no falla). Idempotente: ADD COLUMN IF NOT EXISTS y el UPDATE
-- solo toca filas que aun estan a false. No toca product: el filtro se aplica al leer.
SET lock_timeout = '10s';

ALTER TABLE category ADD COLUMN IF NOT EXISTS oculta_en_app BOOLEAN NOT NULL DEFAULT FALSE;

WITH RECURSIVE arbol AS (
    SELECT id FROM category WHERE slug IN ('moda-int-04', 'moda-int-14', 'bebe-rc-06', 'ind-fer-07')
    UNION
    SELECT c.id FROM category c JOIN arbol a ON c.parent_id = a.id
)
UPDATE category SET oculta_en_app = TRUE WHERE id IN (SELECT id FROM arbol) AND oculta_en_app = FALSE;

--rollback ALTER TABLE category DROP COLUMN IF EXISTS oculta_en_app;
