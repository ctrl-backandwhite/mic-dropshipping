package com.nx036.dropshipping.fulfillment.domain.enums;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** La traducción compra -> etapa es contrato de la API: el nombre de cada etapa lo lee el front. */
class SourcingStageTest {

    @Test
    void eachPurchaseStatusGivesItsStage() {
        assertThat(SourcingStage.from(SupplierPurchaseStatus.PENDING)).isEqualTo(SourcingStage.PENDING);
        assertThat(SourcingStage.from(SupplierPurchaseStatus.PURCHASED)).isEqualTo(SourcingStage.PURCHASED);
        assertThat(SourcingStage.from(SupplierPurchaseStatus.IN_TRANSIT)).isEqualTo(SourcingStage.TO_WAREHOUSE);
        assertThat(SourcingStage.from(SupplierPurchaseStatus.AT_WAREHOUSE)).isEqualTo(SourcingStage.AT_WAREHOUSE);
    }

    @Test
    void repackedIsStillInTheWarehouseForTheBuyer() {
        assertThat(SourcingStage.from(SupplierPurchaseStatus.PACKED)).isEqualTo(SourcingStage.AT_WAREHOUSE);
    }

    @Test
    void aCancelledPurchaseHasNoStage() {
        assertThatThrownBy(() -> SourcingStage.from(SupplierPurchaseStatus.CANCELLED))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
