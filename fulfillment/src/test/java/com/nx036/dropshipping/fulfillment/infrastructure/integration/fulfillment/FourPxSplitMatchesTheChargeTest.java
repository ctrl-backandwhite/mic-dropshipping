package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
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
class FourPxSplitMatchesTheChargeTest {

    @Test
    void threeBagsOnATwoKiloChannelComeOutInTheSameParcelsCustomsCounts() {
        ProductRepository products = mock(ProductRepository.class);
        CarrierChannelLimitService limits = mock(CarrierChannelLimitService.class);
        org.mockito.Mockito.lenient().when(limits.volumeCap(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new CarrierChannelLimitService.VolumeCap(8000, 2000));
        when(limits.resolve(anyString(), anyString(), anyString())).thenReturn(new ChannelLimit("S5058", "ES", 2000,
                8000, 0, 0, 0, 0, false, CarrierChannelLimitService.LimitSource.EXACT));
        CustomsDutyLinesService customs = new CustomsDutyLinesService(limits);
        FourPxFulfillmentService service = new FourPxFulfillmentService(null, null, mock(CustomsValuationService.class),
                new OrderDeclaration(products), null, limits, null, null, null);
        UUID id = UUID.randomUUID();
        ProductEntity bag = ProductEntity.builder().hsCode("420222").batteryType("NONE").packageWeightGrams(350)
                .lengthMm(280).widthMm(200).heightMm(110).build();
        bag.setId(id);
        when(products.findById(id)).thenReturn(Optional.of(bag));
        OrderItem item = new OrderItem();
        item.setProductId(id);
        item.setQuantity(3);
        item.setUnitPriceCents(3000);
        Order order = new Order();
        order.setShippingCountry("ES");
        order.setShippingCarrier("FOURPX");
        order.setShippingChannelCode("S5058");
        order.setItems(List.of(item));

        int issuanceParcels = service.splitOrderBins(order).size();
        int chargeParcels = customs.parcelsOf(List.of(new CustomsDutyLinesService.Line(id, "420222", "Handbag", "CN", 3,
                3000, 350, 280, 200, 110, false, null)), "FOURPX", "S5058", "ES").size();

        assertThat(chargeParcels).isEqualTo(2);
        assertThat(issuanceParcels).as("la emisión cuenta los mismos bultos que el cobro").isEqualTo(chargeParcels);
    }
}
