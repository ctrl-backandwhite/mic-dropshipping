package com.nx036.dropshipping.catalog.application;

import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.application.service.BulkProductFields;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El subsidio de arancel, en euros desde la v198, sobrevive a una reimportación que no habla de él.
 *
 * <p>Lo que se rompería en producción: los JSON de carga y los mensajes del bus anteriores al 13-dic-2026
 * llevan el viejo {@code dutyUserCny}, que ya no se lee. Si una fila sin {@code dutyUserEur} pusiera el
 * subsidio a cero, cada reimportación le quitaría al producto los 5 EUR que el titular fijó en el panel,
 * y el comprador de la UE pagaría el arancel entero sin que nada fallara.
 */
class DutySubsidySurvivesReimportTest {

    @Test
    @DisplayName("una fila sin subsidio de arancel no borra el que ya tenía el producto")
    void aRowWithoutSubsidyDoesNotEraseTheExistingOne() {
        ProductEntity p = new ProductEntity();
        p.setDutyUserEur(new BigDecimal("5.00"));

        BulkProductFields.applyDutySubsidy(p, new BulkProductDtoIn());

        assertThat(p.getDutyUserEur()).isEqualByComparingTo("5.00");
    }

    @Test
    @DisplayName("un producto nuevo sin subsidio en la fila se queda a cero, nunca a nulo")
    void aNewProductStaysAtZero() {
        ProductEntity p = new ProductEntity();
        p.setDutyUserEur(null);

        BulkProductFields.applyDutySubsidy(p, new BulkProductDtoIn());

        assertThat(p.getDutyUserEur()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("el subsidio que trae la fila manda sobre el anterior, también un cero explícito")
    void whatTheRowBringsPrevails() {
        ProductEntity p = new ProductEntity();
        p.setDutyUserEur(new BigDecimal("5.00"));
        BulkProductDtoIn fila = new BulkProductDtoIn();
        fila.setDutyUserEur(BigDecimal.ZERO);

        BulkProductFields.applyDutySubsidy(p, fila);

        assertThat(p.getDutyUserEur()).isEqualByComparingTo("0");
    }
}
