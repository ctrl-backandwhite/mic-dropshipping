package com.nx036.dropshipping.fulfillment.api.controller;

import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.application.service.PageSizeLimit;
import com.nx036.dropshipping.fulfillment.application.service.AdminOrderChannelService;
import com.nx036.dropshipping.orders.api.dto.in.AdminCreateOrderDtoIn;
import com.nx036.dropshipping.orders.api.dto.in.AdminImportOrdersDtoIn;
import com.nx036.dropshipping.orders.api.dto.out.AdminImportResultDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.AdminOrderDetailDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.AdminOrderRowDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.AdminOrderShipmentDtoOut;
import com.nx036.dropshipping.orders.api.mapper.AdminOrderMapper;
import com.nx036.dropshipping.orders.api.mapper.PartnerOrderDtoMapper;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderErrorCode;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.integration.search.OrderIndexer;
import com.nx036.dropshipping.shipping.domain.enums.InadmissibleChannelReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reglas del controlador de pedidos del admin: paginación defensiva y AISLAMIENTO POR FILA/ID en las
 * operaciones de lote (una fila mala nunca puede abortar el resto).
 */
@ExtendWith(MockitoExtension.class)
class Cov01AdminOrderControllerTest {

    private static final UUID ID_OK = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ID_KO = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Mock
    OrderUseCase orderUseCase;
    @Mock
    AdminOrderMapper adminOrderMapper;
    @Mock
    PartnerOrderDtoMapper partnerOrderDtoMapper;
    @Mock
    OrderIndexer orderIndexer;
    @Mock
    AdminOrderChannelService orderChannel;
    @Mock
    com.nx036.dropshipping.orders.application.service.OrderChargeService orderChargeService;

    @InjectMocks
    AdminOrderController controller;

    @org.junit.jupiter.api.BeforeEach
    void ordersWithValidChannel() {
        // Por defecto todo pedido sale por su canal: las pruebas del listado no van de eso.
        org.mockito.Mockito.lenient().when(orderChannel.de(any())).thenReturn(new AdminOrderChannelService.OrderChannel(
                com.nx036.dropshipping.shipping.domain.enums.LineType.GENERAL, true, null, null));
    }

    private static AdminCreateOrderDtoIn row(String email) {
        return new AdminCreateOrderDtoIn(email, null, null, null, List.of(), null);
    }

    /* ============ listado ============ */

