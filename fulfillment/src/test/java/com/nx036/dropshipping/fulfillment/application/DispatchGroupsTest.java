package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.fulfillment.application.service.DispatchGroups;
import com.nx036.dropshipping.fulfillment.application.service.DispatchGroups.Group;
import com.nx036.dropshipping.fulfillment.application.service.DispatchGroups.Parcel;
import com.nx036.dropshipping.fulfillment.domain.enums.PackServiceType;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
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
class DispatchGroupsTest {

    private static final UUID LINE_X = UUID.randomUUID();
    private static final UUID LINE_Y = UUID.randomUUID();
    private static final UUID LINE_Z = UUID.randomUUID();

    private static SupplierPurchaseEntity purchase(String domestic) {
        return SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(UUID.randomUUID())
                .status(SupplierPurchaseStatus.IN_TRANSIT).domesticTracking(domestic).build();
    }

    private static Parcel parcel(int n, String yt, Object... lineAndUnits) {
        Map<UUID, Integer> units = new HashMap<>();
        for (int i = 0; i < lineAndUnits.length; i += 2) {
            units.put((UUID) lineAndUnits[i], (Integer) lineAndUnits[i + 1]);
        }
        return new Parcel(n, yt, units);
    }

    @Test
    void aSupplierWithOneYtIsARepackWithoutNote() {
        SupplierPurchaseEntity x = purchase("SF1");

        List<Group> groups = DispatchGroups.group(List.of(x), Map.of(LINE_X, x.getId()),
                List.of(parcel(1, "YT1", LINE_X, 2)));

        assertThat(groups).hasSize(1);
        assertThat(DispatchGroups.service(groups.get(0))).isEqualTo(PackServiceType.REPACKAGING);
        assertThat(DispatchGroups.note(groups.get(0), Map.of())).isEmpty();
    }

    @Test
    void aSupplierSplitInThreeYtIsASplitWithANoteOfWhatGoesInEach() {
        SupplierPurchaseEntity x = purchase("SF1");
        Map<UUID, UUID> linePurchase = Map.of(LINE_X, x.getId(), LINE_Y, x.getId());

        List<Group> groups = DispatchGroups.group(List.of(x), linePurchase, List
                .of(parcel(1, "YT1", LINE_X, 2, LINE_Y, 1), parcel(2, "YT2", LINE_Y, 3), parcel(3, "YT3", LINE_X, 1)));

        assertThat(groups).hasSize(1);
        Group g = groups.get(0);
        assertThat(g.waybills()).containsExactly("YT1", "YT2", "YT3");
        assertThat(DispatchGroups.service(g)).isEqualTo(PackServiceType.SPLIT);
        // El almacén reparte según la nota: sin ella no sabe qué meter en cada guía.
        assertThat(DispatchGroups.note(g, Map.of(LINE_X, "SKU-X", LINE_Y, "SKU-Y")))
                .isEqualTo("YT1: SKU-X×2, SKU-Y×1; YT2: SKU-Y×3; YT3: SKU-X×1");
    }

