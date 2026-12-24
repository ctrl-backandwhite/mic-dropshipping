package com.nx036.dropshipping.messaging.application.chat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El catálogo de hechos publicables.
 *
 * <p>Lo que hay aquí dentro es lo único que el asistente puede afirmar sobre condiciones, y cada
 * frase compromete a la empresa ante un cliente. Por eso se prueba: que el contenido llegue entero,
 * que las notas para quien edita el fichero NO lleguen, y que estén las condiciones que más se
 * preguntan.
 */
class PolicyCatalogTest {

    private final PolicyCatalog catalog = new PolicyCatalog();

    @Test
    @DisplayName("Hay hechos publicados: el asistente puede responder sobre condiciones")
    void thereAreFacts() {
        assertFalse(catalog.vacio());
    }

    @Test
    @DisplayName("Están las condiciones que más se preguntan")
    void theMostAskedOnes() {
        String doneCount = catalog.done();

        // Desistimiento: el plazo legal, con su cifra exacta.
        assertTrue(doneCount.contains("catorce (14) días naturales"));
        // Aduanas: la promesa central del DDP, que es la que evita la sorpresa en la entrega.
        assertTrue(doneCount.contains("no recibe ningún cargo adicional del transportista"));
        assertTrue(doneCount.contains("150 EUR"));
        // Y lo que el asistente debe decir de sí mismo.
        assertTrue(doneCount.contains("proveedor externo de inteligencia artificial"));
        assertTrue(doneCount.contains("pueden contener errores"));
    }

    @Test
    @DisplayName("Las notas para quien edita el fichero no llegan al cliente")
    void withoutInternalNotes() {
        String doneCount = catalog.done();

        // Los comentarios son instrucciones para quien mantiene el fichero, no hechos que contar a
        // nadie: si se colaran, el asistente hablaría de «pendiente de completar» a un cliente.
        assertFalse(doneCount.contains("PENDIENTE"));
        assertFalse(doneCount.contains("<!--"));
        // Y la cabecera de instrucciones tampoco: los hechos empiezan en la primera sección.
        assertFalse(doneCount.contains("Se inyecta entero"));
    }
}
