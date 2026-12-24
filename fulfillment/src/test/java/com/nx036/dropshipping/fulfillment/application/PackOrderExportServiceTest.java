package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.PackOrderPlan;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.PackOrderRow;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.PackServiceType;
import com.nx036.dropshipping.fulfillment.domain.enums.PackWarehouse;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseItemEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.PackOrderRegistrationRepository;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentItemEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PackOrderExportServiceTest {

    @Mock
    SupplierPurchaseService purchaseService;
    @Mock
    OrderRepository orderRepository;
    @Mock
    PackOrderRegistrationRepository registrationRepository;
    @Mock
    OrderShipmentRepository shipmentRepository;
    @Mock
    OrderShipmentItemRepository shipmentItemRepository;

    @InjectMocks
    PackOrderExportService service;

    private static final UUID ORDER_ID = UUID.randomUUID();

    private static Order order(String tracking) {
        return Order.builder().id(ORDER_ID).orderNumber("NX-100").trackingNumber(tracking).build();
    }

    private static SupplierPurchaseEntity purchase(String domestic) {
        return SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).warehouseCode("CNCHASHAN").domesticTracking(domestic)
                .build();
    }

    @Test
    void aSingleParcelIsRepackedWithoutNote() {
        // «更换包装» no admite observaciones: mandarlas invalidaría la fila entera.
        when(purchaseService.exportQueue()).thenReturn(List.of(purchase("SF123")));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));

        PackOrderPlan plan = service.plan();

        assertThat(plan.issues()).isEmpty();
        assertThat(plan.rows()).hasSize(1);
        PackOrderRow row = plan.rows().get(0);
        assertThat(row.service()).isEqualTo(PackServiceType.REPACKAGING);
        assertThat(row.service().code()).isEqualTo("更换包装");
        assertThat(row.remarks()).isEmpty();
        assertThat(row.removeInnerItems()).isTrue();
    }

    @Test
    void severalParcelsOfTheSameOrderAreConsolidatedUnderOneYt() {
        when(purchaseService.exportQueue()).thenReturn(List.of(purchase("SF123"), purchase("JT456")));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).hasSize(1);
        PackOrderRow row = plan.rows().get(0);
        assertThat(row.service()).isEqualTo(PackServiceType.CONSOLIDATE);
        assertThat(row.domesticNumbers()).containsExactly("SF123", "JT456");
        assertThat(row.ytNumbers()).containsExactly("YT999");
    }

    @Test
    void withoutDomesticTrackingItIsNotExportedAndTheReasonIsGiven() {
        when(purchaseService.exportQueue()).thenReturn(List.of(purchase(null)));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).isEmpty();
        assertThat(plan.issues()).singleElement()
                .satisfies(i -> assertThat(i.reason()).contains("seguimiento nacional"));
    }

    @Test
    void detectsSwappedNumbersBetweenDomesticAndYt() {
        // Causa real del OMS: «the domestic tracking number and the YT tracking number are registered
        // in the wrong positions».
        when(purchaseService.exportQueue()).thenReturn(List.of(purchase("YT888")));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).isEmpty();
        assertThat(plan.issues()).singleElement().satisfies(i -> assertThat(i.reason()).contains("campos cruzados"));
    }

    @Test
    void withoutInternationalWaybillThereIsNoYtNumberToRegister() {
        when(purchaseService.exportQueue()).thenReturn(List.of(purchase("SF123")));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order(null)));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).isEmpty();
        assertThat(plan.issues()).singleElement().satisfies(i -> assertThat(i.reason()).contains("no tiene número YT"));
    }

    @Test
    void anAlreadyRepackedPurchaseIsNotUploadedAgain() {
        SupplierPurchaseEntity alreadyDone = purchase("SF123");
        alreadyDone.setPackOrderNo("PK-1");
        when(purchaseService.exportQueue()).thenReturn(List.of(alreadyDone));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).isEmpty();
        assertThat(plan.issues()).singleElement().satisfies(i -> assertThat(i.reason()).contains("duplicado"));
    }

    @Test
    void cancelledPurchasesDoNotCountAsParcels() {
        SupplierPurchaseEntity viva = purchase("SF123");
        SupplierPurchaseEntity dead = purchase("JT456");
        dead.setStatus(SupplierPurchaseStatus.CANCELLED);
        when(purchaseService.exportQueue()).thenReturn(List.of(viva, dead));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).hasSize(1);
        // Un solo bulto real: consolidar habría costado 3 CNY de más por pedido.
        assertThat(plan.rows().get(0).service()).isEqualTo(PackServiceType.REPACKAGING);
        assertThat(plan.rows().get(0).domesticNumbers()).containsExactly("SF123");
    }

    @Test
    void fileHasTheExactHeaderOfTheOfficialTemplate() throws IOException {
        PackOrderRow row = new PackOrderRow(PackServiceType.CONSOLIDATE, "CNCHASHAN", List.of("SF123", "JT456"),
                List.of("YT999"), false, false, true, "Consolidar");

        byte[] xls = service.toXls(List.of(row));

        try (Workbook wb = new HSSFWorkbook(new ByteArrayInputStream(xls))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getSheetName()).isEqualTo("订单批量上传");
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("服务类型/Service Type");
            assertThat(sheet.getRow(0).getCell(1).getStringCellValue()).isEqualTo("仓库/Warehouse");
            assertThat(sheet.getRow(0).getCell(2).getStringCellValue()).startsWith("国内单号/Domestic No.");
            assertThat(sheet.getRow(0).getCell(3).getStringCellValue()).startsWith("YT单号/Tracking No.");

            // Varios números en UNA celda separados por salto de línea, como pide la plantilla.
            assertThat(sheet.getRow(1).getCell(2).getStringCellValue()).isEqualTo("SF123\nJT456");
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("多个快递一个YT单");
            // «1» pide el servicio; NO pedirlo se escribe con la celda vacía, como hace la propia
            // plantilla en sus ejemplos. Un «0» no se comporta como un «no» y cuesta 0,5 CNY/pieza.
            assertThat(sheet.getRow(1).getCell(4).getStringCellValue()).isEmpty();
            assertThat(sheet.getRow(1).getCell(5).getStringCellValue()).isEmpty();
            assertThat(sheet.getRow(1).getCell(6).getStringCellValue()).isEqualTo("1");
        }
    }

    @Test
    void testWarehouseRejectsOrdersAndWarnsBeforeGeneratingTheFile() {
        // Comprobado contra el OMS el 8-ago-2026: TESTSTORE sale en los filtros pero al importar
        // devuelve «Warehouse does not exist» y tumba el fichero ENTERO, no solo esa fila.
        SupplierPurchaseEntity p = purchase("SF123");
        p.setWarehouseCode("TESTSTORE");
        when(purchaseService.exportQueue()).thenReturn(List.of(p));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).isEmpty();
        assertThat(plan.issues()).singleElement()
                .satisfies(i -> assertThat(i.reason()).contains("no admite órdenes de re-empaquetado"));
    }

    @Test
    void onlyWarehousesWithPhysicalAddressCanImport() {
        assertThat(PackWarehouse.CNCHASHAN.usableForImport()).isTrue();
        assertThat(PackWarehouse.CNJIASHAN.usableForImport()).isTrue();
        assertThat(PackWarehouse.TESTSTORE.usableForImport()).isFalse();
        // Un código desconocido cae en Dongguan en vez de reventar: mejor el almacén de referencia
        // que un fichero sin generar.
        assertThat(PackWarehouse.fromCode("loquesea")).isEqualTo(PackWarehouse.CNCHASHAN);
        assertThat(PackWarehouse.CNCHASHAN.consignee("CNHC459832")).isEqualTo("云途CNHC459832");
        assertThat(PackWarehouse.CNCHASHAN.fullAddress("CNHC459832")).endsWith("CNHC459832");
    }

    @Test
    void serviceIsChosenByParcelCountAndEachHasItsRate() {
        assertThat(PackServiceType.forIncomingParcels(1)).isEqualTo(PackServiceType.REPACKAGING);
        assertThat(PackServiceType.forIncomingParcels(3)).isEqualTo(PackServiceType.CONSOLIDATE);
        assertThat(PackServiceType.REPACKAGING.priceCnyCents()).isEqualTo(200L);
        assertThat(PackServiceType.CONSOLIDATE.priceCnyCents()).isEqualTo(500L);
        // Solo etiquetar no admite ni valor añadido ni nota (hoja «服务类型» de la plantilla).
        assertThat(PackServiceType.LABEL_ONLY.allowsValueAdded()).isFalse();
        assertThat(PackServiceType.LABEL_ONLY.allowsRemarks()).isFalse();
        assertThat(PackServiceType.REPACKAGING.allowsRemarks()).isFalse();
        assertThat(PackServiceType.CUSTOM.allowsRemarks()).isTrue();
    }

    @Test
    void anOrderRegisteredViaApiDoesNotReturnToTheManualFile() {
        // Si el .xls lo incluyera, el almacén rechazaría el YT duplicado y el fichero entero se perdería por
        // esa fila: los demás pedidos se quedarían sin registrar corriendo hacia los 30 días.
        when(purchaseService.exportQueue()).thenReturn(List.of(purchase("SF123")));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));
        PackOrderRegistrationEntity registered = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.REGISTERED).build();
        when(registrationRepository.findByOrderIdIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(registered));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).isEmpty();
        assertThat(plan.issues()).singleElement()
                .satisfies(i -> assertThat(i.reason()).contains("Ya registrado por API"));
    }

    @Test
    void aFailedRegistrationDoesNotBlockTheManualFallback() {
        // Mientras la API no lo haya conseguido, el .xls sigue siendo la salida: el bulto no puede quedarse
        // sin orden por un fallo de la integración.
        when(purchaseService.exportQueue()).thenReturn(List.of(purchase("SF123")));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));
        PackOrderRegistrationEntity failed = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.FAILED).build();
        when(registrationRepository.findByOrderIdIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(failed));

        assertThat(service.plan().rows()).hasSize(1);
    }

    @Test
    void readingForTheApiDoesNotExcludeRegistrationsButValidatesThem() {
        when(purchaseService.exportQueue()).thenReturn(List.of(purchase("SF123")));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));

        PackOrderExportService.Readiness readiness = service.readiness();

        assertThat(readiness.ready()).singleElement()
                .satisfies(r -> assertThat(r.rows().get(0).ytNumbers()).containsExactly("YT999"));
        assertThat(readiness.issues()).isEmpty();
    }

    // ---------------------------------------------------------------------------------------------
    // Pedidos repartidos en varios bultos: un pedido de almacén por grupo de salida.
    // ---------------------------------------------------------------------------------------------

    private static final UUID LINE_X = UUID.randomUUID();
    private static final UUID LINE_Y = UUID.randomUUID();

    private static Order orderWithLines() {
        return Order.builder().id(ORDER_ID).orderNumber("NX-100").trackingNumber("YT1")
                .items(List.of(OrderItem.builder().id(LINE_X).skuSnapshot("SKU-X").quantity(3).build(),
                        OrderItem.builder().id(LINE_Y).skuSnapshot("SKU-Y").quantity(4).build()))
                .build();
    }

    private static OrderShipmentEntity bulto(int n, String yt) {
        return OrderShipmentEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID).sequenceNo(n).trackingNumber(yt)
                .build();
    }

    private static OrderShipmentItemEntity contenido(OrderShipmentEntity parcel, UUID linea, int units) {
        return OrderShipmentItemEntity.builder().shipmentId(parcel.getId()).orderItemId(linea).quantity(units).build();
    }

    /** Declara qué línea y cuántas unidades cubre cada compra (lo comprado al proveedor). */
    private void purchaseCovers(SupplierPurchaseEntity purchase, UUID linea, int units) {
        when(purchaseService.itemsOf(purchase.getId())).thenReturn(List.of(SupplierPurchaseItemEntity.builder()
                .purchaseId(purchase.getId()).orderItemId(linea).quantity(units).build()));
    }

    private void splitIntoParcels(List<OrderShipmentEntity> parcels, OrderShipmentItemEntity... contents) {
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID)).thenReturn(parcels);
        // lenient: algunos pedidos se descartan antes de leer el contenido de los bultos.
        lenient().when(shipmentItemRepository.findByShipmentIdIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(contents));
    }

    @Test
    void aSupplierSplitAcrossThreeWaybillsIsRegisteredAsSplitWithContentsNote() {
        SupplierPurchaseEntity x = purchase("SF1");
        purchaseCovers(x, LINE_X, 3);
        OrderShipmentEntity b1 = bulto(1, "YT1");
        OrderShipmentEntity b2 = bulto(2, "YT2");
        OrderShipmentEntity b3 = bulto(3, "YT3");
        splitIntoParcels(List.of(b1, b2, b3), contenido(b1, LINE_X, 1), contenido(b2, LINE_X, 1),
                contenido(b3, LINE_X, 1));
        when(purchaseService.exportQueue()).thenReturn(List.of(x));
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(x));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderWithLines()));

        PackOrderPlan plan = service.plan();

        assertThat(plan.issues()).isEmpty();
        assertThat(plan.rows()).singleElement().satisfies(row -> {
            assertThat(row.service()).isEqualTo(PackServiceType.SPLIT);
            assertThat(row.ytNumbers()).containsExactly("YT1", "YT2", "YT3");
            assertThat(row.domesticNumbers()).containsExactly("SF1");
            assertThat(row.remarks()).isEqualTo("YT1: SKU-X×1; YT2: SKU-X×1; YT3: SKU-X×1");
        });
    }

    @Test
    void aSplitSupplierAndAnotherAloneAreTwoWarehouseOrdersEachGroupNumbered() {
        SupplierPurchaseEntity x = purchase("SF1");
        SupplierPurchaseEntity y = purchase("JT2");
        purchaseCovers(x, LINE_X, 3);
        purchaseCovers(y, LINE_Y, 4);
        OrderShipmentEntity b1 = bulto(1, "YT1");
        OrderShipmentEntity b2 = bulto(2, "YT2");
        OrderShipmentEntity b3 = bulto(3, "YT3");
        splitIntoParcels(List.of(b1, b2, b3), contenido(b1, LINE_X, 2), contenido(b2, LINE_X, 1),
                contenido(b3, LINE_Y, 4));
        when(purchaseService.exportQueue()).thenReturn(List.of(x, y));
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(x, y));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderWithLines()));

        PackOrderExportService.Readiness readiness = service.readiness();

        assertThat(readiness.issues()).isEmpty();
        PackOrderExportService.ReadyOrder ready = readiness.ready().get(0);
        assertThat(ready.groups()).extracting(PackOrderExportService.ReadyGroup::group).containsExactly(1, 2);
        assertThat(ready.rows()).extracting(PackOrderRow::service).containsExactly(PackServiceType.SPLIT,
                PackServiceType.REPACKAGING);
        assertThat(ready.rows().get(1).ytNumbers()).containsExactly("YT3");
        // El reempaquetado no admite nota: mandarla invalidaría la fila.
        assertThat(ready.rows().get(1).remarks()).isEmpty();
        // El .xls exporta una fila por grupo y marca como exportadas SOLO las compras de esas filas.
        PackOrderPlan plan = service.plan();
        assertThat(plan.rows()).hasSize(2);
        assertThat(plan.orderIds()).containsExactly(ORDER_ID);
        assertThat(plan.purchaseIds()).containsExactlyInAnyOrder(x.getId(), y.getId());
    }

    @Test
    void twoSuppliersOnOneWaybillAreStillConsolidatedEvenIfOrderHasOtherParcels() {
        SupplierPurchaseEntity x = purchase("SF1");
        SupplierPurchaseEntity y = purchase("JT2");
        SupplierPurchaseEntity z = purchase("ZT3");
        UUID lineZ = UUID.randomUUID();
        purchaseCovers(x, LINE_X, 3);
        purchaseCovers(y, LINE_Y, 4);
        purchaseCovers(z, lineZ, 2);
        OrderShipmentEntity b1 = bulto(1, "YT1");
        OrderShipmentEntity b2 = bulto(2, "YT2");
        splitIntoParcels(List.of(b1, b2), contenido(b1, LINE_X, 3), contenido(b1, LINE_Y, 4), contenido(b2, lineZ, 2));
        when(purchaseService.exportQueue()).thenReturn(List.of(x, y, z));
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(x, y, z));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderWithLines()));

        PackOrderExportService.ReadyOrder ready = service.readiness().ready().get(0);

        assertThat(ready.rows()).extracting(PackOrderRow::service).containsExactly(PackServiceType.CONSOLIDATE,
                PackServiceType.REPACKAGING);
        assertThat(ready.rows().get(0).domesticNumbers()).containsExactly("SF1", "JT2");
        assertThat(ready.rows().get(0).remarks()).isEqualTo("Consolidar en un solo envío");
    }

    @Test
    void severalSuppliersOnSeveralWaybillsAreNotAutoRegisteredAndAdminIsAlerted() {
        // Qué se rompería: el almacén no tiene «varios paquetes a varias YT»; registrarlo como consolidado o
        // como división mandaría un reparto falso y la mercancía saldría en la guía equivocada.
        SupplierPurchaseEntity x = purchase("SF1");
        SupplierPurchaseEntity y = purchase("JT2");
        purchaseCovers(x, LINE_X, 3);
        purchaseCovers(y, LINE_Y, 4);
        OrderShipmentEntity b1 = bulto(1, "YT1");
        OrderShipmentEntity b2 = bulto(2, "YT2");
        splitIntoParcels(List.of(b1, b2), contenido(b1, LINE_X, 2), contenido(b2, LINE_X, 1), contenido(b2, LINE_Y, 4));
        when(purchaseService.exportQueue()).thenReturn(List.of(x, y));
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(x, y));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderWithLines()));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).isEmpty();
        assertThat(service.readiness().ready()).isEmpty();
        assertThat(plan.issues()).singleElement().satisfies(
                i -> assertThat(i.reason()).contains("varios paquetes a varias YT").contains("YT1").contains("YT2"));
    }

    @Test
    void ifParcelsDoNotCoverAllPurchasedNoSplitIsInvented() {
        // Un pedido antiguo, o con una guía sin emitir tras un fallo a mitad: no se sabe qué va en cada YT.
        SupplierPurchaseEntity x = purchase("SF1");
        purchaseCovers(x, LINE_X, 3);
        OrderShipmentEntity b1 = bulto(1, "YT1");
        OrderShipmentEntity b2 = bulto(2, "YT2");
        splitIntoParcels(List.of(b1, b2), contenido(b1, LINE_X, 1));
        when(purchaseService.exportQueue()).thenReturn(List.of(x));
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(x));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderWithLines()));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).isEmpty();
        assertThat(plan.issues()).singleElement()
                .satisfies(i -> assertThat(i.reason()).contains("no cubren todo lo comprado"));
    }

    @Test
    void aParcelWithoutYtWaybillBlocksOnlyItsGroup() {
        SupplierPurchaseEntity x = purchase("SF1");
        SupplierPurchaseEntity y = purchase("JT2");
        purchaseCovers(x, LINE_X, 3);
        purchaseCovers(y, LINE_Y, 4);
        OrderShipmentEntity b1 = bulto(1, null);
        OrderShipmentEntity b2 = bulto(2, "YT2");
        splitIntoParcels(List.of(b1, b2), contenido(b1, LINE_X, 3), contenido(b2, LINE_Y, 4));
        when(purchaseService.exportQueue()).thenReturn(List.of(x, y));
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(x, y));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderWithLines()));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).singleElement().satisfies(r -> assertThat(r.ytNumbers()).containsExactly("YT2"));
        assertThat(plan.issues()).singleElement().satisfies(i -> assertThat(i.reason()).contains("El bulto 1"));
    }

    @Test
    void aRegisteredGroupDoesNotReturnButTheOtherDoes() {
        // X (grupo 1) ya salió de la cola porque se registró; queda Y, que sigue siendo el grupo 2: la
        // numeración se calcula con TODAS las compras del pedido y no cambia porque una ya esté hecha.
        SupplierPurchaseEntity x = purchase("SF1");
        x.setPackOrderNo("OC-1");
        SupplierPurchaseEntity y = purchase("JT2");
        purchaseCovers(x, LINE_X, 3);
        purchaseCovers(y, LINE_Y, 4);
        OrderShipmentEntity b1 = bulto(1, "YT1");
        OrderShipmentEntity b2 = bulto(2, "YT2");
        splitIntoParcels(List.of(b1, b2), contenido(b1, LINE_X, 3), contenido(b2, LINE_Y, 4));
        when(purchaseService.exportQueue()).thenReturn(List.of(y));
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(x, y));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderWithLines()));

        PackOrderExportService.Readiness readiness = service.readiness();

        assertThat(readiness.issues()).isEmpty();
        assertThat(readiness.ready().get(0).groups()).singleElement().satisfies(g -> {
            assertThat(g.group()).isEqualTo(2);
            assertThat(g.row().ytNumbers()).containsExactly("YT2");
        });
    }

    @Test
    void aGroupRegisteredViaApiIsExcludedFromTheFileButNotTheOtherGroup() {
        SupplierPurchaseEntity x = purchase("SF1");
        SupplierPurchaseEntity y = purchase("JT2");
        purchaseCovers(x, LINE_X, 3);
        purchaseCovers(y, LINE_Y, 4);
        OrderShipmentEntity b1 = bulto(1, "YT1");
        OrderShipmentEntity b2 = bulto(2, "YT2");
        splitIntoParcels(List.of(b1, b2), contenido(b1, LINE_X, 3), contenido(b2, LINE_Y, 4));
        when(purchaseService.exportQueue()).thenReturn(List.of(x, y));
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(x, y));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderWithLines()));
        PackOrderRegistrationEntity group2 = PackOrderRegistrationEntity.builder().orderId(ORDER_ID).dispatchGroup(2)
                .status(PackOrderRegistrationStatus.REGISTERED).build();
        when(registrationRepository.findByOrderIdIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(group2));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).singleElement().satisfies(r -> assertThat(r.ytNumbers()).containsExactly("YT1"));
        assertThat(plan.issues()).singleElement()
                .satisfies(i -> assertThat(i.reason()).contains("Ya registrado por API"));
    }

    @Test
    void aSplitOrderOfAnotherCarrierDoesNotBelongToThisFile() {
        SupplierPurchaseEntity x = purchase("SF1");
        OrderShipmentEntity b1 = bulto(1, "4PX1");
        OrderShipmentEntity b2 = bulto(2, "4PX2");
        splitIntoParcels(List.of(b1, b2));
        Order order = orderWithLines();
        order.setShippingCarrier("4PX");
        when(purchaseService.exportQueue()).thenReturn(List.of(x));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).isEmpty();
        assertThat(plan.issues()).singleElement().satisfies(i -> assertThat(i.reason()).contains("viaja con 4PX"));
    }

    @Test
    void aSplitOrderWithAllPurchasesCancelledHasNothingToRegister() {
        SupplierPurchaseEntity x = purchase("SF1");
        x.setStatus(SupplierPurchaseStatus.CANCELLED);
        splitIntoParcels(List.of(bulto(1, "YT1"), bulto(2, "YT2")));
        when(purchaseService.exportQueue()).thenReturn(List.of(x));
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(x));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderWithLines()));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).isEmpty();
        assertThat(plan.issues()).singleElement().satisfies(i -> assertThat(i.reason()).contains("canceladas"));
    }

    @Test
    void withOneStoredParcelTheOrderIsHandledAsUsualWithItsWaybill() {
        // Los pedidos de un bulto no cambian: la guía es la del pedido y no se mira el reparto.
        when(purchaseService.exportQueue()).thenReturn(List.of(purchase("SF1"), purchase("JT2")));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order("YT999")));
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID)).thenReturn(List.of(bulto(1, "YT999")));

        PackOrderPlan plan = service.plan();

        assertThat(plan.rows()).singleElement().satisfies(r -> {
            assertThat(r.service()).isEqualTo(PackServiceType.CONSOLIDATE);
            assertThat(r.ytNumbers()).containsExactly("YT999");
        });
        org.mockito.Mockito.verifyNoInteractions(shipmentItemRepository);
    }
}
