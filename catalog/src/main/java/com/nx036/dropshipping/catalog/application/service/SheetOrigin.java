package com.nx036.dropshipping.catalog.application.service;

/**
 * Por qué camino llega una ficha al importador, que decide cuánto manda lo que trae.
 *
 * <p>El importador es el mismo para la carga masiva y para el bus, pero NO significan lo mismo. En una
 * carga manual un campo ausente quiere decir «este fichero no habla de eso» y se conserva lo que había
 * —una reimportación parcial no puede llevarse la partida arancelaria—. Por el bus la ficha es el
 * estado completo de preproducción: un campo vacío es un campo VACÍO, y conservar el valor viejo deja
 * a producción distinta de la ficha verificada sin que nada lo delate.
 */
public enum SheetOrigin {

    /** Carga masiva (JSON, NDJSON, alta manual): lo ausente no se toca, y el perfil de la categoría rellena huecos. */
    CARGA_MANUAL,

    /**
     * Bus, mensaje de una versión anterior a la 4 (aún pueden quedar en el tema, que retiene 30 días).
     * Lo ausente tampoco se toca, porque esas fichas podían omitir campos; pero un dato aduanero
     * explícito —incluida una batería {@code NONE}— nunca se sustituye por el del perfil.
     */
    BUS_ANTERIOR,

    /** Bus, versión 4 o posterior: la ficha manda entera, lo vacío vacía y no se rellena con perfiles. */
    BUS;

    /** Versión del evento desde la que la ficha del bus es el estado completo. */
    public static final int FULL_SHEET_VERSION = 4;

    public static SheetOrigin fromBus(int eventVersion) {
        return eventVersion >= FULL_SHEET_VERSION ? BUS : BUS_ANTERIOR;
    }

    public boolean esBus() {
        return this != CARGA_MANUAL;
    }

    /** ¿Lo recibido sustituye al valor de destino aunque llegue vacío? */
    public boolean receivedPrevails() {
        return this == BUS;
    }
}
