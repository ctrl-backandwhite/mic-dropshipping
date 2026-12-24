package com.nx036.dropshipping.shipping.application.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Reproduce un carrito real que dio un resultado sospechoso en pantalla: con el paquete ya partido
 * en dos y sitio de sobra en el segundo, el catálogo seguía anunciando 3 EUR de arancel por cada
 * producto que se añadiera.
 *
 * <p>Aquí se mira solo el repartidor: si con una unidad más siguen siendo dos bultos, el problema no
 * está en el reparto y hay que buscarlo en quien calcula el derecho.
 */
class RealCartParcelsTest {

    private static final int LIMIT_GRAMS = 2000;

    private static List<ParcelSplitter.Unit> units(int... weights) {
        List<ParcelSplitter.Unit> list = new ArrayList<>();
        for (int i = 0; i < weights.length; i++) {
            list.add(new ParcelSplitter.Unit(i, weights[i], 1000, 0, 0, 0, false));
        }
        return list;
    }

    private static int parcels(int... weights) {
        return ParcelSplitter.split(units(weights), new ParcelSplitter.Limits(LIMIT_GRAMS, 0, 0)).size();
    }

    @Test
    @DisplayName("El carrito de 2.560 g viaja en dos bultos, con hueco de sobra en el segundo")
    void currentCart() {
        // 400 + 1000 + 260 + 300 x3 = 2.560 g
        assertEquals(2, parcels(400, 1000, 260, 300, 300, 300));
    }

    @Test
    @DisplayName("Una unidad más de 300 g cabe en el bulto que ya está abierto: siguen siendo dos")
    void oneMoreStillFits() {
        assertEquals(2, parcels(400, 1000, 260, 300, 300, 300, 300));
    }

    @Test
    @DisplayName("Hasta 4.000 g no hace falta un tercer bulto")
    void theThirdParcelArrivesWhenExceedingDouble() {
        assertEquals(2, parcels(1000, 1000, 1000, 1000));
        assertEquals(3, parcels(1000, 1000, 1000, 1000, 300));
    }
}
