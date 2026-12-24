package com.nx036.dropshipping.partners.application.service;

import com.nx036.dropshipping.orders.application.port.BuyerShops;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.ShopConnectionEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.ShopConnectionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/** Da a los pedidos el nombre de la tienda que el comprador tiene conectada. */
@Component
@RequiredArgsConstructor
public class ConnectedBuyerShops implements BuyerShops {

    private final ShopConnectionRepository shops;

    @Override
    public Optional<String> latestShopHandle(UUID userId) {
        return shops.findByUser_IdOrderByCreatedAtDesc(userId).stream().findFirst()
                .map(ShopConnectionEntity::getShopHandle);
    }
}
