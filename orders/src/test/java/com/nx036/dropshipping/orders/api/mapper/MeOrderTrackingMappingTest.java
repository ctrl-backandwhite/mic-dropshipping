package com.nx036.dropshipping.orders.api.mapper;

import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.orders.api.dto.out.MeOrderDetailDtoOut;
import com.nx036.dropshipping.orders.application.service.OrderAmounts;
import com.nx036.dropshipping.orders.application.service.OrderWaybills;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * Datos de seguimiento en la ficha de pedido del COMPRADOR.
 *
 * <p>El transportista y el número de guía se enviaban siempre a {@code null}, aunque la pantalla del
 * pedido tiene sitio para mostrarlos: el comprador solo podía ver su número abriendo el bloque de
 * seguimiento. Estos tests fijan que se devuelvan cuando el envío existe — y que no se inventen cuando
 * el pedido todavía no se ha despachado.
 */
class MeOrderTrackingMappingTest {

    private MeOrderDtoMapper mapper;

    @BeforeEach
    void setUp() {
        CurrencyRateService currency = mock(CurrencyRateService.class);
        PaymentJpaRepositoryAdapter payments = mock(PaymentJpaRepositoryAdapter.class);
        lenient().when(currency.usdTo(any(BigDecimal.class), anyString())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currency.decimalsOf(anyString())).thenReturn(2);
        lenient().when(currency.formatDisplay(any(BigDecimal.class), anyString())).thenReturn("$0.00");
        lenient().when(payments.findByOrderIdOrderByCreatedAtDesc(any(UUID.class))).thenReturn(List.of());
        mapper = new MeOrderDtoMapper(currency, new OrderAmounts(currency), payments,
                new OrderWaybills(mock(OrderShipmentRepository.class)));
    }

    private static Order dispatched() {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-1784936692-7159");
        order.setStatus(OrderStatus.FORWARDED);
        order.setCurrency("USD");
        order.setCarrier("Standard Shipping");
        order.setTrackingNumber("YT2621101299000012");
        return order;
    }

    @Test
    void theBuyerSeesCarrierAndTrackingNumber() {
        MeOrderDetailDtoOut detail = mapper.toDetailDtoOut(dispatched());

        assertThat(detail.getTrackingNumber()).isEqualTo("YT2621101299000012");
        assertThat(detail.getTrackingCarrier()).isEqualTo("Standard Shipping");
    }

    @Test
    void withoutShipmentYetThereIsNothingToShow() {
        Order notDispatched = dispatched();
        notDispatched.setCarrier(null);
        notDispatched.setTrackingNumber(null);
        notDispatched.setStatus(OrderStatus.PAID);

        MeOrderDetailDtoOut detail = mapper.toDetailDtoOut(notDispatched);

        assertThat(detail.getTrackingNumber()).isNull();
        assertThat(detail.getTrackingCarrier()).isNull();
    }
}
