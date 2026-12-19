package com.nexaplatform.dropshipping.domain.enums;

/**
 * Qué clase de línea es un canal de transporte, derivado de su regla de mercancía en
 * {@code carrier_channel_rule} y no escrito a mano en otro sitio.
 *
 * <p>Es lo que el comprador y el panel leen para saber, sin conocer códigos internos, qué contrató: «línea
 * de ropa», «mercancía general» o «con batería». El nombre de la constante es el contrato con el front,
 * que lo traduce a los ocho idiomas.
 */
public enum TipoDeLinea {

    /** Solo admite ciertas partidas arancelarias (prendas, calzado, sombrerería, ropa de cama). */
    ROPA,

    /** Mercancía general sin batería: las líneas 普货. */
    GENERAL,

    /** Mercancía general que además acepta bultos con batería: las líneas 带电. */
    CON_BATERIA,

    /**
     * Combinación de dos líneas del MISMO transportista: una general para la mercancía sin batería y otra con
     * batería para la que la lleva, cada bulto con su guía (código compuesto {@code GENERAL+BATERIA}). Solo la
     * ofrece el enrutador a un carrito que mezcla las dos clases; nunca es una línea del contrato.
     */
    MIXTA,

    /** El contrato no dice nada de esta línea: no es admisible para nada. */
    DESCONOCIDA
}
