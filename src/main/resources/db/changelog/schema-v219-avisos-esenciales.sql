--liquibase formatted sql

--changeset nexadrop:v219-indice-de-avisos-por-usuario runInTransaction:false
--comment El buzon guarda los ultimos 300 avisos de cada usuario: este indice encuentra los que sobran sin recorrer la tabla.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notification_user_created ON notification (user_id, created_at DESC, id DESC);
--rollback DROP INDEX IF EXISTS idx_notification_user_created;

--changeset nexadrop:v219-avisos-que-ya-no-se-mandan
--comment Retira del buzon los avisos de pasos intermedios del envio, que dejaron de mandarse el 22-dic-2026.
DELETE FROM notification
 WHERE event_type IN ('ORDER_TO_WAREHOUSE', 'ORDER_AT_WAREHOUSE', 'ORDER_IN_CUSTOMS', 'ORDER_IN_DESTINATION',
                      'ORDER_READY_FOR_PICKUP');
--rollback SELECT 1;
