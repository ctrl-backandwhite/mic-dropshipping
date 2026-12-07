package com.nexaplatform.dropshipping.api.mapper;

import com.nexaplatform.dropshipping.api.dto.out.AdminOrderDetailDtoOut;
import com.nexaplatform.dropshipping.application.service.OrderAmounts;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * Mapeo del detalle de pedido que ve el ADMIN.
 *
 * <p>El caso cubierto salió al validar el seguimiento de un envío real: la ficha mostraba como "número de
 * seguimiento" el {@code externalOrderId} del pedido ({@code ME-1784936692}), distinto del número que el
 * transportista devuelve y que aparece en el bloque de seguimiento y en el correo al cliente. Dos números
 * distintos para la misma cosa hacen que el admin dé al cliente una referencia que no existe en el carrier.
 */
class AdminOrderMapperTest {

    private AdminOrderMapper mapper;

    @BeforeEach
    void setUp() {
        // El mapper dejó de ser interfaz al pasar el formateo de importes al backend: ahora es una clase
        // abstracta con el conversor de divisa inyectado, así que se instancia su Impl generado.
        mapper = new AdminOrderMapperImpl();
        CurrencyRateService currency = mock(CurrencyRateService.class);
        lenient().when(currency.usdTo(any(BigDecimal.class), anyString())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currency.decimalsOf(anyString())).thenReturn(2);
        lenient().when(currency.formatDisplay(any(BigDecimal.class), anyString())).thenReturn("0,00 €");
        mapper.currencyRateService = currency;
        mapper.orderAmounts = new OrderAmounts(currency);
    }

    @Test
    void elNumeroDeSeguimientoEsElDelTransportistaNoLaReferenciaDelPedido() {
        Order order = new Order();
        order.setOrderNumber("NX-1784936692-7159");
        order.setExternalOrderId("ME-1784936692");
        order.setTrackingNumber("YT2621101299000012");

        AdminOrderDetailDtoOut detail = mapper.toDetail(order);

        assertThat(detail.getTrackingNumber()).isEqualTo("YT2621101299000012");
    }

    @Test
    void elDetalleDelAdminExponeElNumeroDeCasa() {
        Order order = new Order();
        order.setOrderNumber("NX-1");
        order.setShippingFullName("Ana");
        order.setShippingLine1("Calle Mayor");
        order.setShippingHouseNumber("12B");

        AdminOrderDetailDtoOut detail = mapper.toDetail(order);

        assertThat(detail.getShippingAddress().getHouseNumber()).isEqualTo("12B");
    }

    @Test
    void sinEnvioCreadoNoSeInventaUnNumeroDeSeguimiento() {
        Order order = new Order();
        order.setOrderNumber("NX-1784936692-7159");
        order.setExternalOrderId("ME-1784936692");

        assertThat(mapper.toDetail(order).getTrackingNumber()).isNull();
    }

    /**
     * El transportista y el canal que el cliente ELIGIÓ y pagó, que no son el de la guía ya emitida.
     *
     * <p>Antes no salían en ningún DTO, y con un solo transportista no hacían falta. Con dos, es el
     * único dato que explica por qué un pedido salió por donde salió — y el que permite ver que salió
     * por el que no tocaba, que es un cobro de un porte y un envío por otro.
     */
    @Test
    void laFichaEnsenaElTransportistaYElCanalQueSeCobraron() {
        Order order = new Order();
        order.setOrderNumber("NX-900");
        order.setShippingCarrier("FOURPX");
        order.setShippingChannelCode("QC");
        order.setShippingChannelName("LYT GH");

        AdminOrderDetailDtoOut detail = mapper.toDetail(order);

        assertThat(detail.getShippingCarrier()).isEqualTo("FOURPX");
        assertThat(detail.getShippingChannelCode()).isEqualTo("QC");
        assertThat(detail.getShippingChannelName()).isEqualTo("LYT GH");
    }

    /**
     * Los pedidos anteriores a que hubiera más de un transportista no lo llevan. Ahí no se inventa uno:
     * un «YUNEXPRESS» puesto por defecto afirmaría algo que nadie eligió.
     */
    @Test
    void unPedidoSinTransportistaAnotadoNoSeRellenaConNinguno() {
        Order order = new Order();
        order.setOrderNumber("NX-1");

        assertThat(mapper.toDetail(order).getShippingCarrier()).isNull();
        assertThat(mapper.toDetail(order).getShippingChannelCode()).isNull();
    }
}
