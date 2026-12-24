package com.nx036.dropshipping.partners.infrastructure.integration.shop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ShopHostGuardTest {

    @ParameterizedTest
    @ValueSource(strings = {"fd00::1", "64:ff9b::7f00:1", "203.0.113.5", "240.0.0.1", "10.0.0.1"})
    @DisplayName("un conector de tienda no alcanza direcciones internas ni reservadas")
    void internal(String host) {
        assertThat(ShopHostGuard.isPublicHost(host)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "2606:4700:4700::1111"})
    @DisplayName("una dirección pública sí")
    void publicHost(String host) {
        assertThat(ShopHostGuard.isPublicHost(host)).isTrue();
    }
}
