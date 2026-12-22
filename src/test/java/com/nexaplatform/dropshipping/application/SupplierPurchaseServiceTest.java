package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.application.service.GuiasDelPedido;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService.PurchaseView;
import com.nexaplatform.dropshipping.domain.enums.SourcingStage;
import com.nexaplatform.dropshipping.domain.enums.SupplierPurchaseStatus;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.OrderItem;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.SupplierPurchaseItemRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.SupplierPurchaseRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.SupplierPurchaseRepository.FilaDeLaCola;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SupplierPurchaseServiceTest {

    @Mock
    SupplierPurchaseRepository purchaseRepository;
    @Mock
    SupplierPurchaseItemRepository itemRepository;
    @Mock
    ProductRepository productRepository;
    @Mock
    OrderRepository orderRepository;
    @Mock
    GuiasDelPedido guias;

    @InjectMocks
    SupplierPurchaseService service;

    private static final UUID ORDER_ID = UUID.randomUUID();
    private static final UUID SUPPLIER_A = UUID.randomUUID();
    private static final UUID SUPPLIER_B = UUID.randomUUID();

    private void withWarehouse() {
        ReflectionTestUtils.setField(service, "defaultWarehouseCode", "CNCHASHAN");
    }

    private UUID productOf(UUID supplierId) {
        UUID productId = UUID.randomUUID();
        SupplierEntity supplier = new SupplierEntity();
        supplier.setId(supplierId);
        ProductEntity product = new ProductEntity();
        product.setId(productId);
        product.setSupplier(supplier);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        return productId;
    }

    private static OrderItem line(UUID productId, int qty) {
        return OrderItem.builder().id(UUID.randomUUID()).productId(productId).quantity(qty).build();
    }

    private static Order order(List<OrderItem> items) {
        return Order.builder().id(ORDER_ID).orderNumber("NX-1").items(items).build();
    }

    @Test
    void dosLineasDelMismoProveedorSonUnaSolaCompra() {
        withWarehouse();
        UUID product = productOf(SUPPLIER_A);
        UUID otro = productOf(SUPPLIER_A);
        when(purchaseRepository.existsByOrderId(ORDER_ID)).thenReturn(false);
        creaLaCompraAlInsertar();

        service.planPurchases(order(List.of(line(product, 1), line(otro, 2))));

        // Un solo bulto: el proveedor manda un paquete con las dos líneas.
        verify(purchaseRepository, times(1)).insertIfAbsent(eq(ORDER_ID), eq(SUPPLIER_A), any(), any());
        verify(itemRepository, times(2)).save(any());
    }

    @Test
    void dosProveedoresSonDosCompras() {
        withWarehouse();
        UUID deA = productOf(SUPPLIER_A);
        UUID deB = productOf(SUPPLIER_B);
        when(purchaseRepository.existsByOrderId(ORDER_ID)).thenReturn(false);
        creaLaCompraAlInsertar();

        service.planPurchases(order(List.of(line(deA, 1), line(deB, 1))));

        ArgumentCaptor<UUID> proveedores = ArgumentCaptor.forClass(UUID.class);
        verify(purchaseRepository, times(2)).insertIfAbsent(eq(ORDER_ID), proveedores.capture(), eq("CNCHASHAN"),
                any());
        assertThat(proveedores.getAllValues()).containsExactlyInAnyOrder(SUPPLIER_A, SUPPLIER_B);
    }

    /**
     * Qué se rompía en PRO (18-dic-2026): dos confirmaciones del mismo cobro planificaban a la vez y la
     * segunda chocaba con la restricción única (23505), dejando la transacción del cobro en rollback-only.
     * Si otra transacción ya creó la compra, el insertar-si-falta devuelve 0 y NO se tocan sus líneas.
     */
    @Test
    void siOtraTransaccionYaCreoLaCompraNoSeDuplicaNiSeToca() {
        withWarehouse();
        UUID producto = productOf(SUPPLIER_A);
        when(purchaseRepository.existsByOrderId(ORDER_ID)).thenReturn(false);
        when(purchaseRepository.insertIfAbsent(any(), any(), any(), any())).thenReturn(0);

        service.planPurchases(order(List.of(line(producto, 1))));

        verify(purchaseRepository, never()).save(any());
        verifyNoInteractions(itemRepository);
    }

    /** El insertar-si-falta crea la fila (1) y luego se relee con su id, como haría la base. */
    private void creaLaCompraAlInsertar() {
        when(purchaseRepository.insertIfAbsent(any(), any(), any(), any())).thenReturn(1);
        when(purchaseRepository.findByOrderIdAndSupplierId(any(), any())).thenAnswer(inv -> {
            SupplierPurchaseEntity p = new SupplierPurchaseEntity();
            p.setId(UUID.randomUUID());
            p.setOrderId(inv.getArgument(0));
            p.setSupplierId(inv.getArgument(1));
            return Optional.of(p);
        });
    }

    @Test
    void unSegundoWebhookDePagoNoDuplicaLaListaDeLaCompra() {
        when(purchaseRepository.existsByOrderId(ORDER_ID)).thenReturn(true);

        service.planPurchases(order(List.of(line(UUID.randomUUID(), 1))));

        verify(purchaseRepository, never()).save(any());
        verifyNoInteractions(itemRepository);
    }

    @Test
    void unaLineaSinProveedorNoFabricaUnaCompraANadie() {
        withWarehouse();
        UUID huerfano = UUID.randomUUID();
        when(productRepository.findById(huerfano)).thenReturn(Optional.empty());
        when(purchaseRepository.existsByOrderId(ORDER_ID)).thenReturn(false);

        service.planPurchases(order(List.of(line(huerfano, 1))));

        verify(purchaseRepository, never()).save(any());
    }

    @Test
    void sinMercanciaCompradaNoSePuedeEmitirLaGuiaInternacional() {
        when(purchaseRepository.existsByOrderId(ORDER_ID)).thenReturn(true);
        when(purchaseRepository.existsByOrderIdAndStatusIn(eq(ORDER_ID), anyCollection())).thenReturn(true);

        assertThat(service.readyForInternationalShipment(ORDER_ID)).isFalse();
    }

    @Test
    void conTodosLosBultosEnCaminoSePuedeEmitirLaGuia() {
        when(purchaseRepository.existsByOrderId(ORDER_ID)).thenReturn(true);
        when(purchaseRepository.existsByOrderIdAndStatusIn(eq(ORDER_ID), anyCollection())).thenReturn(false);

        assertThat(service.readyForInternationalShipment(ORDER_ID)).isTrue();
    }

    @Test
    void losPedidosAnterioresAEstaFuncionalidadNoSeQuedanBloqueados() {
        // Sin compras registradas su mercancía se gestionó fuera del sistema: bloquearlos ahora
        // congelaría envíos que ya estaban en marcha.
        when(purchaseRepository.existsByOrderId(ORDER_ID)).thenReturn(false);

        assertThat(service.readyForInternationalShipment(ORDER_ID)).isTrue();
        verify(purchaseRepository, never()).existsByOrderIdAndStatusIn(any(), anyCollection());
    }

    @Test
    void registrarLaCompraGuardaElCosteRealYPasaAComprada() {
        UUID id = UUID.randomUUID();
        SupplierPurchaseEntity p = SupplierPurchaseEntity.builder().id(id).status(SupplierPurchaseStatus.PENDING)
                .build();
        when(purchaseRepository.findById(id)).thenReturn(Optional.of(p));
        when(purchaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        SupplierPurchaseEntity out = service.markPurchased(id, "1688-ABC", 3_450L, 800L);

        assertThat(out.getStatus()).isEqualTo(SupplierPurchaseStatus.PURCHASED);
        assertThat(out.getPurchaseRef()).isEqualTo("1688-ABC");
        assertThat(out.getCostCnyCents()).isEqualTo(3_450L);
        assertThat(out.getShippingCnyCents()).isEqualTo(800L);
        assertThat(out.getPurchasedAt()).isNotNull();
    }

    @Test
    void elSeguimientoNacionalSeGuardaSinEspaciosPeroSinCambiarleLasMayusculas() {
        // El almacén empareja por coincidencia exacta: normalizar el número rompería el emparejamiento.
        UUID id = UUID.randomUUID();
        SupplierPurchaseEntity p = SupplierPurchaseEntity.builder().id(id).status(SupplierPurchaseStatus.PURCHASED)
                .build();
        when(purchaseRepository.findById(id)).thenReturn(Optional.of(p));
        when(purchaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        SupplierPurchaseEntity out = service.markShipped(id, "  SF1234567890ab  ", "SF");

        assertThat(out.getDomesticTracking()).isEqualTo("SF1234567890ab");
        assertThat(out.getStatus()).isEqualTo(SupplierPurchaseStatus.IN_TRANSIT);
    }

    @Test
    void avisaDeLosBultosQueLlevanDemasiadoTiempoEnElAlmacen() {
        SupplierPurchaseEntity viejo = SupplierPurchaseEntity.builder().id(UUID.randomUUID())
                .status(SupplierPurchaseStatus.AT_WAREHOUSE).receivedAt(Instant.now().minus(25, ChronoUnit.DAYS))
                .build();
        SupplierPurchaseEntity reciente = SupplierPurchaseEntity.builder().id(UUID.randomUUID())
                .status(SupplierPurchaseStatus.AT_WAREHOUSE).receivedAt(Instant.now().minus(3, ChronoUnit.DAYS))
                .build();
        SupplierPurchaseEntity sinFecha = SupplierPurchaseEntity.builder().id(UUID.randomUUID())
                .status(SupplierPurchaseStatus.AT_WAREHOUSE).build();
        when(purchaseRepository.findByStatusInOrderByCreatedAtAsc(anyCollection()))
                .thenReturn(List.of(viejo, reciente, sinFecha));

        List<SupplierPurchaseEntity> enRiesgo = service.atRiskOfDestruction();

        assertThat(enRiesgo).containsExactly(viejo);
    }

    @Test
    void unBultoYaRegistradoPorApiNoSaleEnElAvisoDeDestruccion() {
        // Qué se rompería: el aviso de «20 días sin instrucciones» saltaría para bultos que SÍ tienen orden
        // en el almacén, y el admin dejaría de fiarse de la lista que le salva de la destrucción.
        SupplierPurchaseEntity registrado = SupplierPurchaseEntity.builder().id(UUID.randomUUID())
                .status(SupplierPurchaseStatus.AT_WAREHOUSE).receivedAt(Instant.now().minus(25, ChronoUnit.DAYS))
                .packOrderNo("OC-1").build();
        when(purchaseRepository.findByStatusInOrderByCreatedAtAsc(anyCollection())).thenReturn(List.of(registrado));

        assertThat(service.atRiskOfDestruction()).isEmpty();
    }

    @Test
    void registrarPorApiAnotaLaOrdenSinMoverElEstadoFisicoDelBulto() {
        // El registro ocurre con el bulto aún en tránsito: pasarlo a PACKED borraría el seguimiento de
        // llegada que el admin necesita para saber cuándo corre el reloj de los 30 días.
        SupplierPurchaseEntity viva = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).build();
        SupplierPurchaseEntity cancelada = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.CANCELLED).build();
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(List.of(viva, cancelada));
        when(purchaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.markRegisteredByApi(ORDER_ID, List.of(), "OC-9", "REPACKAGING");

        assertThat(viva.getStatus()).isEqualTo(SupplierPurchaseStatus.IN_TRANSIT);
        assertThat(viva.getPackOrderNo()).isEqualTo("OC-9");
        assertThat(viva.getPackServiceType()).isEqualTo("REPACKAGING");
        assertThat(viva.getPackSubmittedAt()).isNotNull();
        // exportedAt la saca de la cola del .xls.
        assertThat(viva.getExportedAt()).isNotNull();
        assertThat(cancelada.getPackOrderNo()).isNull();
        verify(purchaseRepository, never()).save(cancelada);
    }

    @Test
    void registrarUnGrupoSoloAnotaLasComprasDeEseGrupo() {
        // Qué se rompería: el pedido tiene dos pedidos de almacén y el segundo en registrarse pisaría el
        // número de orden del primero en TODAS las compras; el aviso de destrucción miraría la orden equivocada.
        SupplierPurchaseEntity delGrupo = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).domesticTracking("SF1").build();
        SupplierPurchaseEntity deOtro = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).domesticTracking("JT2").packOrderNo("OC-1").build();
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(List.of(delGrupo, deOtro));
        when(purchaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.markRegisteredByApi(ORDER_ID, List.of("SF1"), "OC-2", "SPLIT");

        assertThat(delGrupo.getPackOrderNo()).isEqualTo("OC-2");
        assertThat(deOtro.getPackOrderNo()).isEqualTo("OC-1");
        verify(purchaseRepository, never()).save(deOtro);
    }

    @Test
    void anularUnGrupoSoloLimpiaLasComprasDeEseGrupo() {
        SupplierPurchaseEntity delGrupo = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).domesticTracking("SF1").packOrderNo("OC-2").build();
        SupplierPurchaseEntity deOtro = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).domesticTracking("JT2").packOrderNo("OC-1").build();
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(List.of(delGrupo, deOtro));
        when(purchaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.clearRegistrationByApi(ORDER_ID, List.of("SF1"));

        assertThat(delGrupo.getPackOrderNo()).isNull();
        assertThat(deOtro.getPackOrderNo()).isEqualTo("OC-1");
    }

    @Test
    void registrarPorApiRespetaLaFechaDeExportacionYaExistente() {
        Instant antes = Instant.now().minus(2, ChronoUnit.DAYS);
        SupplierPurchaseEntity p = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).exportedAt(antes).build();
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(List.of(p));
        when(purchaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.markRegisteredByApi(ORDER_ID, List.of(), "OC-9", "CONSOLIDATE");

        assertThat(p.getExportedAt()).isEqualTo(antes);
    }

    @Test
    void anularLaOrdenDelAlmacenDevuelveLasComprasASuEstadoSinOrden() {
        // Qué se rompería: tras cancelar en el almacén las compras seguirían con pack_order_no, el .xls no las
        // incluiría y el bulto llegaría sin instrucciones a contar sus 30 días sin que nadie lo avisara.
        SupplierPurchaseEntity p = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).packOrderNo("OC-1").packServiceType("REPACKAGING")
                .packSubmittedAt(Instant.now()).exportedAt(Instant.now()).build();
        SupplierPurchaseEntity cancelada = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.CANCELLED).packOrderNo("X").build();
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(List.of(p, cancelada));
        when(purchaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.clearRegistrationByApi(ORDER_ID, List.of());

        assertThat(p.getPackOrderNo()).isNull();
        assertThat(p.getPackServiceType()).isNull();
        assertThat(p.getPackSubmittedAt()).isNull();
        assertThat(p.getExportedAt()).isNull();
        assertThat(p.getStatus()).isEqualTo(SupplierPurchaseStatus.IN_TRANSIT);
        assertThat(cancelada.getPackOrderNo()).isEqualTo("X");
    }

    @Test
    void elEstadoCanceladoNoGanaAUnoQueAvanza() {
        assertThat(SupplierPurchaseStatus.CANCELLED.progress()).isLessThan(SupplierPurchaseStatus.PENDING.progress());
        assertThat(SupplierPurchaseStatus.IN_TRANSIT.merchandiseOnTheMove()).isTrue();
        assertThat(SupplierPurchaseStatus.PURCHASED.merchandiseOnTheMove()).isFalse();
        assertThat(SupplierPurchaseStatus.CANCELLED.merchandiseOnTheMove()).isFalse();
    }

    @Test
    void marcarRecibidoYReempaquetadoAvanzaLosEstados() {
        UUID id = UUID.randomUUID();
        // Exportada: el número de orden que se teclea al re-empaquetar lo devuelve el OMS al importar
        // el fichero, así que antes de eso no puede existir.
        SupplierPurchaseEntity p = SupplierPurchaseEntity.builder().id(id).status(SupplierPurchaseStatus.IN_TRANSIT)
                .exportedAt(java.time.Instant.parse("2026-08-01T00:00:00Z")).build();
        when(purchaseRepository.findById(id)).thenReturn(Optional.of(p));
        when(purchaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.markReceived(id).getStatus()).isEqualTo(SupplierPurchaseStatus.AT_WAREHOUSE);
        SupplierPurchaseEntity packed = service.markPacked(id, "PK-99", "REPACKAGING");
        assertThat(packed.getStatus()).isEqualTo(SupplierPurchaseStatus.PACKED);
        assertThat(packed.getPackOrderNo()).isEqualTo("PK-99");
        assertThat(packed.getPackSubmittedAt()).isNotNull();
    }

    /**
     * Sin exportar no se puede re-empaquetar.
     *
     * <p>Dejarlo pasar metía el pedido en un callejón sin salida: la compra salía del tablero y, por
     * tener ya orden de re-empaquetado, la validación del fichero la rechazaba para siempre. Y el
     * almacén no recibía instrucción alguna sobre un bulto que allí sigue contando sus 30 días.
     */
    @Test
    void noSePuedeReempaquetarSinHaberDescargadoElFichero() {
        UUID id = UUID.randomUUID();
        SupplierPurchaseEntity p = SupplierPurchaseEntity.builder().id(id).status(SupplierPurchaseStatus.AT_WAREHOUSE)
                .build();
        when(purchaseRepository.findById(id)).thenReturn(Optional.of(p));

        assertThatThrownBy(() -> service.markPacked(id, "PK-99", "REPACKAGING")).isInstanceOf(BusinessException.class)
                .hasMessageContaining("Descarga antes el fichero");

        assertThat(p.getStatus()).isEqualTo(SupplierPurchaseStatus.AT_WAREHOUSE);
        assertThat(p.getPackOrderNo()).isNull();
        verify(purchaseRepository, never()).save(any());
    }

    /** El tablero enseña también lo ya re-empaquetado; la cola de exportación, no. */
    @Test
    void elTableroSigueMostrandoLoReempaquetado() {
        when(purchaseRepository.colaPorComprador(anyCollection(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 25), 0));

        service.openQueueView(null, null, 0, 25);

        ArgumentCaptor<Collection<String>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(purchaseRepository).colaPorComprador(captor.capture(), eq(""), any(Pageable.class));
        assertThat(captor.getValue()).contains("PACKED");
    }

    /**
     * El tablero se pagina en SERVIDOR: con muchos pedidos no puede cargarse la cola entera. Si esto
     * falla, la pantalla de Compras vuelve a traer miles de filas y el panel se arrastra.
     */
    @Test
    void elTableroSePaginaEnServidor() {
        Pageable pageable = PageRequest.of(2, 25);
        when(purchaseRepository.colaPorComprador(anyCollection(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), pageable, 1337));

        Page<PurchaseView> page = service.openQueueView(null, null, 2, 25);

        assertThat(page.getTotalElements()).isEqualTo(1337);
        assertThat(page.getNumber()).isEqualTo(2);
        assertThat(page.getSize()).isEqualTo(25);
    }

    /**
     * La vista de compras enseña TODAS las guías del pedido. Qué se rompería: con solo la del bulto 1 el
     * admin veía una guía por pedido y no podía casar el segundo paquete que llega al almacén.
     */
    @Test
    void laVistaDeComprasEnseñaTodasLasGuiasDelPedido() {
        SupplierPurchaseEntity compra = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).build();
        Order pedido = Order.builder().id(ORDER_ID).orderNumber("NX-1").trackingNumber("YT1").build();
        when(purchaseRepository.colaPorComprador(anyCollection(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(fila(compra.getId(), 3)), PageRequest.of(0, 25), 1));
        when(purchaseRepository.findAllById(any())).thenReturn(List.of(compra));
        when(purchaseRepository.compradoresDe(Set.of(ORDER_ID))).thenReturn(List.of());
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(pedido));
        when(guias.de(pedido)).thenReturn(List.of("YT1", "YT2"));

        Page<PurchaseView> page = service.openQueueView(null, null, 0, 25);

        assertThat(page.getContent()).singleElement()
                .satisfies(v -> assertThat(v.orderTracking()).isEqualTo("YT1, YT2"));
    }

    private static FilaDeLaCola fila(UUID id, int compras) {
        return new FilaDeLaCola() {
            @Override
            public UUID getId() {
                return id;
            }

            @Override
            public int getComprasDelComprador() {
                return compras;
            }
        };
    }

    /** Filtrar por un estado (lo que eran las columnas del Kanban) restringe la consulta a ese estado. */
    @Test
    void filtrarPorEstadoRestringeLaConsultaAEseEstado() {
        when(purchaseRepository.colaPorComprador(anyCollection(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 25), 0));

        service.openQueueView(SupplierPurchaseStatus.AT_WAREHOUSE, " ana@x.es ", 0, 25);

        ArgumentCaptor<Collection<String>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(purchaseRepository).colaPorComprador(captor.capture(), eq("ana@x.es"), any(Pageable.class));
        assertThat(captor.getValue()).containsExactly("AT_WAREHOUSE");
    }

    @Test
    void laColaDeExportacionNoRepiteLoYaReempaquetado() {
        service.exportQueue();

        ArgumentCaptor<Set<SupplierPurchaseStatus>> captor = ArgumentCaptor.forClass(Set.class);
        verify(purchaseRepository).findByStatusInAndExportedAtIsNullOrderByCreatedAtAsc(captor.capture());
        assertThat(captor.getValue()).doesNotContain(SupplierPurchaseStatus.PACKED);
    }

    @Test
    void unPedidoYaPagadoSinComprasPuedeGenerarlasMasTarde() {
        // Los pedidos cobrados antes de esta funcionalidad se quedaron sin lista de la compra, y sin
        // ella no aparecen en la cola ni se pueden reempaquetar nunca.
        withWarehouse();
        UUID product = productOf(SUPPLIER_A);
        Order o = order(List.of(line(product, 1)));
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(o));
        when(purchaseRepository.existsByOrderId(ORDER_ID)).thenReturn(false);
        creaLaCompraAlInsertar();
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(List.of());

        service.planForExistingOrder(ORDER_ID);

        verify(purchaseRepository).insertIfAbsent(eq(ORDER_ID), eq(SUPPLIER_A), any(), any());
    }

    @Test
    void generarLasComprasDeUnPedidoQueNoExisteEsUn404() {
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.planForExistingOrder(ORDER_ID)).isInstanceOf(NotFoundException.class);
    }

    /* ============================ exportación (anti-duplicado del .xls) ============================ */

    /** La cola de exportación excluye lo ya volcado a un fichero (exported_at IS NULL). */
    @Test
    void laColaDeExportacionSoloTraeLoNoExportado() {
        SupplierPurchaseEntity pend = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.AT_WAREHOUSE).build();
        when(purchaseRepository.findByStatusInAndExportedAtIsNullOrderByCreatedAtAsc(any())).thenReturn(List.of(pend));

        assertThat(service.exportQueue()).containsExactly(pend);
        verify(purchaseRepository).findByStatusInAndExportedAtIsNullOrderByCreatedAtAsc(any());
    }

    /** Al descargar se marcan como exportadas las compras de las filas, una sola vez (idempotente). */
    @Test
    void marcarExportadoSellaLaFechaSoloUnaVez() {
        SupplierPurchaseEntity sinExportar = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.AT_WAREHOUSE).build();
        SupplierPurchaseEntity yaExportada = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.AT_WAREHOUSE).exportedAt(java.time.Instant.parse("2026-08-01T00:00:00Z"))
                .build();
        when(purchaseRepository.findAllById(List.of(sinExportar.getId(), yaExportada.getId())))
                .thenReturn(List.of(sinExportar, yaExportada));

        service.markExported(List.of(sinExportar.getId(), yaExportada.getId()));

        assertThat(sinExportar.getExportedAt()).isNotNull(); // se sella
        assertThat(yaExportada.getExportedAt()) // no se pisa la fecha previa
                .isEqualTo(java.time.Instant.parse("2026-08-01T00:00:00Z"));
        verify(purchaseRepository).save(sinExportar);
        verify(purchaseRepository, org.mockito.Mockito.never()).save(yaExportada);
    }

    /** «Volver a exportar» limpia la fecha para que la compra reentre en el próximo fichero. */
    @Test
    void volverAExportarLimpiaLaFecha() {
        SupplierPurchaseEntity p = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.AT_WAREHOUSE).exportedAt(java.time.Instant.parse("2026-08-01T00:00:00Z"))
                .build();
        when(purchaseRepository.findById(p.getId())).thenReturn(java.util.Optional.of(p));
        when(purchaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        SupplierPurchaseEntity out = service.requestReexport(p.getId());

        assertThat(out.getExportedAt()).isNull();
    }

    // ------- cancelar el pedido retira del tablero SOLO lo que todavía no se ha comprado -------

    @Test
    void cancelarElPedidoRetiraLasComprasQueAunNoSeHabianComprado() {
        // Un pedido cancelado dejaba sus compras en PENDING y el tablero las seguía pintando: el admin
        // acababa comprando en 1688 género de una venta que ya no existe, y ese dinero no se recupera.
        SupplierPurchaseEntity porComprar = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.PENDING).build();
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(List.of(porComprar));
        when(purchaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        int retiradas = service.cancelUnbought(ORDER_ID, "pedido cancelado");

        assertThat(retiradas).isEqualTo(1);
        assertThat(porComprar.getStatus()).isEqualTo(SupplierPurchaseStatus.CANCELLED);
        assertThat(porComprar.getNotes()).isEqualTo("pedido cancelado");
    }

    @Test
    void cancelarElPedidoNoRetiraLaMercanciaYaCompradaAlProveedor() {
        // Aquí hay género real pagado y en camino. Esconderlo del tablero es perder el rastro de un
        // bulto que el almacén DESTRUYE sin compensación a los 30 días si nadie da instrucciones.
        SupplierPurchaseEntity yaComprada = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.PURCHASED).build();
        SupplierPurchaseEntity enCamino = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).build();
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(List.of(yaComprada, enCamino));

        int retiradas = service.cancelUnbought(ORDER_ID, "pedido cancelado");

        assertThat(retiradas).isZero();
        assertThat(yaComprada.getStatus()).isEqualTo(SupplierPurchaseStatus.PURCHASED);
        assertThat(enCamino.getStatus()).isEqualTo(SupplierPurchaseStatus.IN_TRANSIT);
        verify(purchaseRepository, never()).save(any());
    }

    @Test
    void cancelarDosVecesElMismoPedidoNoVuelveAContarLoYaRetirado() {
        // El admin puede cancelar un pedido ya cancelado (la operación es idempotente): no debe volver
        // a tocar lo que ya estaba retirado ni inflar el recuento.
        SupplierPurchaseEntity yaRetirada = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.CANCELLED).build();
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(List.of(yaRetirada));

        assertThat(service.cancelUnbought(ORDER_ID, "pedido cancelado")).isZero();
        verify(purchaseRepository, never()).save(any());
    }

    @Test
    void elPedidoDeUnaCompraSaleDeLaCompraYUnaInexistenteEsNoEncontrada() {
        UUID id = UUID.randomUUID();
        when(purchaseRepository.findById(id))
                .thenReturn(Optional.of(SupplierPurchaseEntity.builder().id(id).orderId(ORDER_ID).build()));
        assertThat(service.orderIdOf(id)).isEqualTo(ORDER_ID);

        UUID otra = UUID.randomUUID();
        when(purchaseRepository.findById(otra)).thenReturn(Optional.empty());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.orderIdOf(otra))
                .isInstanceOf(com.nexaplatform.dropshipping.api.exception.NotFoundException.class);
    }

    /* ---------------- etapa del camino al almacén ---------------- */

    private void conCompras(SupplierPurchaseStatus... estados) {
        List<SupplierPurchaseEntity> compras = java.util.Arrays.stream(estados)
                .map(e -> SupplierPurchaseEntity.builder().orderId(ORDER_ID).status(e).build()).toList();
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(compras);
    }

    @Test
    void laEtapaDelPedidoEsLaDeSuCompraMasAtrasada() {
        // Con dos proveedores, uno ya enviado y otro solo comprado: avisar «va camino» sería mentir.
        conCompras(SupplierPurchaseStatus.PURCHASED, SupplierPurchaseStatus.IN_TRANSIT);

        assertThat(service.sourcingStageOf(ORDER_ID)).contains(SourcingStage.PURCHASED);
    }

    @Test
    void unaCompraCanceladaNoFrenaLaEtapa() {
        conCompras(SupplierPurchaseStatus.IN_TRANSIT, SupplierPurchaseStatus.CANCELLED);

        assertThat(service.sourcingStageOf(ORDER_ID)).contains(SourcingStage.TO_WAREHOUSE);
    }

    @Test
    void reempaquetadoCuentaComoEnElAlmacen() {
        conCompras(SupplierPurchaseStatus.PACKED);

        assertThat(service.sourcingStageOf(ORDER_ID)).contains(SourcingStage.AT_WAREHOUSE);
    }

    @Test
    void unaRecibidaYOtraEnCaminoDejanElPedidoEnCamino() {
        conCompras(SupplierPurchaseStatus.AT_WAREHOUSE, SupplierPurchaseStatus.IN_TRANSIT);

        assertThat(service.sourcingStageOf(ORDER_ID)).contains(SourcingStage.TO_WAREHOUSE);
    }

    @Test
    void sinComprasOConTodasCanceladasNoHayEtapa() {
        when(purchaseRepository.findByOrderId(ORDER_ID)).thenReturn(List.of());
        assertThat(service.sourcingStageOf(ORDER_ID)).isEmpty();

        conCompras(SupplierPurchaseStatus.CANCELLED, SupplierPurchaseStatus.CANCELLED);
        assertThat(service.sourcingStageOf(ORDER_ID)).isEmpty();
    }
}
