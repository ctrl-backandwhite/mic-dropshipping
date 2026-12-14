--liquibase formatted sql

--changeset nexadrop:v201-sin-fase-listo-para-recoger
--comment Se retira la fase LISTO_PARA_RECOGER: la daban dos nodos de la terminal de carga aerea, no el comprador.
--
-- POR QUE. YunExpress manda PICKUP_CARGO_TERMINAL («Collected at Cargo Terminal») cuando la terminal del
-- aeropuerto de destino recoge el bulto de la aerolinea. Se traducia a «listo para recoger» y el 14-dic-2026 un
-- comprador recibio «Pasate a por el con tu documento de identidad» con el paquete aun en el aeropuerto.
-- Entregamos siempre a domicilio: la fase no tiene ningun otro origen y desaparece del codigo.
--
-- QUE HACE. Los bultos y los hitos que quedaron en esa fase pasan a EN_DESTINO, que es lo que de verdad paso.
-- Sin esto el bulto seguiria congelado: la fase solo avanza por rango y la vieja (5) estaba por encima de
-- EN_DESTINO (3) y EN_REPARTO (4), asi que «en reparto» no saldria nunca.
--
-- EL AVISO YA ENVIADO cuenta como el de EN_DESTINO: el comprador ya recibio un correo en ese punto y no se le
-- manda otro encima. Si el bulto ya tenia el de EN_DESTINO, el viejo se borra sin mas.
--
-- Idempotente: sin filas con esa fase no toca nada.
SET lock_timeout = '10s';

UPDATE order_shipment SET phase = 'EN_DESTINO' WHERE phase = 'LISTO_PARA_RECOGER';

UPDATE order_tracking_event SET phase = 'EN_DESTINO' WHERE phase = 'LISTO_PARA_RECOGER';

INSERT INTO shipment_phase_notice (shipment_id, phase, created_at)
SELECT shipment_id, 'EN_DESTINO', created_at FROM shipment_phase_notice WHERE phase = 'LISTO_PARA_RECOGER'
ON CONFLICT (shipment_id, phase) DO NOTHING;

DELETE FROM shipment_phase_notice WHERE phase = 'LISTO_PARA_RECOGER';

--rollback SELECT 1;
