package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.ParcelSplitter;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Bin;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Limits;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Unit;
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
class RepartoEnBultosDe2KgTest {

    private static final Limits DOS_KG = new Limits(2000, 0, 0);

    @Test
    void cinco_kilos_de_un_mismo_proveedor_son_tres_bultos_de_2_kg_como_maximo() {
        List<Bin> bultos = ParcelSplitter.split(unidades(10, 500, "X", "A"), DOS_KG);

        assertThat(bultos).hasSize(3);
        assertThat(bultos).allMatch(b -> b.spec().weightGrams() <= 2000);
        assertThat(bultos.stream().mapToInt(b -> b.spec().weightGrams()).sum()).isEqualTo(5000);
    }

    @Test
    void la_misma_partida_va_junta_para_no_pagar_dos_veces_sus_5_euros() {
        // Entran alternadas A, B, A, B…: el reparto por peso sin más haría dos bultos con A y B cada uno
        // (4 líneas = 20 EUR); juntando cada partida son 2 líneas (10 EUR) con los mismos dos bultos.
        List<Unit> alternadas = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            alternadas.add(unidad(500, "X", "A"));
            alternadas.add(unidad(500, "X", "B"));
        }

        List<Bin> bultos = ParcelSplitter.split(alternadas, DOS_KG);

        assertThat(bultos).hasSize(2);
        assertThat(bultos).allMatch(b -> partidas(b).size() == 1);
    }

    @Test
    void un_proveedor_de_mas_de_2_kg_se_divide_sin_mezclarse_con_otro_proveedor() {
        // X pesa 3 kg: se divide en 2 kg + 1 kg SOLO con lo suyo. Y y Z caben juntos en otro bulto. El kilo
        // que sobra de X no se junta con Y aunque quepa: el almacén no sabe mezclar un trozo de un paquete
        // con otro paquete (servicio cerrado).
        List<Unit> pedido = new ArrayList<>(unidades(6, 500, "X", "A"));
        pedido.addAll(unidades(1, 600, "Y", "B"));
        pedido.addAll(unidades(1, 800, "Z", "C"));

        List<Bin> bultos = ParcelSplitter.split(pedido, DOS_KG);

        assertThat(bultos).hasSize(3);
        assertThat(bultos).allMatch(b -> b.spec().weightGrams() <= 2000);
        assertThat(bultos).filteredOn(b -> proveedores(b).contains("X")).allMatch(b -> proveedores(b).size() == 1);
        assertThat(bultos).anyMatch(b -> proveedores(b).equals(Set.of("Y", "Z")));
    }

    @Test
    void con_el_reparto_libre_se_aprovecha_mejor_cada_bulto() {
        // Cuando el almacén abra «varios paquetes → varias guías», el reparto deja de respetar el proveedor:
        // X 2,5 kg + Y 1,4 kg caben en 2 bultos en vez de 3.
        List<Unit> pedido = new ArrayList<>(unidades(5, 500, "X", "A"));
        pedido.addAll(unidades(2, 700, "Y", "B"));

        List<Bin> respetando = ParcelSplitter.split(pedido, DOS_KG);
        List<Bin> libre = ParcelSplitter.split(pedido, new Limits(2000, 0, 0, false));

        assertThat(respetando).hasSize(3);
        assertThat(libre).hasSize(2);
        assertThat(libre).allMatch(b -> b.spec().weightGrams() <= 2000);
    }

    @Test
    void un_articulo_de_mas_de_2_kg_viaja_solo_y_el_resto_se_reparte_igual() {
        List<Unit> pedido = new ArrayList<>(unidades(1, 2500, "X", "A"));
        pedido.addAll(unidades(2, 600, "X", "B"));

        List<Bin> bultos = ParcelSplitter.split(pedido, DOS_KG);

        assertThat(bultos).hasSize(2);
        assertThat(bultos).anyMatch(b -> b.units().size() == 1 && b.spec().weightGrams() == 2500);
        assertThat(bultos).anyMatch(b -> b.spec().weightGrams() == 1200);
    }

    @Test
    void sin_proveedor_ni_partida_se_reparte_como_siempre() {
        // Los llamantes que no informan proveedor ni partida (unidades de siete campos) siguen con el
        // reparto de siempre por peso.
        List<Unit> pedido = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            pedido.add(new Unit(0, 900, 0, 0, 0, 0, false));
        }

        List<Bin> bultos = ParcelSplitter.split(pedido, DOS_KG);

        assertThat(bultos).hasSize(3);
        assertThat(bultos).allMatch(b -> b.spec().weightGrams() <= 2000);
    }

    private static List<Unit> unidades(int cuantas, int gramos, String proveedor, String partida) {
        List<Unit> out = new ArrayList<>();
        for (int i = 0; i < cuantas; i++) {
            out.add(unidad(gramos, proveedor, partida));
        }
        return out;
    }

    private static Unit unidad(int gramos, String proveedor, String partida) {
        return new Unit(0, gramos, 100, 0, 0, 0, false, proveedor, partida);
    }

    private static Set<String> partidas(Bin b) {
        return b.units().stream().map(Unit::clave).collect(Collectors.toSet());
    }

    private static Set<String> proveedores(Bin b) {
        return b.units().stream().map(Unit::grupo).collect(Collectors.toSet());
    }
}
