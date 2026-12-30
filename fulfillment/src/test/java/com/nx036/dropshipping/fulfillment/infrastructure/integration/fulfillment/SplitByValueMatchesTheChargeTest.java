package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.DeclaredValueRule;
import com.nx036.dropshipping.customs.application.service.DutyParcel;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Bin;
import com.nx036.dropshipping.shipping.application.service.SplitByDeclaredCap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Los dos transportistas emiten los paquetes por los que se cobró un pedido dividido por valor. */
@DisplayName("La emisión divide por valor igual que el cobro")
class SplitByValueMatchesTheChargeTest {

    private static final int CAP = 15_500;
    private static final int SUBTOTAL = 40_000;

    private final ProductRepository products = mock(ProductRepository.class);
    private final CarrierChannelLimitService limits = mock(CarrierChannelLimitService.class);
    private final CustomsValuationService customs = mock(CustomsValuationService.class);
    private final OrderDeclaration declaration = new OrderDeclaration(products);
    private final CustomsDutyLinesService dutyLines = new CustomsDutyLinesService(limits);
    private final UUID id = UUID.randomUUID();
    private final List<Bin> charged = new ArrayList<>();
    private List<DutyParcel> chargedDuties;
    private Order order;

    @BeforeEach
    void anOrderOf400ChargedInParcels() {
        org.mockito.Mockito.lenient().when(limits.volumeCap(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new CarrierChannelLimitService.VolumeCap(8000, 2000));
        when(limits.resolve(anyString(), anyString(), anyString())).thenReturn(new ChannelLimit("CH", "ES", 2000, 8000,
                0, 0, 0, 0, false, CarrierChannelLimitService.LimitSource.EXACT));
        when(customs.declaredValueRule("ES")).thenReturn(new DeclaredValueRule(true, CAP));
        ProductEntity shirt = ProductEntity.builder().hsCode("610910").batteryType("NONE").packageWeightGrams(50)
                .build();
        shirt.setId(id);
        when(products.findById(id)).thenReturn(Optional.of(shirt));
        CustomsDutyLinesService.Line line = new CustomsDutyLinesService.Line(id, "610910", "Cotton shirt", "CN", 20,
                2000, 50, 0, 0, 0, false, null);
        int[] limit = new int[1];
        chargedDuties = dutyLines.parcelsOf(List.of(line), "YUNEXPRESS", "CH", "ES", split -> {
            SplitByDeclaredCap.Allocation r = SplitByDeclaredCap.applies(split, 0, CAP, 0, 2340);
            limit[0] = r.maxValueCents();
            charged.addAll(r.bins());
            return r.bins();
        });
        OrderItem item = new OrderItem();
        item.setProductId(id);
        item.setQuantity(20);
        item.setUnitPriceCents(2000);
        order = Order.builder().orderNumber("NX-1").currency("USD").shippingCountry("ES").shippingChannelCode("CH")
                .subtotalCents(SUBTOTAL).chargedFreightCents(0).chargedDutyCents(2340).maxParcelValueCents(limit[0])
                .items(List.of(item)).build();
    }

    private YunExpressFulfillmentService yunExpress() {
        return new YunExpressFulfillmentService(null, null, customs, dutyLines, products, null, null, limits, null,
                declaration, null);
    }

    private static List<Integer> unitsPerParcel(List<Bin> bins) {
        return bins.stream().map(b -> b.units().size()).toList();
    }

    @Test
    void yunExpressIssuesTheChargedParcels() {
        order.setShippingCarrier("YUNEXPRESS");

        assertThat(charged).hasSizeGreaterThan(2);
        assertThat(unitsPerParcel(yunExpress().splitOrderBins(order).bins())).isEqualTo(unitsPerParcel(charged));
    }

    @Test
    void fourPxIssuesTheChargedParcels() {
        order.setShippingCarrier("FOURPX");
        FourPxFulfillmentService fourPx = new FourPxFulfillmentService(null, null, customs, declaration, null, limits,
                null, null, null);

        assertThat(unitsPerParcel(fourPx.splitOrderBins(order))).isEqualTo(unitsPerParcel(charged));
    }

    @Test
    @DisplayName("La aduana se valora con esos paquetes, no con el pedido entero en uno")
    void customsIsValuedWithTheChargedParcels() {
        order.setShippingCarrier("YUNEXPRESS");

        yunExpress().declarationFor(order);

        assertThat(chargedDuties).hasSameSizeAs(charged);
        verify(customs).valuate(eq("ES"), eq(SUBTOTAL), anyInt(),
                argThat((List<DutyParcel> p) -> p.equals(chargedDuties)));
    }

    @Test
    @DisplayName("Un pedido anterior, sin el límite guardado, lo deduce de lo que se le cobró")
    void olderOrdersDeduceTheLimit() {
        order.setShippingCarrier("YUNEXPRESS");
        order.setMaxParcelValueCents(null);

        assertThat(unitsPerParcel(yunExpress().splitOrderBins(order).bins())).isEqualTo(unitsPerParcel(charged));
    }
}
