package com.nx036.dropshipping.messaging.application.notifications;

import com.nx036.dropshipping.messaging.domain.enums.PushCategory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La categoría de un aviso se DEDUCE del tipo de evento. Si un tipo cayera en la categoría equivocada, un
 * aviso de pedido se apagaría con «ofertas y novedades» (el comprador no se enteraría de su pago) o una
 * oferta se colaría por «mis pedidos» (push comercial a quien lo rechazó).
 */
@DisplayName("Categoría de push de un aviso, deducida del tipo de evento")
class PushCategoryTest {

    @ParameterizedTest
    @ValueSource(strings = {"ORDER_PAID", "ORDER_REFUNDED", "ORDER_SHIPPED", "ORDER_DELIVERED",
            "ORDER_OUT_FOR_DELIVERY", "ORDER_PARCEL_DELIVERED", "ORDER_SHIPMENT_INCIDENT"})
    void orderNoticesAreOrder(String kind) {
        assertThat(PushCategory.ofType(kind)).isEqualTo(PushCategory.PEDIDO);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NEW_PRODUCTS", "VIEWED_PRODUCTS", "PROMOTION_STARTED", "ADMIN_BROADCAST",
            "AFFILIATE_COMMISSION", "AFFILIATE_APPROVED"})
    void offersNewArrivalsAndAffiliatesAreMarketing(String kind) {
        assertThat(PushCategory.ofType(kind)).isEqualTo(PushCategory.MARKETING);
    }

    /** Soporte, planes y mensajes dirigidos no pertenecen a ningún interruptor: salen siempre. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"SUPPORT_REPLY", "ADMIN_MESSAGE", "PLAN_ACTIVATED", ""})
    void the_rest_has_no_category(String kind) {
        assertThat(PushCategory.ofType(kind)).isNull();
    }
}
