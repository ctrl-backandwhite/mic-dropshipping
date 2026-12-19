package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.GruposDeSalida;
import com.nexaplatform.dropshipping.application.service.GruposDeSalida.Bulto;
import com.nexaplatform.dropshipping.application.service.GruposDeSalida.Grupo;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Bin;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Limits;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Unit;
import com.nexaplatform.dropshipping.application.service.RepartoPorClase;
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
 * Los pedidos de almacén de un pedido DIVIDIDO por clase (bolsos por una línea, relojes con pila por otra).
 *
 * <p>El almacén solo hace «un paquete → varias guías» o «varios paquetes → una guía», nunca «varios → varios». Que el
 * reparto por clase no meta al pedido en un grupo {@code mixto} depende de cuántos proveedores (paquetes de entrada)
 * haya detrás: con UN proveedor es un {@code SPLIT} limpio; con dos que se cruzan entre las clases, no.
 */
class GruposDeSalidaMixtoTest {

    private static final Limits LIMITES = new Limits(2000, 0, 0).conDivisor(8000);
    private static final String A = "proveedor-A";
    private static final String B = "proveedor-B";

    private static final UUID LINEA_BOLSO_A = UUID.randomUUID();
    private static final UUID LINEA_RELOJ_A = UUID.randomUUID();
    private static final UUID LINEA_BOLSO_B = UUID.randomUUID();

    private static SupplierPurchaseEntity compra() {
        return SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(UUID.randomUUID())
                .status(SupplierPurchaseStatus.IN_TRANSIT).domesticTracking("SF1").build();
    }

    private static Unit bolso(int linea, String proveedor) {
        return new Unit(linea, 350, 3000, 280, 200, 110, false, proveedor, "42|bolso");
    }

    private static Unit reloj(int linea, String proveedor) {
        return new Unit(linea, 60, 1500, 120, 100, 80, true, proveedor, "91|reloj");
    }

    /** Los bultos del reparto por clase, como los ve el agrupador: guía y unidades por línea. */
    private static List<Bulto> bultosDe(List<Bin> bins, UUID[] lineas) {
        java.util.ArrayList<Bulto> out = new java.util.ArrayList<>();
        for (int i = 0; i < bins.size(); i++) {
            Map<UUID, Integer> unidades = new HashMap<>();
            for (Unit u : bins.get(i).units()) {
                unidades.merge(lineas[u.lineIndex()], 1, Integer::sum);
            }
            out.add(new Bulto(i + 1, "YT" + (i + 1), unidades));
        }
        return out;
    }

    @Test
    void unMismoProveedorConBolsosYRelojesNoQuedaMixtoSinoDivididoEnDosGuias() {
        // Un paquete de entrada (el proveedor A lleva bolsos y relojes) que sale en DOS guías, una por clase: es
        // exactamente el «un paquete → varias guías» que el almacén sabe hacer.
        List<Unit> unidades = List.of(bolso(0, A), bolso(0, A), reloj(1, A), reloj(1, A));
        List<Bin> bultos = RepartoPorClase.reparte(unidades, LIMITES, LIMITES);
        SupplierPurchaseEntity compraA = compra();
        Map<UUID, UUID> compraDeLinea = Map.of(LINEA_BOLSO_A, compraA.getId(), LINEA_RELOJ_A, compraA.getId());

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(compraA), compraDeLinea,
                bultosDe(bultos, new UUID[]{LINEA_BOLSO_A, LINEA_RELOJ_A}));

        assertThat(bultos).hasSize(2);
        assertThat(grupos).hasSize(1);
        assertThat(grupos.get(0).mixto()).isFalse();
        assertThat(GruposDeSalida.servicio(grupos.get(0))).isEqualTo(PackServiceType.SPLIT);
    }

    @Test
    void dosProveedoresIndependientesPorClaseSonDosReempaquetadosLimpios() {
        // El proveedor A solo vende los bolsos y el B solo los relojes: cada bulto es un paquete, cada uno su guía.
        List<Unit> unidades = List.of(bolso(0, A), reloj(1, B));
        List<Bin> bultos = RepartoPorClase.reparte(unidades, LIMITES, LIMITES);
        SupplierPurchaseEntity compraA = compra();
        SupplierPurchaseEntity compraB = compra();
        Map<UUID, UUID> compraDeLinea = Map.of(LINEA_BOLSO_A, compraA.getId(), LINEA_RELOJ_A, compraB.getId());

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(compraA, compraB), compraDeLinea,
                bultosDe(bultos, new UUID[]{LINEA_BOLSO_A, LINEA_RELOJ_A}));

        assertThat(grupos).hasSize(2);
        assertThat(grupos).noneMatch(Grupo::mixto);
        assertThat(grupos).allMatch(g -> GruposDeSalida.servicio(g) == PackServiceType.REPACKAGING);
    }

    /**
     * LIMITACIÓN CONOCIDA, documentada y no arreglada a ciegas (19-dic-2026): un proveedor que cruza las dos clases
     * (A: bolso + reloj) más otro proveedor con solo mercancía general (B: bolso). El reparto por clase junta los dos
     * bolsos en el bulto general y deja el reloj de A en el de batería: dos paquetes de entrada (A, B) y dos guías,
     * ligados por A. Es «varios → varios» y el almacén no lo hace: el grupo sale {@code mixto} y sin servicio.
     * Antes del plan dividido este carrito ni siquiera tenía canal. Decisión pendiente del titular.
     */
    @Test
    void unProveedorQueCruzaLasDosClasesConOtroDeMercanciaGeneralSiQuedaMixto() {
        List<Unit> unidades = List.of(bolso(0, A), reloj(1, A), bolso(2, B));
        List<Bin> bultos = RepartoPorClase.reparte(unidades, LIMITES, LIMITES);
        SupplierPurchaseEntity compraA = compra();
        SupplierPurchaseEntity compraB = compra();
        Map<UUID, UUID> compraDeLinea = Map.of(LINEA_BOLSO_A, compraA.getId(), LINEA_RELOJ_A, compraA.getId(),
                LINEA_BOLSO_B, compraB.getId());

        List<Grupo> grupos = GruposDeSalida.agrupa(List.of(compraA, compraB), compraDeLinea,
                bultosDe(bultos, new UUID[]{LINEA_BOLSO_A, LINEA_RELOJ_A, LINEA_BOLSO_B}));

        assertThat(bultos).hasSize(2);
        assertThat(grupos).hasSize(1);
        assertThat(grupos.get(0).mixto()).isTrue();
        assertThat(GruposDeSalida.servicio(grupos.get(0))).isNull();
    }
}
