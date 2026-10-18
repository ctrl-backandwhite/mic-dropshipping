--liquibase formatted sql

--changeset nexadrop:v180-cuando-se-midio
--comment «Cuándo se midió» no es lo mismo que «cuándo cambió», y usar updated_at mentía.
--
-- La tabla de tarifas se refrescaba cada tres horas y aun así `updated_at` se quedaba en la fecha de
-- hacía dos días. No es que el cron fallara —sus registros enseñan las pasadas de las 18:10, 21:10,
-- 00:10 y 03:10, todas con cero destinos fallados— sino que `@LastModifiedDate` solo corre cuando
-- hay un UPDATE de verdad, y Hibernate no lo emite si ningún campo ha cambiado. Una tarifa que se
-- vuelve a medir y sale IGUAL conservaba la fecha vieja.
--
-- Consecuencia: el aviso del panel daba por caducadas miles de filas que estaban recién medidas, y
-- mirando la tabla no había forma de saber si el refresco seguía vivo — justo lo que esa fecha
-- existía para contar.
--
-- Por eso una columna propia que el sincronizador escribe SIEMPRE, cambie o no el precio. De paso
-- hace que la fila quede sucia y el UPDATE se emita, que es lo que mantiene la marca al día.
--
-- Se siembra con updated_at para no dar por viejo de golpe todo lo ya medido.
ALTER TABLE carrier_rate ADD COLUMN IF NOT EXISTS medido_en TIMESTAMPTZ;

UPDATE carrier_rate SET medido_en = updated_at WHERE medido_en IS NULL;

COMMENT ON COLUMN carrier_rate.medido_en IS
    'Cuándo se midió esta tarifa, cambiara o no el precio. Distinto de updated_at. Ver v180.';
