package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.service.ValorDeclaradoDelPedido.Bulto;
import com.nexaplatform.dropshipping.application.service.ValorDeclaradoDelPedido.Cobrados;
import com.nexaplatform.dropshipping.application.service.ValorDeclaradoDelPedido.Entrada;
import com.nexaplatform.dropshipping.application.service.ValorDeclaradoDelPedido.Unidad;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El valor declarado es lo que paga el comprador SIN su propio impuesto (art. 78 de la Directiva del IVA):
 * mercancía neta + porte cobrado + derechos cobrados. Si se declara menos, YunExpress liquida el IVA de la UE
 * (y el 33,5 % de México) sobre menos de lo que se cobró, y la diferencia la pone el comercio.
 */
class ValorDeclaradoDelPedidoTest {

    private static Unidad u(int peso, int valor, String clave) {
        return new Unidad(peso, valor, clave);
    }

    private static Entrada entrada(List<List<Unidad>> bultos, List<Integer> tarifas, int descuento, int porte,
            int arancel, boolean conAnadidos) {
        return new Entrada(bultos, tarifas, descuento, porte, arancel, conAnadidos);
    }

    private static long totalDeclarado(List<Bulto> bultos) {
        return bultos.stream().mapToLong(Bulto::valorCents).sum();
    }

    @Test
    void pedidoDeLasBotas_declaraMercanciaMasPorteMasDerechos() {
        // NX-1796735158-7081: 795 + 1599 (porte) + 543 (derechos) = 2937. Se declaraban 795 y YunExpress
        // cobró el 21 % de 7,95 $ en vez del 21 % de 29,37 $.
        List<Bulto> r = ValorDeclaradoDelPedido
                .reparte(entrada(List.of(List.of(u(900, 795, "A"))), null, 0, 1599, 543, true));

        assertThat(r).hasSize(1);
        assertThat(r.get(0).valorCents()).isEqualTo(2937);
        assertThat(r.get(0).lineas().get(0).unitarioCents()).isEqualTo(2937);
    }

    /**
     * El ejemplo del titular (19-dic-2026): 3 camisetas de 15 € con 5 € de arancel dentro de cada una, 4 € de
     * porte, España. La bolsa (15 €) cubre el arancel real (5 €) y los 10 € que sobran vuelven como
     * «descuento por tu compra», sumados al descuento del pedido. Lo declarado es lo que paga el comprador sin
     * IVA: 45 − 10 + 4 = 39, y su 21 % (8,19) es el IVA cobrado.
     */
    @Test
    void conElDescuentoPorLaCompraSeDeclaraLoQuePagaElCompradorSinIva() {
        List<Bulto> r = ValorDeclaradoDelPedido.reparte(entrada(
                List.of(List.of(u(200, 1500, "A"), u(200, 1500, "A"), u(200, 1500, "A"))), null, 1000, 400, 0, true));

        assertThat(totalDeclarado(r)).isEqualTo(3900);
        assertThat(r.get(0).de("A").unitarioCents()).isEqualTo(1300);
    }

    @Test
    void paisSinPrepagoDeclaraSoloLaMercanciaNetaDeDescuento() {
        List<Bulto> r = ValorDeclaradoDelPedido
                .reparte(entrada(List.of(List.of(u(500, 1000, "A"), u(500, 500, "B"))), null, 150, 1599, 543, false));

        // 1500 − 150 de descuento; ni porte ni derechos.
        assertThat(totalDeclarado(r)).isEqualTo(1350);
    }

    @Test
    void elDescuentoSeReparteEntreUnidadesPorSuValor() {
        List<Bulto> r = ValorDeclaradoDelPedido
                .reparte(entrada(List.of(List.of(u(500, 1000, "A"), u(500, 500, "B"))), null, 150, 0, 0, true));

        assertThat(r.get(0).de("A").totalCents()).isEqualTo(900);
        assertThat(r.get(0).de("B").totalCents()).isEqualTo(450);
    }

    @Test
    void cadaPartidaLlevaSusDerechosEnSuPropiaLinea() {
        // Dos partidas en el mismo bulto, 10 € de derechos: 5 € cada una, en SU línea. Si se repartieran
        // por mercancía, la línea barata declararía de menos respecto a lo que la aduana le liquida.
        List<Bulto> r = ValorDeclaradoDelPedido
                .reparte(entrada(List.of(List.of(u(500, 1000, "A"), u(500, 200, "B"))), null, 0, 0, 1000, true));

        assertThat(r.get(0).de("A").totalCents()).isEqualTo(1500);
        assertThat(r.get(0).de("B").totalCents()).isEqualTo(700);
    }

