--liquibase formatted sql

--changeset nexadrop:v196-slug-sin-identificador-de-origen
--comment La direccion del producto y su titulo para buscadores dejan de llevar al proveedor.
--
-- QUE SE ROMPE SIN ESTO. Todas las direcciones acababan en el identificador de la oferta de origen:
-- /catalog/product-857520402373 es detail.1688.com/offer/857520402373. Cualquiera llegaba al coste.
-- El codigo ya no las crea asi; esto cambia las que habia. El sufijo es al azar, no un resumen del
-- identificador: con doce cifras un resumen corto se deshace probando.
--
-- La equivalencia se guarda en respaldo_slug_20261210: hace falta para deshacerlo y para saber que
-- productos estan ya publicados en Instagram, que se apuntan por la direccion antigua.
SET lock_timeout = '10s';

CREATE TABLE respaldo_slug_20261210 AS
SELECT id AS product_id, external_id, slug AS slug_antiguo FROM product;

UPDATE product p
   SET slug = t.base || '-' || substr(replace(gen_random_uuid()::text, '-', ''), 1, 8)
  FROM (SELECT q.id,
               coalesce(nullif(btrim(left(regexp_replace(
                   translate(lower(coalesce(
                       (SELECT x.title FROM product_translation x
                         WHERE x.product_id = q.id AND x.language = 'es' AND x.title !~ '[一-鿿]'),
                       (SELECT x.title FROM product_translation x
                         WHERE x.product_id = q.id AND x.language = 'en' AND x.title !~ '[一-鿿]'),
                       '')), 'áàâäãåéèêëíìîïóòôöõúùûüñç', 'aaaaaaeeeeiiiiooooouuuunc'),
                   '[^a-z0-9]+', '-', 'g'), 90), '-'), ''), 'product') AS base
          FROM product q) t
 WHERE t.id = p.id
   AND p.external_id <> ''
   AND position(lower(p.external_id) IN lower(p.slug)) > 0;

-- La cesta guarda su propia copia de la direccion.
UPDATE cart_item c SET slug = p.slug FROM product p WHERE p.id = c.product_id AND c.slug <> p.slug;
UPDATE saved_cart_item c SET slug = p.slug FROM product p WHERE p.id = c.product_id AND c.slug <> p.slug;

-- El nombre de la fabrica, fuera del titulo para buscadores.
UPDATE product_translation t
   SET meta_title = left(t.meta_title, length(t.meta_title) - length(' | ' || btrim(p.brand)))
  FROM product p
 WHERE p.id = t.product_id AND btrim(coalesce(p.brand, '')) <> ''
   AND right(t.meta_title, length(' | ' || btrim(p.brand))) = ' | ' || btrim(p.brand);

--rollback UPDATE product p SET slug = r.slug_antiguo FROM respaldo_slug_20261210 r WHERE r.product_id = p.id;
--rollback DROP TABLE IF EXISTS respaldo_slug_20261210;
