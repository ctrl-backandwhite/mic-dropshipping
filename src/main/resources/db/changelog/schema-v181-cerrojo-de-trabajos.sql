--liquibase formatted sql

--changeset nexadrop:v181-cerrojo-de-trabajos
--comment Un trabajo programado tiene que ocurrir UNA vez, no una por réplica.
--
-- QUÉ SE ROMPÍA. Hay 22 metodos `@Scheduled` en el backend y el despliegue corre con 2 a 6
-- replicas. Los que vacian una cola estan bien —el outbox reclama filas con FOR UPDATE SKIP LOCKED
-- y la cola de correo con un UPDATE condicional, y ahi repartir trabajo es lo correcto—, pero los
-- que tienen que ocurrir una sola vez se ejecutaban N veces a la vez:
--
--   * la campaña de productos nuevos y el resumen de vistos mandan CORREO, y su guardia contra el
--     reenvio es un `exists(...)` seguido de un insert: dos replicas leen «no enviado» a la vez y
--     envian las dos;
--   * el refresco de la tarifa son 36 llamadas por destino y 52 destinos — multiplicar eso por seis
--     es gastar la cuota del transportista seis veces;
--   * la rotacion de claves JWK podia crear una clave por replica;
--   * tres servicios se «protegian» con un AtomicBoolean, que es un cerrojo POR JVM y entre pods no
--     hace absolutamente nada. Parece proteccion y no lo es, que es peor que no tener ninguna.
--
-- Esta tabla es la que usa ShedLock para que solo una replica entre. El nombre y las columnas los
-- fija la libreria, no se pueden cambiar.
--
-- `lock_until` en el futuro = alguien lo tiene cogido. Si una replica muere con el cerrojo puesto,
-- se libera solo al llegar esa hora: por eso cada trabajo declara un `lockAtMostFor` mayor que lo
-- que tarda, pero no mucho mayor.
CREATE TABLE IF NOT EXISTS shedlock (
    name       VARCHAR(64)  NOT NULL,
    lock_until TIMESTAMP    NOT NULL,
    locked_at  TIMESTAMP    NOT NULL,
    locked_by  VARCHAR(255) NOT NULL,
    CONSTRAINT pk_shedlock PRIMARY KEY (name)
);

--rollback DROP TABLE IF EXISTS shedlock;
