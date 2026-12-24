package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.fulfillment.application.service.DispatchGroups;
import com.nx036.dropshipping.fulfillment.application.service.DispatchGroups.Group;
import com.nx036.dropshipping.fulfillment.application.service.DispatchGroups.Parcel;
import com.nx036.dropshipping.fulfillment.domain.enums.PackServiceType;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Bin;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Limits;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Unit;
import com.nx036.dropshipping.shipping.application.service.SplitByClass;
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
class MixedDispatchGroupsTest {

    private static final Limits LIMITS = new Limits(2000, 0, 0).withDivisor(8000);
    private static final String A = "proveedor-A";
    private static final String B = "proveedor-B";

    private static final UUID BAG_LINE_A = UUID.randomUUID();
    private static final UUID WATCH_LINE_A = UUID.randomUUID();
    private static final UUID BAG_LINE_B = UUID.randomUUID();

    private static SupplierPurchaseEntity compra() {
        return SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(UUID.randomUUID())
                .status(SupplierPurchaseStatus.IN_TRANSIT).domesticTracking("SF1").build();
    }

    private static Unit bag(int linea, String supplier) {
        return new Unit(linea, 350, 3000, 280, 200, 110, false, supplier, "42|bolso");
    }

    private static Unit reloj(int linea, String supplier) {
        return new Unit(linea, 60, 1500, 120, 100, 80, true, supplier, "91|reloj");
    }

    /** Los bultos del reparto por clase, como los ve el agrupador: guía y unidades por línea. */
    private static List<Parcel> parcelsOf(List<Bin> bins, UUID[] lineas) {
        java.util.ArrayList<Parcel> out = new java.util.ArrayList<>();
        for (int i = 0; i < bins.size(); i++) {
            Map<UUID, Integer> unidades = new HashMap<>();
            for (Unit u : bins.get(i).units()) {
                unidades.merge(lineas[u.lineIndex()], 1, Integer::sum);
            }
            out.add(new Parcel(i + 1, "YT" + (i + 1), unidades));
        }
        return out;
    }

    @Test
    void oneSupplierWithBagsAndWatchesIsSplitIntoTwoWaybillsNotMixed() {
        // Un paquete de entrada (el proveedor A lleva bolsos y relojes) que sale en DOS guías, una por clase: es
        // exactamente el «un paquete → varias guías» que el almacén sabe hacer.
        List<Unit> unidades = List.of(bag(0, A), bag(0, A), reloj(1, A), reloj(1, A));
        List<Bin> parcels = SplitByClass.reparte(unidades, LIMITS, LIMITS);
        SupplierPurchaseEntity purchaseA = compra();
        Map<UUID, UUID> linePurchase = Map.of(BAG_LINE_A, purchaseA.getId(), WATCH_LINE_A, purchaseA.getId());

        List<Group> groups = DispatchGroups.agrupa(List.of(purchaseA), linePurchase,
                parcelsOf(parcels, new UUID[]{BAG_LINE_A, WATCH_LINE_A}));

        assertThat(parcels).hasSize(2);
        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).mixed()).isFalse();
        assertThat(DispatchGroups.service(groups.get(0))).isEqualTo(PackServiceType.SPLIT);
    }

    @Test
    void twoIndependentSuppliersPerClassAreTwoCleanRepacks() {
        // El proveedor A solo vende los bolsos y el B solo los relojes: cada bulto es un paquete, cada uno su guía.
        List<Unit> unidades = List.of(bag(0, A), reloj(1, B));
        List<Bin> parcels = SplitByClass.reparte(unidades, LIMITS, LIMITS);
        SupplierPurchaseEntity purchaseA = compra();
        SupplierPurchaseEntity purchaseB = compra();
        Map<UUID, UUID> linePurchase = Map.of(BAG_LINE_A, purchaseA.getId(), WATCH_LINE_A, purchaseB.getId());

        List<Group> groups = DispatchGroups.agrupa(List.of(purchaseA, purchaseB), linePurchase,
                parcelsOf(parcels, new UUID[]{BAG_LINE_A, WATCH_LINE_A}));

        assertThat(groups).hasSize(2);
        assertThat(groups).noneMatch(Group::mixed);
        assertThat(groups).allMatch(g -> DispatchGroups.service(g) == PackServiceType.REPACKAGING);
    }

    /**
     * LIMITACIÓN CONOCIDA, documentada y no arreglada a ciegas (19-dic-2026): un proveedor que cruza las dos clases
     * (A: bolso + reloj) más otro proveedor con solo mercancía general (B: bolso). El reparto por clase junta los dos
     * bolsos en el bulto general y deja el reloj de A en el de batería: dos paquetes de entrada (A, B) y dos guías,
     * ligados por A. Es «varios → varios» y el almacén no lo hace: el grupo sale {@code mixto} y sin servicio.
     * Antes del plan dividido este carrito ni siquiera tenía canal. Decisión pendiente del titular.
     */
    @Test
    void aSupplierSpanningBothClassesWithAGeneralGoodsOneStaysMixed() {
        List<Unit> unidades = List.of(bag(0, A), reloj(1, A), bag(2, B));
        List<Bin> parcels = SplitByClass.reparte(unidades, LIMITS, LIMITS);
        SupplierPurchaseEntity purchaseA = compra();
        SupplierPurchaseEntity purchaseB = compra();
        Map<UUID, UUID> linePurchase = Map.of(BAG_LINE_A, purchaseA.getId(), WATCH_LINE_A, purchaseA.getId(),
                BAG_LINE_B, purchaseB.getId());

        List<Group> groups = DispatchGroups.agrupa(List.of(purchaseA, purchaseB), linePurchase,
                parcelsOf(parcels, new UUID[]{BAG_LINE_A, WATCH_LINE_A, BAG_LINE_B}));

        assertThat(parcels).hasSize(2);
        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).mixed()).isTrue();
        assertThat(DispatchGroups.service(groups.get(0))).isNull();
    }
}
