package com.nexaplatform.dropshipping.domain;

import com.nexaplatform.dropshipping.api.dto.in.BulkProductDtoIn;
import com.nexaplatform.dropshipping.application.service.BulkProductFields;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La procedencia volvía al chino una y otra vez, y no eran altas nuevas: fichas creadas el 29-sep y
 * el 1-oct, ya barridas, aparecían otra vez con «浙江省台州市» y con `updated_at` de hace minutos.
 * Cada reimportación la reescribía. Un barrido no le gana a un proceso que escribe encima.
 */
@DisplayName("La procedencia romanizada no vuelve al chino en una reimportación")
class ProcedenciaNoVuelveAlChinoTest {

    private static BulkProductDtoIn conProcedencia(String valor) {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setShipFrom(valor);
        return r;
    }

    @Test
    @DisplayName("el latino ya guardado gana a lo que llega en chino")
    void elLatinoGana() {
        ProductEntity p = ProductEntity.builder().shipFrom("Taizhou, Zhejiang").build();

        BulkProductFields.applyCommercialFields(p, conProcedencia("浙江省台州市"));

        assertThat(p.getShipFrom()).isEqualTo("Taizhou, Zhejiang");
    }

    /** Sin nada previo ya no entra en chino: se romaniza en la propia ingesta (741 fichas en PRE). */
    @Test
    @DisplayName("sin nada guardado entra romanizado")
    void sinNadaGuardadoEntraRomanizado() {
        ProductEntity p = ProductEntity.builder().build();

        BulkProductFields.applyCommercialFields(p, conProcedencia("浙江省台州市"));

        assertThat(p.getShipFrom()).isEqualTo("Taizhou, Zhejiang");
    }

    @Test
    @DisplayName("un lugar romanizado más largo que la columna se recorta en vez de tumbar la fila")
    void seRecortaALaColumna() {
        ProductEntity p = ProductEntity.builder().build();

        BulkProductFields.applyCommercialFields(p, conProcedencia("浙江省" + "龙".repeat(80)));

        assertThat(p.getShipFrom()).hasSize(120);
    }

    /** Y una corrección legítima en latino tiene que poder entrar: esto no congela el campo. */
    @Test
    @DisplayName("un latino nuevo sí sustituye al anterior")
    void elLatinoNuevoSustituye() {
        ProductEntity p = ProductEntity.builder().shipFrom("Taizhou, Zhejiang").build();

        BulkProductFields.applyCommercialFields(p, conProcedencia("Ningbo, Zhejiang"));

        assertThat(p.getShipFrom()).isEqualTo("Ningbo, Zhejiang");
    }
}