    @Test
    void listingKeepsUseCaseTotalEvenIfPageHasFewerRows() {
        // El total es el del filtro completo, no el de la página: el paginador del admin depende de él.
        when(orderUseCase.pageAdminOrders(eq("PAID"), eq("NX"), any(), eq(0), eq(20)))
                .thenReturn(new OrderUseCase.OrderPage(List.of(Order.builder().build()), 0, 20, 137L));
        when(adminOrderMapper.toRows(anyList())).thenReturn(List.of(AdminOrderRowDtoOut.builder().build()));

        ResponseEntity<PageResponse<AdminOrderRowDtoOut>> resp = controller.list("PAID", "NX", null, null, null, null,
                null, null, 0, 20);

        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().totalElements()).isEqualTo(137L);
        assertThat(resp.getBody().items()).hasSize(1);
        assertThat(resp.getBody().page()).isZero();
        assertThat(resp.getBody().size()).isEqualTo(20);
    }

    @Test
    void withoutChannelFilterListingSkipsTheComputedFilter() {
        // Ausente no es lo mismo que false: ausente = no filtres, y el índice sigue sirviendo la página.
        when(orderUseCase.pageAdminOrders(any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new OrderUseCase.OrderPage(List.of(), 0, 20, 0L));
        when(adminOrderMapper.toRows(anyList())).thenReturn(List.of());

        controller.list(null, null, null, null, null, null, null, null, 0, 20);

        verify(orderUseCase, never()).pageAdminOrders(any(), any(), any(), any(Predicate.class), anyInt(), anyInt());
    }

    @Test
    void withChannelProblemTrueServerFiltersOrdersWithoutOrInadmissibleChannel() {
        // El panel pide «sin canal o canal no admisible»: lo decide la misma función que cotiza y emite.
        Order bad = Order.builder().id(UUID.randomUUID()).build();
        Order goodCode = Order.builder().id(UUID.randomUUID()).build();
        when(orderChannel.hasChannelProblem(bad)).thenReturn(true);
        when(orderChannel.hasChannelProblem(goodCode)).thenReturn(false);
        ArgumentCaptor<Predicate<Order>> filter = ArgumentCaptor.forClass(Predicate.class);
        when(orderUseCase.pageAdminOrders(any(), any(), any(), filter.capture(), eq(0), eq(20)))
                .thenReturn(new OrderUseCase.OrderPage(List.of(bad), 0, 20, 1L));
        when(adminOrderMapper.toRows(anyList())).thenReturn(List.of(AdminOrderRowDtoOut.builder().build()));

        ResponseEntity<PageResponse<AdminOrderRowDtoOut>> resp = controller.list(null, null, null, null, null, null,
                null, true, 0, 20);

        assertThat(resp.getBody().totalElements()).isEqualTo(1L);
        assertThat(filter.getValue().test(bad)).isTrue();
        assertThat(filter.getValue().test(goodCode)).isFalse();
    }

    @Test
    void withChannelProblemFalseItFiltersTheOtherWay() {
        Order bad = Order.builder().id(UUID.randomUUID()).build();
        Order goodCode = Order.builder().id(UUID.randomUUID()).build();
        when(orderChannel.hasChannelProblem(bad)).thenReturn(true);
        when(orderChannel.hasChannelProblem(goodCode)).thenReturn(false);
        ArgumentCaptor<Predicate<Order>> filter = ArgumentCaptor.forClass(Predicate.class);
        when(orderUseCase.pageAdminOrders(any(), any(), any(), filter.capture(), eq(0), eq(20)))
                .thenReturn(new OrderUseCase.OrderPage(List.of(goodCode), 0, 20, 1L));
        when(adminOrderMapper.toRows(anyList())).thenReturn(List.of(AdminOrderRowDtoOut.builder().build()));

        controller.list(null, null, null, null, null, null, null, false, 0, 20);

        assertThat(filter.getValue().test(bad)).isFalse();
        assertThat(filter.getValue().test(goodCode)).isTrue();
    }

    @Test
    void eachListingRowCarriesItsAdmissibleChannelFlag() {
        Order order = Order.builder().id(UUID.randomUUID()).build();
        when(orderUseCase.pageAdminOrders(any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new OrderUseCase.OrderPage(List.of(order), 0, 20, 1L));
        when(adminOrderMapper.toRows(anyList())).thenReturn(List.of(AdminOrderRowDtoOut.builder().build()));
        when(orderChannel.de(order)).thenReturn(new AdminOrderChannelService.OrderChannel(
                com.nx036.dropshipping.shipping.domain.enums.LineType.DESCONOCIDA, false,
                InadmissibleChannelReason.SIN_CANAL, "no anota canal"));

        AdminOrderRowDtoOut row = controller.list(null, null, null, null, null, null, null, null, 0, 20).getBody()
                .items().get(0);

        assertThat(row.getCanalAdmisible()).isFalse();
        assertThat(row.getCanalMotivo()).isEqualTo(InadmissibleChannelReason.SIN_CANAL);
    }

    @Test
    void orderDetailShowsCarrierLineAndParcels() {
        UUID id = UUID.randomUUID();
        Order order = Order.builder().id(id).shippingCarrier("FOURPX").shippingChannelCode("QC").build();
        when(orderUseCase.getAdminOrderDetail(id, "es")).thenReturn(order);
        when(adminOrderMapper.toDetail(order)).thenReturn(AdminOrderDetailDtoOut.builder().id(id).build());
        when(orderChannel.de(order)).thenReturn(new AdminOrderChannelService.OrderChannel(
                com.nx036.dropshipping.shipping.domain.enums.LineType.GENERAL, true, null, null));
        when(orderUseCase.getStoredOrder(id, "es")).thenReturn(order);
        when(orderChannel.parcelsOf(order)).thenReturn(List.of(new AdminOrderChannelService.OrderParcel(1, "4PX", "QC",
                "T1", "W1", "FORWARDED", 500, 1000, true, false, List.of())));

        AdminOrderDetailDtoOut sheet = controller.detail(id, "es").getBody();

        assertThat(sheet.getShippingCarrierName()).isEqualTo("4PX");
        assertThat(sheet.getShippingLineType())
                .isEqualTo(com.nx036.dropshipping.shipping.domain.enums.LineType.GENERAL);
        assertThat(sheet.isCanalAdmisible()).isTrue();
        assertThat(sheet.getShipments()).extracting(AdminOrderShipmentDtoOut::getProductCode).containsExactly("QC");
    }

    /** Quien prepara el pedido ve los envíos en la lista; con uno solo no hay nada que desglosar. */
    @Test
    void aRowCarriesItsShipmentsOnlyWhenThereAreSeveral() {
        Order split = Order.builder().id(UUID.randomUUID()).build();
        Order whole = Order.builder().id(UUID.randomUUID()).build();
        when(orderUseCase.pageAdminOrders(any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new OrderUseCase.OrderPage(List.of(split, whole), 0, 20, 2L));
        when(adminOrderMapper.toRows(anyList()))
                .thenReturn(List.of(AdminOrderRowDtoOut.builder().build(), AdminOrderRowDtoOut.builder().build()));
        when(orderChannel.parcelsOf(split)).thenReturn(List.of(plannedParcel(1), plannedParcel(2)));
        when(orderChannel.parcelsOf(whole)).thenReturn(List.of(plannedParcel(1)));

        List<AdminOrderRowDtoOut> rows = controller.list(null, null, null, null, null, null, null, null, 0, 20)
                .getBody().items();

        assertThat(rows.get(0).getShipments()).extracting(AdminOrderShipmentDtoOut::getSequenceNo).containsExactly(1,
                2);
        assertThat(rows.get(0).getShipments()).allMatch(AdminOrderShipmentDtoOut::isPlanned);
        assertThat(rows.get(0).getShipments().get(0).getItems())
                .extracting(AdminOrderShipmentDtoOut.ShipmentItem::title).containsExactly("Reloj");
        assertThat(rows.get(1).getShipments()).isEmpty();
    }

    private static AdminOrderChannelService.OrderParcel plannedParcel(int number) {
        return new AdminOrderChannelService.OrderParcel(number, "YUNEXPRESS", "THZXR", null, null, null, 500, 1000,
                true, true, List.of(new AdminOrderChannelService.ParcelItem("Reloj", "Negro", null, 2)));
    }

    @Test
    void searchingAShipmentNumberFindsItsOrder() {
        when(orderUseCase.pageAdminOrders(any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new OrderUseCase.OrderPage(List.of(), 0, 20, 0L));
        when(adminOrderMapper.toRows(anyList())).thenReturn(List.of());

        controller.list(null, " NX-1784936692-7159-2 ", null, null, null, null, null, null, 0, 20);
        controller.list(null, "NX-1784936692-7159", null, null, null, null, null, null, 0, 20);

        verify(orderUseCase, org.mockito.Mockito.times(2)).pageAdminOrders(any(), eq("NX-1784936692-7159"), any(),
                anyInt(), anyInt());
    }

    @Test
    void orderDetailSaysWhetherThereIsAnInvoiceDependingOnCharge() {
        UUID id = UUID.randomUUID();
        Order order = Order.builder().id(id).status(com.nx036.dropshipping.orders.domain.enums.OrderStatus.CANCELLED)
                .build();
        when(orderUseCase.getAdminOrderDetail(id, "es")).thenReturn(order);
        when(adminOrderMapper.toDetail(order)).thenReturn(AdminOrderDetailDtoOut.builder().id(id).build());
        when(orderUseCase.getStoredOrder(id, "es")).thenReturn(order);
        when(orderChannel.parcelsOf(order)).thenReturn(List.of());
        when(orderChargeService.invoiceAvailable(id, com.nx036.dropshipping.orders.domain.enums.OrderStatus.CANCELLED))
                .thenReturn(true);

        assertThat(controller.detail(id, "es").getBody().isInvoiceAvailable()).isTrue();
    }

    @Test
    void aNegativePageOrZeroSizeDoesNotBreakTheResponse() {
        // PageRequest.of rechaza páginas negativas y tamaños 0 con IllegalArgumentException: sin el
        // acotado, un caso de uso que devolviera size=0 (sin resultados) tumbaría el endpoint con un 500.
        when(orderUseCase.pageAdminOrders(any(), any(), any(), eq(-3), eq(1)))
                .thenReturn(new OrderUseCase.OrderPage(List.of(), -3, 0, 0L));
        when(adminOrderMapper.toRows(anyList())).thenReturn(List.of());

        ResponseEntity<PageResponse<AdminOrderRowDtoOut>> resp = controller.list(null, null, null, null, null, null,
                null, null, -3, 0);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().page()).isZero();
        assertThat(resp.getBody().size()).isEqualTo(1);
        assertThat(resp.getBody().items()).isEmpty();
    }

    @Test
    void listingPassesDateFiltersToTheUseCase() {
        ArgumentCaptor<OrderUseCase.AdminOrderDateFilter> captor = ArgumentCaptor
                .forClass(OrderUseCase.AdminOrderDateFilter.class);
        when(orderUseCase.pageAdminOrders(any(), any(), captor.capture(), anyInt(), anyInt()))
                .thenReturn(new OrderUseCase.OrderPage(List.of(), 0, 20, 0L));
        when(adminOrderMapper.toRows(anyList())).thenReturn(List.of());

        controller.list(null, null, "2026-10-01", "2026-10-21", 2026, 3, 15, null, 0, 20);

        OrderUseCase.AdminOrderDateFilter dates = captor.getValue();
        assertThat(dates.from()).isEqualTo(LocalDate.parse("2026-10-01"));
        assertThat(dates.to()).isEqualTo(LocalDate.parse("2026-10-21"));
        assertThat(dates.year()).isEqualTo(2026);
        assertThat(dates.month()).isEqualTo(3);
        assertThat(dates.day()).isEqualTo(15);
    }

    @Test
    void aMalformedOrBlankDateIsIgnoredInsteadOfReturning400() {
        ArgumentCaptor<OrderUseCase.AdminOrderDateFilter> captor = ArgumentCaptor
                .forClass(OrderUseCase.AdminOrderDateFilter.class);
        when(orderUseCase.pageAdminOrders(any(), any(), captor.capture(), anyInt(), anyInt()))
                .thenReturn(new OrderUseCase.OrderPage(List.of(), 0, 20, 0L));
        when(adminOrderMapper.toRows(anyList())).thenReturn(List.of());

        controller.list(null, null, "no-es-fecha", "   ", null, null, null, null, 0, 20);

        assertThat(captor.getValue().from()).isNull();
        assertThat(captor.getValue().to()).isNull();
    }

    @Test
    void reindexReturnsHowManyOrdersWereIndexed() {
        when(orderIndexer.reindexAll()).thenReturn(342);

        ResponseEntity<Map<String, Object>> resp = controller.reindex();

        assertThat(resp.getBody()).containsEntry("indexed", 342);
    }

    /* ============ transiciones individuales ============ */

    @Test
    void eachTransitionDelegatesToItsUseCaseOperation() {
        Order order = Order.builder().build();
        AdminOrderRowDtoOut rowOut = AdminOrderRowDtoOut.builder().build();
        when(orderUseCase.forwardOrder(ID_OK)).thenReturn(order);
        when(orderUseCase.shipOrder(ID_OK)).thenReturn(order);
        when(orderUseCase.deliverOrder(ID_OK)).thenReturn(order);
        when(orderUseCase.cancelOrder(ID_OK)).thenReturn(order);
        when(orderUseCase.refundOrder(ID_OK)).thenReturn(order);
        when(adminOrderMapper.toRow(order)).thenReturn(rowOut);

        assertThat(controller.forward(ID_OK).getBody()).isSameAs(rowOut);
        assertThat(controller.ship(ID_OK).getBody()).isSameAs(rowOut);
        assertThat(controller.deliver(ID_OK).getBody()).isSameAs(rowOut);
        assertThat(controller.cancel(ID_OK).getBody()).isSameAs(rowOut);
        assertThat(controller.refund(ID_OK).getBody()).isSameAs(rowOut);
    }

    @Test
    void creatingAManualOrderReturns201() {
        Order order = Order.builder().orderNumber("NX-1").build();
        when(orderUseCase.createManualOrder(any(), any())).thenReturn(order);
        when(adminOrderMapper.toRow(order)).thenReturn(AdminOrderRowDtoOut.builder().build());

        ResponseEntity<AdminOrderRowDtoOut> resp = controller.create(row("ana@test.com"));

        assertThat(resp.getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void creatingTheDemoOrderReturns201() {
        when(orderUseCase.createDemoOrder()).thenReturn(Order.builder().build());

        assertThat(controller.createDemo().getStatusCode().value()).isEqualTo(201);
    }

    /* ============ importación por filas ============ */

    @Test
    void aBadRowDoesNotAbortTheImportAndIsReportedWithItsRowNumber() {
        // DROP-690: importar 300 pedidos y perderlos todos por el error de uno era el comportamiento
        // anterior. El operador necesita saber EXACTAMENTE qué fila falló para corregirla.
        when(orderUseCase.createManualOrder(eq("ok1@test.com"), any()))
                .thenReturn(Order.builder().orderNumber("NX-1").build());
        when(orderUseCase.createManualOrder(eq("malo@test.com"), any()))
                .thenThrow(new BusinessException(OrderErrorCode.DEMO_PRODUCT_MISSING));
        when(orderUseCase.createManualOrder(eq("ok2@test.com"), any()))
                .thenReturn(Order.builder().orderNumber("NX-2").build());

        ResponseEntity<AdminImportResultDtoOut> resp = controller.importOrders(
                new AdminImportOrdersDtoIn(List.of(row("ok1@test.com"), row("malo@test.com"), row("ok2@test.com"))));

        AdminImportResultDtoOut body = resp.getBody();
        assertThat(body).isNotNull();
        assertThat(body.imported()).isEqualTo(2);
        assertThat(body.failed()).isEqualTo(1);
        assertThat(body.created()).containsExactly("NX-1", "NX-2");
        assertThat(body.errors()).containsExactly("Fila 2: " + OrderErrorCode.DEMO_PRODUCT_MISSING.of("es"));
    }

    @Test
    void aCompleteImportReturnsNoErrors() {
        when(orderUseCase.createManualOrder(any(), any())).thenReturn(Order.builder().orderNumber("NX-1").build());

        AdminImportResultDtoOut body = controller.importOrders(new AdminImportOrdersDtoIn(List.of(row("a@test.com"))))
                .getBody();

        assertThat(body).isNotNull();
        assertThat(body.failed()).isZero();
        assertThat(body.errors()).isEmpty();
    }

    /* ============ acciones en lote ============ */

    @Test
    void anInvalidIdInABatchDoesNotStopTheRestFromBeingProcessed() {
        // El admin selecciona varias filas de la tabla; alguna puede estar en un estado que no admite la
        // transición. Cortar el lote dejaría el resultado a medias y sin saber por dónde iba.
        when(orderUseCase.shipOrder(ID_OK)).thenReturn(Order.builder().build());
        when(orderUseCase.shipOrder(ID_KO)).thenThrow(new BusinessException(OrderErrorCode.ORDER_SHIP_NOT_ALLOWED));

        ResponseEntity<Map<String, Object>> resp = controller.bulkShip(List.of(ID_KO, ID_OK));

        assertThat(resp.getBody()).containsEntry("succeeded", 1).containsEntry("failed", 1);
        assertThat(errorsOf(resp)).containsExactly(ID_KO + ": " + OrderErrorCode.ORDER_SHIP_NOT_ALLOWED.of("es"));
    }

    @Test
    void anEmptyBatchDoesNotFailAndTouchesNothingInTheUseCase() {
        ResponseEntity<Map<String, Object>> resp = controller.bulkCancel(List.of());

        assertThat(resp.getBody()).containsEntry("succeeded", 0).containsEntry("failed", 0);
        assertThat(errorsOf(resp)).isEmpty();
    }

    @Test
    void eachBulkActionUsesItsOwnTransition() {
        Order order = Order.builder().build();
        when(orderUseCase.forwardOrder(ID_OK)).thenReturn(order);
        when(orderUseCase.deliverOrder(ID_OK)).thenReturn(order);
        when(orderUseCase.refundOrder(ID_OK)).thenReturn(order);
        when(orderUseCase.cancelOrder(ID_OK)).thenReturn(order);

        controller.bulkForward(List.of(ID_OK));
        controller.bulkDeliver(List.of(ID_OK));
        controller.bulkRefund(List.of(ID_OK));
        controller.bulkCancel(List.of(ID_OK));

        verify(orderUseCase).forwardOrder(ID_OK);
        verify(orderUseCase).deliverOrder(ID_OK);
        verify(orderUseCase).refundOrder(ID_OK);
        verify(orderUseCase).cancelOrder(ID_OK);
    }

    @Test
    void aMissingOrderInABatchIsReportedAsErrorForThatIdWithoutFailingTheCall() {
        when(orderUseCase.deliverOrder(ID_KO)).thenThrow(new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));

        ResponseEntity<Map<String, Object>> resp = controller.bulkDeliver(List.of(ID_KO));

        assertThat(resp.getBody()).containsEntry("succeeded", 0).containsEntry("failed", 1);
        assertThat(errorsOf(resp)).containsExactly(ID_KO + ": " + OrderErrorCode.ORDER_NOT_FOUND.of("es"));
    }

    @SuppressWarnings("unchecked")
    private static List<String> errorsOf(ResponseEntity<Map<String, Object>> resp) {
        assertThat(resp.getBody()).isNotNull();
        return (List<String>) resp.getBody().get("errors");
    }

    @Test
    void anExorbitantSizeIsTrimmedToTheCap() {
        when(orderUseCase.pageAdminOrders(any(), any(), any(), eq(0), eq(PageSizeLimit.MAX)))
                .thenReturn(new OrderUseCase.OrderPage(List.of(), 0, PageSizeLimit.MAX, 0L));
        when(adminOrderMapper.toRows(anyList())).thenReturn(List.of());

        controller.list(null, null, null, null, null, null, null, null, 0, 100_000);

        verify(orderUseCase).pageAdminOrders(any(), any(), any(), eq(0), eq(PageSizeLimit.MAX));
    }
}
