package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService;
import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nexaplatform.dropshipping.application.service.CustomsDutyLinesService;
import com.nexaplatform.dropshipping.application.service.DeclaracionDelPedido;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.OrderItem;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Con 4PX el cobro, la aduana y la emisión de guías cuentan los MISMOS bultos (revisión de seguridad, 19-dic-2026).
 *
 * <p>Qué se rompía: la aduana (y con ella el checkout) repartía con el divisor volumétrico del canal y la emisión de 4PX no.
 * Tres bolsos de 350 g y 280x200x110 mm por S5058 (2 kg, divisor 8000) facturan 2.100 g apilados: el cobro contaba dos
 * bultos y la emisión sacaba una sola guía que el transportista repesaba por encima del límite.
 */
class FourPxRepartoCoincideConElCobroTest {

    @Test
    void tresBolsosPorUnCanalDeDosKilosSalenEnLosMismosBultosQueCuentaLaAduana() {
        ProductRepository productos = mock(ProductRepository.class);
        CarrierChannelLimitService limites = mock(CarrierChannelLimitService.class);
        when(limites.resolve(anyString(), anyString(), anyString())).thenReturn(new ChannelLimit("S5058", "ES", 2000,
                8000, 0, 0, 0, 0, false, CarrierChannelLimitService.Origen.EXACTA));
        CustomsDutyLinesService aduana = new CustomsDutyLinesService(limites);
        FourPxFulfillmentService service = new FourPxFulfillmentService(null, null, null,
                new DeclaracionDelPedido(productos, aduana), null, limites, null, null, null);
        UUID id = UUID.randomUUID();
        ProductEntity bolso = ProductEntity.builder().hsCode("420222").batteryType("NONE").packageWeightGrams(350)
                .lengthMm(280).widthMm(200).heightMm(110).build();
        bolso.setId(id);
        when(productos.findById(id)).thenReturn(Optional.of(bolso));
        OrderItem item = new OrderItem();
        item.setProductId(id);
        item.setQuantity(3);
        item.setUnitPriceCents(3000);
        Order pedido = new Order();
        pedido.setShippingCountry("ES");
        pedido.setShippingCarrier("FOURPX");
        pedido.setShippingChannelCode("S5058");
        pedido.setItems(List.of(item));

        int bultosDeLaEmision = service.splitOrderBins(pedido).size();
        int bultosDelCobro = aduana.parcelsOf(List.of(new CustomsDutyLinesService.Line(id, "420222", "Handbag", "CN", 3,
                3000, 350, 280, 200, 110, false, null)), "FOURPX", "S5058", "ES").size();

        assertThat(bultosDelCobro).isEqualTo(2);
        assertThat(bultosDeLaEmision).as("la emisión cuenta los mismos bultos que el cobro").isEqualTo(bultosDelCobro);
    }
}