    @Test
    void losDerechosSeReparten_aPartesIgualesEntreTodasLasPartidasDeTodosLosBultos() {
        List<Bulto> r = ValorDeclaradoDelPedido
                .reparte(entrada(List.of(List.of(u(500, 1000, "A")), List.of(u(500, 1000, "A"), u(500, 1000, "B"))),
                        null, 0, 0, 1000, true));

        // Tres partidas (A en el bulto 1, A y B en el 2): 1000 / 3 = 333,33 → 334 + 333 + 333.
        assertThat(r.get(0).de("A").totalCents()).isEqualTo(1334);
        assertThat(r.get(1).de("A").totalCents()).isEqualTo(1333);
        assertThat(r.get(1).de("B").totalCents()).isEqualTo(1333);
    }

    @Test
    void elPorteSeReparteEntreBultosEnProporcionASuTarifa() {
        List<Bulto> r = ValorDeclaradoDelPedido.reparte(entrada(
                List.of(List.of(u(2000, 1000, "A")), List.of(u(100, 1000, "A"))), List.of(300, 100), 0, 800, 0, true));

        // El bulto de 2 kg paga 3 veces la tarifa del pequeño: 600 y 200, no 400 y 400.
        assertThat(r.get(0).valorCents()).isEqualTo(1600);
        assertThat(r.get(1).valorCents()).isEqualTo(1200);
    }

    @Test
    void sinTarifaElPorteSeRepartePorPeso() {
        List<Bulto> r = ValorDeclaradoDelPedido.reparte(
                entrada(List.of(List.of(u(1500, 1000, "A")), List.of(u(500, 1000, "A"))), null, 0, 800, 0, true));

        assertThat(r.get(0).valorCents()).isEqualTo(1600);
        assertThat(r.get(1).valorCents()).isEqualTo(1200);
    }

    @Test
    void dentroDelBulto_elPorteSigueALaMercanciaDeCadaLinea() {
        List<Bulto> r = ValorDeclaradoDelPedido
                .reparte(entrada(List.of(List.of(u(500, 3000, "A"), u(500, 1000, "B"))), null, 0, 400, 0, true));

        assertThat(r.get(0).de("A").totalCents()).isEqualTo(3300);
        assertThat(r.get(0).de("B").totalCents()).isEqualTo(1100);
    }

    @Test
    void elUnitarioSeRedondeaHaciaArribaYNuncaSeDeclaraMenosDeLoCobrado() {
        // 3 unidades que suman 10,00 $: 3,33 $ declararía 9,99 $ y se cobraría IVA de menos.
        List<Bulto> r = ValorDeclaradoDelPedido.reparte(
                entrada(List.of(List.of(u(100, 333, "A"), u(100, 333, "A"), u(100, 334, "A"))), null, 0, 0, 0, true));

        assertThat(r.get(0).lineas().get(0).unitarioCents()).isEqualTo(334);
        assertThat(r.get(0).valorCents()).isEqualTo(1002);
    }

    @Test
    void sumaDeclaradaCubreLaBaseYElExcesoNoPasaDelRedondeo() {
        List<List<Unidad>> bultos = List.of(List.of(u(700, 1233, "A"), u(700, 1233, "A"), u(600, 877, "B")),
                List.of(u(1100, 2999, "C"), u(900, 15, "B"), u(100, 15, "B")), List.of(u(50, 1, "D")));
        int mercancia = 1233 * 2 + 877 + 2999 + 15 + 15 + 1;
        int descuento = 333;
        int porte = 2142 - 543;
        int arancel = 543;
        int base = mercancia - descuento + porte + arancel;

        List<Bulto> r = ValorDeclaradoDelPedido
                .reparte(entrada(bultos, List.of(500, 700, 150), descuento, porte, arancel, true));

        long declarado = totalDeclarado(r);
        long lineas = r.stream().mapToLong(b -> b.lineas().size()).sum();
        assertThat(declarado).isGreaterThanOrEqualTo(base);
        // Cada línea puede subir, como mucho, (cantidad − 1) céntimos al redondear su unitario.
        assertThat(declarado - base).isLessThanOrEqualTo(lineas * 2);
    }

    @Test
    void descuentoMayorQueLaMercanciaNoDejaImportesNegativos() {
        List<Bulto> r = ValorDeclaradoDelPedido
                .reparte(entrada(List.of(List.of(u(500, 100, "A"))), null, 5000, 0, 0, true));

        assertThat(r.get(0).valorCents()).isZero();
    }

