package com.nx036.dropshipping.partners.application.service;

import com.nx036.dropshipping.partners.infrastructure.persistence.entity.ShopConnectionEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.ShopConnectionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Tienda conectada de un comprador")
class ConnectedBuyerShopsTest {

    private final ShopConnectionRepository repository = mock(ShopConnectionRepository.class);
    private final ConnectedBuyerShops shops = new ConnectedBuyerShops(repository);
    private final UUID userId = UUID.randomUUID();

    @Test
    @DisplayName("da el nombre de la última que conectó")
    void givesTheLatestOne() {
        when(repository.findByUser_IdOrderByCreatedAtDesc(userId)).thenReturn(List.of(shop("nueva"), shop("vieja")));

        assertThat(shops.latestShopHandle(userId)).contains("nueva");
    }

    @Test
    @DisplayName("sin tiendas no da nada")
    void withoutShopsGivesNothing() {
        when(repository.findByUser_IdOrderByCreatedAtDesc(userId)).thenReturn(List.of());

        assertThat(shops.latestShopHandle(userId)).isEmpty();
    }

    private static ShopConnectionEntity shop(String handle) {
        ShopConnectionEntity shop = new ShopConnectionEntity();
        shop.setShopHandle(handle);
        return shop;
    }
}
