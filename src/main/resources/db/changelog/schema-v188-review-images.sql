--liquibase formatted sql

--changeset nexadrop:v188-review-images
--comment Fotos que adjunta el comprador a su resena (tabla nueva, no bloquea nada).
--
--QUE SE ROMPE SIN ESTO. No hay donde guardar las fotos de una resena de comprador.
--
--`hidden` es la moderacion: el administrador quita una foto de la ficha sin borrar la fila ni el objeto del
--almacen (el objeto lo nombra el hash del contenido y puede compartirlo otra fila). `position` fija el orden
--en que el comprador las subio.
--
--ON DELETE CASCADE: borrar la resena, o el producto (que ya borra sus resenas), se lleva sus fotos. Va sin
--indice unico adrede: lo unico que se consulta es «las fotos de esta resena».
CREATE TABLE IF NOT EXISTS product_review_image (
    id          UUID PRIMARY KEY,
    review_id   UUID         NOT NULL REFERENCES product_review(id) ON DELETE CASCADE,
    cdn_url     VARCHAR(1000) NOT NULL,
    width       INT          NOT NULL DEFAULT 0,
    height      INT          NOT NULL DEFAULT 0,
    position    INT          NOT NULL DEFAULT 0,
    hidden      BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    created_by  VARCHAR(120),
    updated_by  VARCHAR(120)
);

CREATE INDEX IF NOT EXISTS idx_review_image_review ON product_review_image(review_id, position);

--rollback DROP TABLE IF EXISTS product_review_image;
