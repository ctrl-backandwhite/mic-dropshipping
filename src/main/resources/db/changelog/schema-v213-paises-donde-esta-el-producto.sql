--liquibase formatted sql

--changeset nexadrop:v213-paises-donde-esta-el-producto
--comment Tabla product_stock_country: paises donde esta fisicamente cada producto (solo para mostrar y filtrar).
--
-- POR QUE (20-dic-2026). El titular quiere ver y filtrar el catalogo por el pais donde esta el producto. NO cambia
-- el envio, la aduana ni el precio: todo sigue saliendo desde China. Hasta hoy no existia ningun dato asi:
-- `ship_from` es texto libre de 1688 y `country_of_origin` es el origen aduanero, que es otra cosa.
--
-- QUE HACE. Crea una tabla hija nueva (no toca `product`, asi que no hay cerrojo que temer en la tienda). Una fila
-- por (producto, pais ISO-3166 alfa-2 en mayusculas). Sin filas = el producto no declara pais y sigue saliendo en el
-- listado sin filtro. Idempotente: IF NOT EXISTS. El indice por pais va en otro changeset porque
-- CREATE INDEX CONCURRENTLY no admite transaccion.
SET lock_timeout = '10s';

CREATE TABLE IF NOT EXISTS product_stock_country (
    product_id   UUID       NOT NULL REFERENCES product(id) ON DELETE CASCADE,
    country_code VARCHAR(2) NOT NULL,
    PRIMARY KEY (product_id, country_code)
);

COMMENT ON TABLE product_stock_country IS
    'Paises donde esta fisicamente el producto. Solo para mostrar y filtrar; no afecta a envio, aduana ni precio.';

--rollback DROP TABLE IF EXISTS product_stock_country;

--changeset nexadrop:v213-paises-donde-esta-el-producto-indice splitStatements:true runInTransaction:false endDelimiter:;
-- Indice por pais para el filtro del listado y el recuento de /stock-countries. CONCURRENTLY: sin bloquear.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_product_stock_country_code
  ON product_stock_country(country_code);

--rollback DROP INDEX IF EXISTS idx_product_stock_country_code;
