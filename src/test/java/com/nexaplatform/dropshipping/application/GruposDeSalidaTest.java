package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.GruposDeSalida;
import com.nexaplatform.dropshipping.application.service.GruposDeSalida.Bulto;
import com.nexaplatform.dropshipping.application.service.GruposDeSalida.Grupo;
import com.nexaplatform.dropshipping.domain.enums.PackServiceType;
import com.nexaplatform.dropshipping.domain.enums.SupplierPurchaseStatus;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Agrupación de los bultos de un pedido en pedidos de almacén. El almacén solo admite UN servicio por
 * pedido: un paquete a una YT, un paquete a varias YT, o varios paquetes a una YT. «Varios a varios» no
 * existe, así que la agrupación tiene que decir cuándo un conjunto de bultos lo exige.
 */
class GruposDeSalidaTest {

    private static final UUID LINEA_X = UUID.randomUUID();
    private static final UUID LINEA_Y = UUID.randomUUID();
    private static final UUID LINEA_Z = UUID.randomUUID();

    private static SupplierPurchaseEntity compra(String domestic) {
        return SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(UUID.randomUUID())
                .status(SupplierPurchaseStatus.IN_TRANSIT).domesticTracking(domestic).build();
    }

    private static Bulto bulto(int n, String yt, Object... lineaYUnidades) {
        Map<UUID, Integer> unidades = new HashMap<>();
        for (int i = 0; i < lineaYUnidades.length; i += 2) {
            unidades.put((UUID) lineaYUnidades[i], (Integer) lineaYUnidades[i + 1]);
        }
        return new Bulto(n, yt, unidades);
    }

    @Test
    void unProveedorConUnaYtEsUnReempaquetadoSinNota() {
        SupplierPurchaseEntity x = compra("SF1");

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(x), Map.of(LINEA_X, x.getId()),
                List.of(bulto(1, "YT1", LINEA_X, 2)));

