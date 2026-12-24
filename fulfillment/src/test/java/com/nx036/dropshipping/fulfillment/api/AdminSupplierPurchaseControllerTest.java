package com.nx036.dropshipping.fulfillment.api;

import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.fulfillment.api.controller.AdminSupplierPurchaseController;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminPackOrderCancelDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminPurchaseBoughtDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.out.AdminSupplierPurchaseDtoOut;
import com.nx036.dropshipping.fulfillment.api.dto.out.PackOrderRegistrationDtoOut;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El pedido avanza solo cuando toda su mercancía está comprada.
 *
 * <p>Ese salto era manual y en otra pantalla. Olvidarlo dejaba al cliente viendo «pagado» con el
 * pedido ya comprado y en camino, y de paso el fichero de re-empaquetado no se activaba nunca,
 * porque la guía internacional solo se emite sobre pedidos despachados.
 */
@ExtendWith(MockitoExtension.class)
class AdminSupplierPurchaseControllerTest {

    @Mock
    private SupplierPurchaseService purchaseService;
    @Mock
    private PackOrderExportService packOrderExportService;
    @Mock
    private CurrencyRateService currencyRateService;
    @Mock
    private OrderUseCase orderUseCase;
    @Mock
    private YunfulfillmentPackOrderService packOrderRegistrationService;

    @InjectMocks
    private AdminSupplierPurchaseController controller;

    private static final UUID PURCHASE_ID = UUID.randomUUID();
    private static final UUID ORDER_ID = UUID.randomUUID();
    private static final UUID COMPRADOR = UUID.randomUUID();

    private SupplierPurchaseEntity purchase;