    @Test
    void twoSuppliersWithASingleYtAreConsolidated() {
        SupplierPurchaseEntity x = purchase("SF1");
        SupplierPurchaseEntity y = purchase("JT2");

        List<Group> groups = DispatchGroups.group(List.of(x, y), Map.of(LINE_X, x.getId(), LINE_Y, y.getId()),
                List.of(parcel(1, "YT1", LINE_X, 1, LINE_Y, 1)));

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).purchases()).containsExactly(x, y);
        assertThat(DispatchGroups.service(groups.get(0))).isEqualTo(PackServiceType.CONSOLIDATE);
        assertThat(DispatchGroups.note(groups.get(0), Map.of())).isEqualTo("Consolidar en un solo envío");
    }

    @Test
    void aSupplierSplitInTwoYtAndAnotherAloneAreTwoIndependentGroups() {
        SupplierPurchaseEntity x = purchase("SF1");
        SupplierPurchaseEntity y = purchase("JT2");

        List<Group> groups = DispatchGroups.group(List.of(x, y), Map.of(LINE_X, x.getId(), LINE_Y, y.getId()),
                List.of(parcel(1, "YT1", LINE_X, 2), parcel(2, "YT2", LINE_X, 1), parcel(3, "YT3", LINE_Y, 4)));

        assertThat(groups).hasSize(2);
        assertThat(groups.get(0).number()).isEqualTo(1);
        assertThat(groups.get(0).waybills()).containsExactly("YT1", "YT2");
        assertThat(DispatchGroups.service(groups.get(0))).isEqualTo(PackServiceType.SPLIT);
        assertThat(groups.get(1).number()).isEqualTo(2);
        assertThat(groups.get(1).waybills()).containsExactly("YT3");
        assertThat(DispatchGroups.service(groups.get(1))).isEqualTo(PackServiceType.REPACKAGING);
    }

    @Test
    void aParcelMixingSuppliersOfASplitPurchaseForcesAMixedComponent() {
        // Lo que NO debería salir del repartidor (pedidos antiguos): X en dos YT y una de ellas lleva
        // también Y. Varios paquetes a varias YT no existe como servicio del almacén.
        SupplierPurchaseEntity x = purchase("SF1");
        SupplierPurchaseEntity y = purchase("JT2");

        List<Group> groups = DispatchGroups.group(List.of(x, y), Map.of(LINE_X, x.getId(), LINE_Y, y.getId()),
                List.of(parcel(1, "YT1", LINE_X, 2), parcel(2, "YT2", LINE_X, 1, LINE_Y, 1)));

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).mixed()).isTrue();
        assertThat(DispatchGroups.service(groups.get(0))).isNull();
    }

    @Test
    void aPurchaseWithoutParcelsStaysInItsOwnGroupWithoutWaybills() {
        SupplierPurchaseEntity x = purchase("SF1");
        SupplierPurchaseEntity z = purchase("ZT3");

        List<Group> groups = DispatchGroups.group(List.of(x, z), Map.of(LINE_X, x.getId(), LINE_Z, z.getId()),
                List.of(parcel(1, "YT1", LINE_X, 1)));

        assertThat(groups).hasSize(2);
        assertThat(groups.get(0).purchases()).containsExactly(x);
        assertThat(groups.get(1).purchases()).containsExactly(z);
        assertThat(groups.get(1).waybills()).isEmpty();
        assertThat(DispatchGroups.service(groups.get(1))).isNull();
    }

    @Test
    void aParcelWhoseLinesBelongToNoActivePurchaseIsIgnored() {
        // Compra cancelada: sus líneas ya no están en el mapa y su bulto no forma pedido de almacén.
        SupplierPurchaseEntity x = purchase("SF1");

        List<Group> groups = DispatchGroups.group(List.of(x), Map.of(LINE_X, x.getId()),
                List.of(parcel(1, "YT1", LINE_X, 1), parcel(2, "YT2", LINE_Z, 1)));

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).waybills()).containsExactly("YT1");
    }

    @Test
    void numberingFollowsParcelOrderEvenIfPurchasesArriveInAnotherOrder() {
        SupplierPurchaseEntity x = purchase("SF1");
        SupplierPurchaseEntity y = purchase("JT2");

        List<Group> groups = DispatchGroups.group(List.of(x, y), Map.of(LINE_X, x.getId(), LINE_Y, y.getId()),
                List.of(parcel(1, "YT1", LINE_Y, 1), parcel(2, "YT2", LINE_X, 1)));

        assertThat(groups.get(0).purchases()).containsExactly(y);
        assertThat(groups.get(0).number()).isEqualTo(1);
        assertThat(groups.get(1).purchases()).containsExactly(x);
    }

    @Test
    void aLongNoteIsSummarisedAsUnitsPerWaybillAndNeverExceedsTheLimit() {
        SupplierPurchaseEntity x = purchase("SF1");
        Map<UUID, UUID> linePurchase = new HashMap<>();
        Map<UUID, String> labels = new HashMap<>();
        List<Parcel> parcels = new java.util.ArrayList<>();
        for (int b = 1; b <= 6; b++) {
            Object[] lines = new Object[40];
            for (int i = 0; i < 20; i++) {
                UUID line = UUID.randomUUID();
                linePurchase.put(line, x.getId());
                labels.put(line, "SKU-MUY-LARGO-NUMERO-" + b + "-" + i);
                lines[i * 2] = line;
                lines[i * 2 + 1] = 2;
            }
            parcels.add(parcel(b, "YT" + b, lines));
        }

        Group g = DispatchGroups.group(List.of(x), linePurchase, parcels).get(0);
        String note = DispatchGroups.note(g, labels);

        assertThat(note.length()).isLessThanOrEqualTo(DispatchGroups.MAX_NOTE);
        assertThat(note).contains("YT1: 40 uds").contains("YT6: 40 uds");
    }

    @Test
    void noPurchasesMeansNoGroups() {
        assertThat(DispatchGroups.group(List.of(), Map.of(), List.of(parcel(1, "YT1", LINE_X, 1)))).isEmpty();
    }
}
