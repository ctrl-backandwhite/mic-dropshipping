--liquibase formatted sql

--changeset nexadrop:v182-ein-de-la-sociedad runOnChange:true
--comment El EIN ya existe: 61-2397623. Sustituye al marcador que dejo la v167.
--
--El IRS asigno el EIN 61-2397623 a NX036 LLC el 15-10-2026. La v167 dejo escrito que no podia
--resolverlo porque el numero todavia no habia llegado; esto lo cierra.
--
--QUE SE VEIA MIENTRAS TANTO. Los documentos legales los sirve la BASE, no el fichero compilado del
--front —ese solo es el respaldo cuando el backend no responde—, asi que produccion estaba enseñando
--literalmente «con EIN PENDIENTE-EIN» en sus Terminos y en su Politica de privacidad, en las paginas
--publicas y en la API. Comprobado el 21-10-2026: 18 documentos afectados en produccion.
--
--Preproduccion ya estaba corregida, pero a mano y sin migracion, y por eso produccion se quedo atras.
--Esta sustitucion es idempotente y vale para los dos: donde ya esta el numero, no encuentra nada que
--cambiar.
--
--Se hace por sustitucion de texto, como la v167, para no reescribir los documentos: lo que cambia es
--un identificador, no lo que se promete. Y `runOnChange` por el mismo motivo que alli — si el dato
--cambiara, se edita este fichero en vez de acumular una migracion por correccion.
UPDATE legal_document
SET body = replace(body::text, 'PENDIENTE-EIN', '61-2397623')::jsonb,
    updated_at = now(),
    updated_by = 'v182-ein-de-la-sociedad'
WHERE body::text LIKE '%PENDIENTE-EIN%';

--rollback UPDATE legal_document SET body = replace(body::text, '61-2397623', 'PENDIENTE-EIN')::jsonb WHERE body::text LIKE '%61-2397623%';
