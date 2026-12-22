--liquibase formatted sql

--changeset nexadrop:v218-comisiones-de-la-solicitud
--comment Ata a cada solicitud de pago pendiente las comisiones que incluia.
--
-- Desde ahora una solicitud paga las comisiones que llevan su payout_id, fijadas al pedirla. Las que ya estaban
-- pendientes se crearon sin atar: sin esto, al aprobarlas no se encontraria ninguna y saldrian rechazadas.
UPDATE affiliate_commission c
   SET payout_id = p.id
  FROM affiliate_payout p
 WHERE p.affiliate_id = c.affiliate_id
   AND p.status = 'REQUESTED'
   AND c.status = 'APPROVED'
   AND c.payout_id IS NULL
   AND c.approved_at <= p.requested_at;

--rollback SELECT 1;