    @BeforeEach
    void setUp() {
        purchase = SupplierPurchaseEntity.builder().id(PURCHASE_ID).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.PURCHASED).build();
        lenient().when(purchaseService.markPurchased(eq(PURCHASE_ID), any(), any(), any())).thenReturn(purchase);
        // La recarga no es lo que se prueba aquí: sin vistas, el controlador devuelve la proyección
        // mínima y el test se centra en el despacho.
        lenient().when(purchaseService.viewsForOrder(ORDER_ID)).thenReturn(List.of());
    }

    private void markPurchased() {
        controller.bought(PURCHASE_ID, new AdminPurchaseBoughtDtoIn());
    }

    @Test
    @DisplayName("con toda la mercancía comprada, el pedido pasa a enviado a proveedor")
    void dispatchesWhenEverythingIsPurchased() {
        when(purchaseService.allPurchased(ORDER_ID)).thenReturn(true);

        markPurchased();

        verify(orderUseCase).forwardOrder(ORDER_ID);
    }

    @Test
    @DisplayName("si queda mercancía por comprar, el pedido no se despacha")
    void doesNotDispatchWithPendingPurchases() {
        // Un pedido de dos proveedores donde solo se ha comprado a uno no está enviado a nadie.
        when(purchaseService.allPurchased(ORDER_ID)).thenReturn(false);

        markPurchased();

        verify(orderUseCase, never()).forwardOrder(any());
    }

    @Test
    @DisplayName("un fallo al despachar no tumba el registro de la compra")
    void aDispatchFailureDoesNotPropagate() {
        // La compra ya está guardada cuando se intenta el despacho. Propagar aquí le devolvería un
        // error al admin por algo que sí se hizo, y le llevaría a repetir la operación.
        when(purchaseService.allPurchased(ORDER_ID)).thenReturn(true);
        when(orderUseCase.forwardOrder(ORDER_ID)).thenThrow(new IllegalStateException("estado no válido"));

        assertThatCode(this::markPurchased).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("reabrir delega en el servicio y devuelve la compra en «Por comprar»")
    void reopeningReturnsThePurchaseToPending() {
        SupplierPurchaseEntity reopened = SupplierPurchaseEntity.builder().id(PURCHASE_ID).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.PENDING).build();
        when(purchaseService.reopen(PURCHASE_ID)).thenReturn(reopened);

        ResponseEntity<AdminSupplierPurchaseDtoOut> reply = controller.reopen(PURCHASE_ID);

        assertThat(reply.getStatusCode().value()).isEqualTo(200);
        assertThat(reply.getBody()).isNotNull();
        assertThat(reply.getBody().getStatus()).isEqualTo("PENDING");
        verify(purchaseService).reopen(PURCHASE_ID);
    }

    @Test
    @DisplayName("cancelar la compra cancela el pedido y la respuesta ya lo dice cancelado")
    void cancellingThePurchaseCancelsTheOrder() {
        // Regla del titular (5-dic-2026): la compra es la de todo el pedido, así que cancelarla cancela el
        // pedido y lo reembolsa. Antes solo se anulaba la compra y el pedido seguía «Pagado» y cobrado.
        SupplierPurchaseEntity cancelled = SupplierPurchaseEntity.builder().id(PURCHASE_ID).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.CANCELLED).warehouseCode("CNCHASHAN").build();
        Order order = Order.builder().status(OrderStatus.CANCELLED).build();
        order.setId(ORDER_ID);
        when(orderUseCase.cancelOrderFromPurchase(PURCHASE_ID, "de prueba")).thenReturn(order);
        when(purchaseService.viewsForOrder(ORDER_ID))
                .thenReturn(List.of(new SupplierPurchaseService.PurchaseView(cancelled, "NX-1", null, 1, "Proveedor",
                        List.of(), List.of(), "USD", "CANCELLED", null)));

        ResponseEntity<AdminSupplierPurchaseDtoOut> reply = controller.cancel(PURCHASE_ID, "de prueba");

        assertThat(reply.getBody()).isNotNull();
        assertThat(reply.getBody().getStatus()).isEqualTo("CANCELLED");
        assertThat(reply.getBody().getOrderStatus()).isEqualTo("CANCELLED");
        verify(purchaseService, never()).cancel(any(), any());
    }

    @Test
    @DisplayName("cada línea de la compra trae la variante en el texto de 1688 y su SKU, además de la traducida")
    void thePurchaseLineCarriesTheVariantAs1688WritesIt() {
        // Con solo la traducción («Caja de acero, esfera verde») había que adivinar qué fila de la ficha
        // china comprar; elegir la de al lado es servir otro artículo (PRE, 5-dic-2026).
        SupplierPurchaseEntity purchase = SupplierPurchaseEntity.builder().id(PURCHASE_ID).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.PENDING).warehouseCode("CNCHASHAN").build();
        OrderItem linea = OrderItem.builder().id(UUID.randomUUID()).titleSnapshot("Reloj de cuarzo").quantity(1)
                .variantName("Caja de acero, esfera verde").variantNameZh("A56银刚绿面【仿机械】").supplierSkuId("5484012574012")
                .build();
        when(purchaseService.viewsForOrder(ORDER_ID))
                .thenReturn(List.of(new SupplierPurchaseService.PurchaseView(purchase, "NX-1", null, 1, "Proveedor",
                        List.of(linea), List.of(1), "USD", "PAID",
                        new SupplierPurchaseService.Buyer(COMPRADOR, "Ana Ruiz", "ana@test.es", 3))));

        List<AdminSupplierPurchaseDtoOut> purchases = controller.forOrder(ORDER_ID).getBody();
        assertThat(purchases).first().satisfies(c -> {
            assertThat(c.getBuyerId()).isEqualTo(COMPRADOR);
            assertThat(c.getBuyerName()).isEqualTo("Ana Ruiz");
            assertThat(c.getBuyerEmail()).isEqualTo("ana@test.es");
            assertThat(c.getBuyerPurchases()).isEqualTo(3);
        });

        assertThat(purchases).hasSize(1);
        AdminSupplierPurchaseDtoOut.Line dto = purchases.get(0).getItems().get(0);
        assertThat(dto.getVariantName()).isEqualTo("Caja de acero, esfera verde");
        assertThat(dto.getVariantNameZh()).isEqualTo("A56银刚绿面【仿机械】");
        assertThat(dto.getSupplierSkuId()).isEqualTo("5484012574012");
    }

    @Test
    @DisplayName("la compra registrada trae mercancía, envío y total formateados, y la diferencia es solo de mercancía")
    void thePurchaseReturnsGoodsShippingAndTotalSeparately() {
        // El panel solo enseñaba catálogo, total y una diferencia que restaba el catálogo de mercancía MÁS
        // envío: dos relojes con cupón salían «+¥3,00» habiendo pagado 2,00 de menos (PRE, 6-dic-2026).
        SupplierPurchaseEntity purchase = SupplierPurchaseEntity.builder().id(PURCHASE_ID).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.PURCHASED).warehouseCode("CNCHASHAN").purchaseRef("3316615862170045179")
                .costCnyCents(1_300L).shippingCnyCents(500L).build();
        OrderItem clock = OrderItem.builder().id(UUID.randomUUID()).titleSnapshot("Reloj").costCnyCents(750L)
                .costCents(100).unitPriceCents(300).quantity(2).build();
        when(purchaseService.viewsForOrder(ORDER_ID))
                .thenReturn(List.of(new SupplierPurchaseService.PurchaseView(purchase, "NX-1", null, 1, "Proveedor",
                        List.of(clock), List.of(2), "USD", "PAID", null)));
        when(currencyRateService.formatDisplay(any(java.math.BigDecimal.class), org.mockito.ArgumentMatchers.eq("CNY")))
                .thenAnswer(inv -> "¥" + ((java.math.BigDecimal) inv.getArgument(0)).toPlainString());

        AdminSupplierPurchaseDtoOut dto = controller.forOrder(ORDER_ID).getBody().get(0);

        assertThat(dto.getPurchaseRef()).isEqualTo("3316615862170045179");
        assertThat(dto.getCostCnyFormatted()).isEqualTo("¥13.00");
        assertThat(dto.getShippingCnyFormatted()).isEqualTo("¥5.00");
        assertThat(dto.getRealCostCnyFormatted()).isEqualTo("¥18.00");
        assertThat(dto.getExpectedCostCnyFormatted()).isEqualTo("¥15.00");
        assertThat(dto.getCostVarianceCnyFormatted()).isEqualTo("−¥2.00");
        assertThat(dto.isOverBudget()).isFalse();
    }

    @Test
    @DisplayName("sin registro en el almacén, consultar el pedido responde 204")
    void withoutRegistrationRespondsWith204() {
        when(packOrderRegistrationService.find(ORDER_ID)).thenReturn(Optional.empty());

        assertThat(controller.packOrder(ORDER_ID).getStatusCode().value()).isEqualTo(204);
    }

    @Test
    @DisplayName("el registro fallido sale con su motivo y marcado como que pide atención")
    void theFailedRegistrationCarriesTheErrorAndAsksForAttention() {
        PackOrderRegistrationEntity r = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.FAILED).lastError("[40001] YT重复").attempts(2).build();
        when(packOrderRegistrationService.find(ORDER_ID)).thenReturn(Optional.of(r));
        when(packOrderRegistrationService.needsAttention(r)).thenReturn(true);

        PackOrderRegistrationDtoOut dto = controller.packOrder(ORDER_ID).getBody();

        assertThat(dto.getStatus()).isEqualTo("FAILED");
        assertThat(dto.getError()).isEqualTo("[40001] YT重复");
        assertThat(dto.isNeedsAttention()).isTrue();
    }

    @Test
    @DisplayName("enviar devuelve el registro con el order_code y sin pedir atención")
    void sendingReturnsTheRegistration() {
        PackOrderRegistrationEntity r = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.REGISTERED).orderCode("OC-1").build();
        when(packOrderRegistrationService.send(ORDER_ID)).thenReturn(r);

        PackOrderRegistrationDtoOut dto = controller.sendPackOrder(ORDER_ID).getBody();

        assertThat(dto.getOrderCode()).isEqualTo("OC-1");
        assertThat(dto.getStatus()).isEqualTo("REGISTERED");
        assertThat(dto.isNeedsAttention()).isFalse();
    }

    @Test
    @DisplayName("cancelar manda el motivo al servicio y devuelve CANCELLED")
    void cancellingSendsTheReason() {
        PackOrderRegistrationEntity r = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.CANCELLED).cancelReason("error de datos").build();
        when(packOrderRegistrationService.cancel(ORDER_ID, "error de datos")).thenReturn(r);

        PackOrderRegistrationDtoOut dto = controller
                .cancelPackOrder(ORDER_ID, AdminPackOrderCancelDtoIn.builder().reason("error de datos").build())
                .getBody();

        assertThat(dto.getStatus()).isEqualTo("CANCELLED");
        assertThat(dto.getCancelReason()).isEqualTo("error de datos");
    }

    @Test
    @DisplayName("la bandeja pagina, ignora estados desconocidos y lleva días pendiente y número de pedido")
    void theInboxPaginatesAndFilters() {
        PackOrderRegistrationEntity r = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.PENDING).pendingSince(java.time.Instant.now()).build();
        when(packOrderRegistrationService.list(anyCollection(), eq(1), eq(10))).thenReturn(new PageImpl<>(
                List.of(new YunfulfillmentPackOrderService.PackOrderItem(r, "NX-100")), PageRequest.of(1, 10), 11));
        when(packOrderRegistrationService.daysPending(r)).thenReturn(4);
        when(packOrderRegistrationService.needsAttention(r)).thenReturn(true);

        PageResponse<PackOrderRegistrationDtoOut> page = controller
                .packOrders(List.of("pending", "no-existe", " failed "), 1, 10).getBody();

        assertThat(page.items()).singleElement().satisfies(d -> {
            assertThat(d.getOrderNumber()).isEqualTo("NX-100");
            assertThat(d.getDaysPending()).isEqualTo(4);
            assertThat(d.isNeedsAttention()).isTrue();
        });
        ArgumentCaptor<java.util.Collection<PackOrderRegistrationStatus>> filter = ArgumentCaptor
                .forClass(java.util.Collection.class);
        verify(packOrderRegistrationService).list(filter.capture(), eq(1), eq(10));
        assertThat(filter.getValue()).containsExactly(PackOrderRegistrationStatus.PENDING,
                PackOrderRegistrationStatus.FAILED);
    }

    @Test
    @DisplayName("borrar el registro responde 204 y delega en el servicio")
    void deleteTheRegistration() {
        assertThat(controller.resetPackOrder(ORDER_ID).getStatusCode().value()).isEqualTo(204);

        verify(packOrderRegistrationService).reset(ORDER_ID);
    }

    @Test
    @DisplayName("la vista previa del fichero dice si el registro por API está encendido")
    void thePreviewSaysWhetherTheApiIsEnabled() {
        when(packOrderExportService.plan())
                .thenReturn(new PackOrderExportService.PackOrderPlan(List.of(), List.of(), List.of(), List.of()));
        when(packOrderRegistrationService.isEnabled()).thenReturn(true);

        assertThat(controller.packSheetPreview().getBody()).containsEntry("apiRegistrationEnabled", true);
    }
}