        assertThat(grupos).hasSize(1);
        assertThat(GruposDeSalida.servicio(grupos.get(0))).isEqualTo(PackServiceType.REPACKAGING);
        assertThat(GruposDeSalida.nota(grupos.get(0), Map.of())).isEmpty();
    }

    @Test
    void unProveedorPartidoEnTresYtEsUnSplitConUnaNotaQueDiceQueVaEnCada() {
        SupplierPurchaseEntity x = compra("SF1");
        Map<UUID, UUID> compraDeLinea = Map.of(LINEA_X, x.getId(), LINEA_Y, x.getId());

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(x), compraDeLinea, List
                .of(bulto(1, "YT1", LINEA_X, 2, LINEA_Y, 1), bulto(2, "YT2", LINEA_Y, 3), bulto(3, "YT3", LINEA_X, 1)));

        assertThat(grupos).hasSize(1);
        Grupo g = grupos.get(0);
        assertThat(g.guias()).containsExactly("YT1", "YT2", "YT3");
        assertThat(GruposDeSalida.servicio(g)).isEqualTo(PackServiceType.SPLIT);
        // El almacén reparte según la nota: sin ella no sabe qué meter en cada guía.
        assertThat(GruposDeSalida.nota(g, Map.of(LINEA_X, "SKU-X", LINEA_Y, "SKU-Y")))
                .isEqualTo("YT1: SKU-X×2, SKU-Y×1; YT2: SKU-Y×3; YT3: SKU-X×1");
    }

    @Test
    void dosProveedoresConUnaSolaYtSeConsolidan() {
        SupplierPurchaseEntity x = compra("SF1");
        SupplierPurchaseEntity y = compra("JT2");

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(x, y), Map.of(LINEA_X, x.getId(), LINEA_Y, y.getId()),
                List.of(bulto(1, "YT1", LINEA_X, 1, LINEA_Y, 1)));

        assertThat(grupos).hasSize(1);
        assertThat(grupos.get(0).compras()).containsExactly(x, y);
        assertThat(GruposDeSalida.servicio(grupos.get(0))).isEqualTo(PackServiceType.CONSOLIDATE);
        assertThat(GruposDeSalida.nota(grupos.get(0), Map.of())).isEqualTo("Consolidar en un solo envío");
    }

    @Test
    void unProveedorPartidoEnDosYtYOtroSoloSonDosGruposIndependientes() {
        SupplierPurchaseEntity x = compra("SF1");
        SupplierPurchaseEntity y = compra("JT2");

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(x, y), Map.of(LINEA_X, x.getId(), LINEA_Y, y.getId()),
                List.of(bulto(1, "YT1", LINEA_X, 2), bulto(2, "YT2", LINEA_X, 1), bulto(3, "YT3", LINEA_Y, 4)));

        assertThat(grupos).hasSize(2);
        assertThat(grupos.get(0).numero()).isEqualTo(1);
        assertThat(grupos.get(0).guias()).containsExactly("YT1", "YT2");
        assertThat(GruposDeSalida.servicio(grupos.get(0))).isEqualTo(PackServiceType.SPLIT);
        assertThat(grupos.get(1).numero()).isEqualTo(2);
        assertThat(grupos.get(1).guias()).containsExactly("YT3");
        assertThat(GruposDeSalida.servicio(grupos.get(1))).isEqualTo(PackServiceType.REPACKAGING);
    }

    @Test
    void unBultoQueMezclaProveedoresDeUnaCompraPartidaForzaUnComponenteMixto() {
        // Lo que NO debería salir del repartidor (pedidos antiguos): X en dos YT y una de ellas lleva
        // también Y. Varios paquetes a varias YT no existe como servicio del almacén.
        SupplierPurchaseEntity x = compra("SF1");
        SupplierPurchaseEntity y = compra("JT2");

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(x, y), Map.of(LINEA_X, x.getId(), LINEA_Y, y.getId()),
                List.of(bulto(1, "YT1", LINEA_X, 2), bulto(2, "YT2", LINEA_X, 1, LINEA_Y, 1)));

        assertThat(grupos).hasSize(1);
        assertThat(grupos.get(0).mixto()).isTrue();
        assertThat(GruposDeSalida.servicio(grupos.get(0))).isNull();
    }

    @Test
    void unaCompraSinNingunBultoQuedaEnSuPropioGrupoSinGuias() {
        SupplierPurchaseEntity x = compra("SF1");
        SupplierPurchaseEntity z = compra("ZT3");

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(x, z), Map.of(LINEA_X, x.getId(), LINEA_Z, z.getId()),
                List.of(bulto(1, "YT1", LINEA_X, 1)));

        assertThat(grupos).hasSize(2);
        assertThat(grupos.get(0).compras()).containsExactly(x);
        assertThat(grupos.get(1).compras()).containsExactly(z);
        assertThat(grupos.get(1).guias()).isEmpty();
        assertThat(GruposDeSalida.servicio(grupos.get(1))).isNull();
    }

    @Test
    void unBultoCuyasLineasNoSonDeNingunaCompraVigenteSeIgnora() {
        // Compra cancelada: sus líneas ya no están en el mapa y su bulto no forma pedido de almacén.
        SupplierPurchaseEntity x = compra("SF1");

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(x), Map.of(LINEA_X, x.getId()),
                List.of(bulto(1, "YT1", LINEA_X, 1), bulto(2, "YT2", LINEA_Z, 1)));

        assertThat(grupos).hasSize(1);
        assertThat(grupos.get(0).guias()).containsExactly("YT1");
    }

    @Test
    void laNumeracionSigueElOrdenDeLosBultosAunqueLasComprasVenganEnOtroOrden() {
        SupplierPurchaseEntity x = compra("SF1");
        SupplierPurchaseEntity y = compra("JT2");

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(x, y), Map.of(LINEA_X, x.getId(), LINEA_Y, y.getId()),
                List.of(bulto(1, "YT1", LINEA_Y, 1), bulto(2, "YT2", LINEA_X, 1)));

        assertThat(grupos.get(0).compras()).containsExactly(y);
        assertThat(grupos.get(0).numero()).isEqualTo(1);
        assertThat(grupos.get(1).compras()).containsExactly(x);
    }

    @Test
    void laNotaLargaSeResumeEnUnidadesPorGuiaYNuncaSuperaElLimite() {
        SupplierPurchaseEntity x = compra("SF1");
        Map<UUID, UUID> compraDeLinea = new HashMap<>();
        Map<UUID, String> etiquetas = new HashMap<>();
        List<Bulto> bultos = new java.util.ArrayList<>();
        for (int b = 1; b <= 6; b++) {
            Object[] lineas = new Object[40];
            for (int i = 0; i < 20; i++) {
                UUID linea = UUID.randomUUID();
                compraDeLinea.put(linea, x.getId());
                etiquetas.put(linea, "SKU-MUY-LARGO-NUMERO-" + b + "-" + i);
                lineas[i * 2] = linea;
                lineas[i * 2 + 1] = 2;
            }
            bultos.add(bulto(b, "YT" + b, lineas));
        }

        Grupo g = GruposDeSalida.agrupa(List.of(x), compraDeLinea, bultos).get(0);
        String nota = GruposDeSalida.nota(g, etiquetas);

        assertThat(nota.length()).isLessThanOrEqualTo(GruposDeSalida.MAX_NOTA);
        assertThat(nota).contains("YT1: 40 uds").contains("YT6: 40 uds");
    }

    @Test
    void sinComprasNoHayGrupos() {
        assertThat(GruposDeSalida.agrupa(List.of(), Map.of(), List.of(bulto(1, "YT1", LINEA_X, 1)))).isEmpty();
    }
}
