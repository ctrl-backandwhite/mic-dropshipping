package com.nx036.dropshipping.shipping.application;

import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Bin;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Limits;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Unit;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El reparto de un pedido en bultos de 2 kg como máximo (decisión del titular, 13-dic-2026).
 *
 * <p>Lo que fijan estas pruebas: cada bulto pesa 2 kg o menos; se usan los menos bultos posibles (cada uno
 * paga su registro); la misma partida va junta (cada partida distinta en un bulto son 5 EUR); y se respeta
 * lo que el almacén de YunExpress sabe hacer hoy: dividir UN paquete de proveedor en varias guías o juntar
 * VARIOS paquetes enteros en una, pero no mezclar un trozo de un paquete con otro paquete.
 */
class SplitIntoParcelsOf2KgTest {

    private static final Limits DOS_KG = new Limits(2000, 0, 0);

    @Test
    void five_kilos_from_one_supplier_are_three_parcels_of_2_kg_at_most() {
        List<Bin> parcels = ParcelSplitter.split(units(10, 500, "X", "A"), DOS_KG);

        assertThat(parcels).hasSize(3);
        assertThat(parcels).allMatch(b -> b.spec().weightGrams() <= 2000);
        assertThat(parcels.stream().mapToInt(b -> b.spec().weightGrams()).sum()).isEqualTo(5000);
    }

    @Test
    void same_hs_code_goes_together_to_avoid_paying_its_5_euros_twice() {
        // Entran alternadas A, B, A, B…: el reparto por peso sin más haría dos bultos con A y B cada uno
        // (4 líneas = 20 EUR); juntando cada partida son 2 líneas (10 EUR) con los mismos dos bultos.
        List<Unit> alternating = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            alternating.add(unidad(500, "X", "A"));
            alternating.add(unidad(500, "X", "B"));
        }

        List<Bin> parcels = ParcelSplitter.split(alternating, DOS_KG);

        assertThat(parcels).hasSize(2);
        assertThat(parcels).allMatch(b -> partidas(b).size() == 1);
    }

    @Test
    void a_supplier_over_2_kg_is_split_without_mixing_with_another_supplier() {
        // X pesa 3 kg: se divide en 2 kg + 1 kg SOLO con lo suyo. Y y Z caben juntos en otro bulto. El kilo
        // que sobra de X no se junta con Y aunque quepa: el almacén no sabe mezclar un trozo de un paquete
        // con otro paquete (servicio cerrado).
        List<Unit> order = new ArrayList<>(units(6, 500, "X", "A"));
        order.addAll(units(1, 600, "Y", "B"));
        order.addAll(units(1, 800, "Z", "C"));

        List<Bin> parcels = ParcelSplitter.split(order, DOS_KG);

        assertThat(parcels).hasSize(3);
        assertThat(parcels).allMatch(b -> b.spec().weightGrams() <= 2000);
        assertThat(parcels).filteredOn(b -> suppliers(b).contains("X")).allMatch(b -> suppliers(b).size() == 1);
        assertThat(parcels).anyMatch(b -> suppliers(b).equals(Set.of("Y", "Z")));
    }

    @Test
    void with_free_splitting_each_parcel_is_better_used() {
        // Cuando el almacén abra «varios paquetes → varias guías», el reparto deja de respetar el proveedor:
        // X 2,5 kg + Y 1,4 kg caben en 2 bultos en vez de 3.
        List<Unit> order = new ArrayList<>(units(5, 500, "X", "A"));
        order.addAll(units(2, 700, "Y", "B"));

        List<Bin> respecting = ParcelSplitter.split(order, DOS_KG);
        List<Bin> free = ParcelSplitter.split(order, new Limits(2000, 0, 0, false));

        assertThat(respecting).hasSize(3);
        assertThat(free).hasSize(2);
        assertThat(free).allMatch(b -> b.spec().weightGrams() <= 2000);
    }

    @Test
    void an_item_over_2_kg_travels_alone_and_the_rest_is_split_the_same() {
        List<Unit> order = new ArrayList<>(units(1, 2500, "X", "A"));
        order.addAll(units(2, 600, "X", "B"));

        List<Bin> parcels = ParcelSplitter.split(order, DOS_KG);

        assertThat(parcels).hasSize(2);
        assertThat(parcels).anyMatch(b -> b.units().size() == 1 && b.spec().weightGrams() == 2500);
        assertThat(parcels).anyMatch(b -> b.spec().weightGrams() == 1200);
    }

    @Test
    void without_supplier_or_hs_code_it_splits_as_usual() {
        // Los llamantes que no informan proveedor ni partida (unidades de siete campos) siguen con el
        // reparto de siempre por peso.
        List<Unit> order = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            order.add(new Unit(0, 900, 0, 0, 0, 0, false));
        }

        List<Bin> parcels = ParcelSplitter.split(order, DOS_KG);

        assertThat(parcels).hasSize(3);
        assertThat(parcels).allMatch(b -> b.spec().weightGrams() <= 2000);
    }

    private static List<Unit> units(int howMany, int grams, String supplier, String tariffLine) {
        List<Unit> out = new ArrayList<>();
        for (int i = 0; i < howMany; i++) {
            out.add(unidad(grams, supplier, tariffLine));
        }
        return out;
    }

    private static Unit unidad(int grams, String supplier, String tariffLine) {
        return new Unit(0, grams, 100, 0, 0, 0, false, supplier, tariffLine);
    }

    private static Set<String> partidas(Bin b) {
        return b.units().stream().map(Unit::clave).collect(Collectors.toSet());
    }

    private static Set<String> suppliers(Bin b) {
        return b.units().stream().map(Unit::group).collect(Collectors.toSet());
    }
}