    @Test
    void sinBultosNoHayNadaQueDeclarar() {
        assertThat(ValorDeclaradoDelPedido.reparte(entrada(List.of(), null, 0, 100, 100, true))).isEmpty();
    }

    @Test
    void pedidoViejoSinColumnas_arancelEsElMenorEntreDerechosYEnvioYElPorteElResto() {
        Cobrados c = ValorDeclaradoDelPedido.cobrados(null, null, 2142, 543);
        assertThat(c.arancelCents()).isEqualTo(543);
        assertThat(c.porteCents()).isEqualTo(1599);

        // Derechos mayores que el envío cobrado (la subvención se llevó el resto): no pueden pasarse.
        Cobrados topado = ValorDeclaradoDelPedido.cobrados(null, null, 300, 543);
        assertThat(topado.arancelCents()).isEqualTo(300);
        assertThat(topado.porteCents()).isZero();
    }

    @Test
    void pedidoNuevoUsaLasColumnas() {
        Cobrados c = ValorDeclaradoDelPedido.cobrados(1000, 200, 1200, 543);
        assertThat(c.porteCents()).isEqualTo(1000);
        assertThat(c.arancelCents()).isEqualTo(200);
    }

    // ── Unidades netas (19-dic-2026): lo que miden los topes y la franquicia ───────────────────────────────

    private static com.nexaplatform.dropshipping.application.service.ParcelSplitter.Unit unidad(int linea, int valor) {
        return new com.nexaplatform.dropshipping.application.service.ParcelSplitter.Unit(linea, 100, valor, 0, 0, 0,
                false);
    }

    @org.junit.jupiter.api.Test
    void lasUnidadesNetasRepartenElDescuentoYSuSumaEsLaMercanciaMenosElDescuento() {
        var netas = ValorDeclaradoDelPedido
                .unidadesNetas(java.util.List.of(unidad(0, 1000), unidad(0, 1000), unidad(1, 1000)), 500);

        assertThat(netas).extracting(u -> u.valueCents()).containsExactly(833, 833, 834);
        assertThat(netas.stream().mapToInt(u -> u.valueCents()).sum()).isEqualTo(3000 - 500);
        // Lo demás de la unidad no cambia: es la misma unidad con otro valor.
        assertThat(netas).extracting(u -> u.lineIndex()).containsExactly(0, 0, 1);
    }

    @org.junit.jupiter.api.Test
    void unDescuentoMayorQueLaMercanciaDejaLasUnidadesACeroSinNegativos() {
        var netas = ValorDeclaradoDelPedido.unidadesNetas(java.util.List.of(unidad(0, 400), unidad(0, 600)), 5_000);

        assertThat(netas).extracting(u -> u.valueCents()).containsExactly(0, 0);
    }

    @org.junit.jupiter.api.Test
    void sinDescuentoLasUnidadesQuedanIgual() {
        var unidades = java.util.List.of(unidad(0, 1000), unidad(1, 250));

        assertThat(ValorDeclaradoDelPedido.unidadesNetas(unidades, 0)).isEqualTo(unidades);
        assertThat(ValorDeclaradoDelPedido.unidadesNetas(unidades, -10)).isEqualTo(unidades);
    }

    @org.junit.jupiter.api.Test
    void elRestoMayorEsElMismoQueEnLaDeclaracionParaQueLoCobradoYLoDeclaradoCuadren() {
        // Tres unidades distintas con un descuento que deja restos: el neto de cada una tiene que ser el mismo que el
        // que luego declara la guía, o el tope se medirá sobre una cifra y se declarará otra.
        var unidades = java.util.List.of(unidad(0, 1001), unidad(1, 777), unidad(2, 333));
        var netas = ValorDeclaradoDelPedido.unidadesNetas(unidades, 501);

        var bultos = java.util.List.of(java.util.List.of(new ValorDeclaradoDelPedido.Unidad(100, 1001, "A"),
                new ValorDeclaradoDelPedido.Unidad(100, 777, "B"), new ValorDeclaradoDelPedido.Unidad(100, 333, "C")));
        var declarado = ValorDeclaradoDelPedido
                .reparte(new ValorDeclaradoDelPedido.Entrada(bultos, null, 501, 0, 0, false)).get(0);

        assertThat(netas.get(0).valueCents()).isEqualTo((int) declarado.de("A").totalCents());
        assertThat(netas.get(1).valueCents()).isEqualTo((int) declarado.de("B").totalCents());
        assertThat(netas.get(2).valueCents()).isEqualTo((int) declarado.de("C").totalCents());
    }
}
