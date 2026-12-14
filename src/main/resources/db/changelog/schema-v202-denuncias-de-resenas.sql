--liquibase formatted sql

--changeset nexadrop:v202-denuncias-de-resenas
--comment Tabla review_report: un usuario denuncia una reseña (contenido generado por usuarios, exigido por Google Play).
--
-- POR QUE. La politica de contenido generado por usuarios de Google Play exige poder DENUNCIAR lo que publican
-- otros usuarios. La reseña se identifica por su fila de product_review (hay UNA fila por idioma, y es el id que
-- la API publica ya entrega en ReviewItemDtoOut.id).
--
-- QUE HACE. Crea la tabla, solo nueva: no toca ninguna existente, asi que no hay cerrojo que temer. Unica por
-- (review_id, user_id): repetir la denuncia no duplica. Los estados y motivos se guardan por NOMBRE.
--
-- Idempotente: IF NOT EXISTS.
SET lock_timeout = '10s';

CREATE TABLE IF NOT EXISTS review_report (
    id           UUID PRIMARY KEY,
    review_id    UUID NOT NULL REFERENCES product_review(id) ON DELETE CASCADE,
    user_id      UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    reason       VARCHAR(20) NOT NULL,
    comment      VARCHAR(500),
    status       VARCHAR(12) NOT NULL DEFAULT 'OPEN',
    created_at   TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    resolved_at  TIMESTAMP WITH TIME ZONE,
    resolved_by  VARCHAR(120),
    note         VARCHAR(500),
    CONSTRAINT uq_review_report_review_user UNIQUE (review_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_review_report_status ON review_report (status, created_at DESC);

--rollback DROP TABLE IF EXISTS review_report;
