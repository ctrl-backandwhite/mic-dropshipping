package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.common.api.exception.ArgumentException;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductCountriesTest {

    @Test
    void normalisesToUppercaseDeduplicatedAndSorted() {
        assertThat(ProductCountries.normalize(List.of("es", "CN", "Es", " cn "))).containsExactly("CN", "ES");
    }

    @Test
    void nullOrEmptyGiveAnEmptySet() {
        assertThat(ProductCountries.normalize(null)).isEmpty();
        assertThat(ProductCountries.normalize(List.of())).isEmpty();
    }

    @Test
    void ignoresNullOrBlankElements() {
        assertThat(ProductCountries.normalize(Arrays.asList("ES", null, "  "))).containsExactly("ES");
    }

    @Test
    void aNonIsoCodeReturns400WithClearMessage() {
        // Si un «XX» entrase, el desplegable del escaparate ofrecería un país que no existe y el filtro
        // devolvería siempre cero resultados.
        assertThatThrownBy(() -> ProductCountries.normalize(List.of("ES", "XX"))).isInstanceOf(ArgumentException.class)
                .hasMessageContaining("XX").hasFieldOrPropertyWithValue("text", CatalogErrorCode.STOCK_COUNTRY_INVALID);
    }

    @Test
    void rejectsThreeLetterCodesAndNames() {
        assertThatThrownBy(() -> ProductCountries.normalize(List.of("ESP"))).isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> ProductCountries.normalize(List.of("España"))).isInstanceOf(ArgumentException.class);
    }

    @Test
    void singleCountryFilterIsCaseInsensitive() {
        assertThat(ProductCountries.filter("es")).isEqualTo("ES");
        assertThat(ProductCountries.filter(null)).isNull();
        assertThat(ProductCountries.filter("  ")).isNull();
    }

    @Test
    void filterWithUnknownCodeDoesNotFailItJustMatchesNothing() {
        assertThat(ProductCountries.filter("zz")).isEqualTo("ZZ");
    }
}
