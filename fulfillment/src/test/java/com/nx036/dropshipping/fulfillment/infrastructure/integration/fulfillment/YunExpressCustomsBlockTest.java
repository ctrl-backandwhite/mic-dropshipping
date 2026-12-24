package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * La declaración incompleta NO se transmite.
 *
 * <p>Hasta ahora los huecos de la declaración solo dejaban un aviso en el registro y la guía salía igual:
 * el transportista podía rechazarla —con el pedido ya cobrado— o la aduana retener el paquete, y el fallo
 * se descubría cuando reclamaba el cliente. Ahora se corta antes de llamar al transportista.
 *
 * <p>El fallo es PERMANENTE a propósito: reintentarlo cada diez minutos no va a hacer aparecer una partida
 * arancelaria. Así el pedido cae de inmediato en la bandeja de incidencias del panel, con aviso por correo,
 * en vez de consumir tres intentos en silencio; el administrador corrige el producto y relanza el envío.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class YunExpressCustomsBlockTest {

    @Mock
    private ProductRepository productRepository;

    private final UUID productId = UUID.randomUUID();

    private YunExpressFulfillmentService service() {
        return new YunExpressFulfillmentService(null, null, null, new CustomsDutyLinesService(null), productRepository,
                null, null, null, null, new OrderDeclaration(productRepository, new CustomsDutyLinesService(null)),
                org.mockito.Mockito.mock(com.nx036.dropshipping.fulfillment.application.service.ShipmentChannel.class));
    }

    /** Producto con todo lo obligatorio; cada test le quita justo el dato que quiere provocar. */
    private ProductEntity producto() {
        ProductEntity p = new ProductEntity();
        p.setId(productId);
        p.setHsCode("9102190000");
        p.setWeightGrams(300);
        p.setExternalId("1000019252366");
        p.setSource("1688");
        when(productRepository.findById(productId)).thenReturn(Optional.of(p));
        return p;
    }

    private Order orderOf(ProductEntity product) {
        OrderItem item = new OrderItem();
        item.setProductId(product.getId());
        item.setQuantity(1);
        item.setUnitPriceCents(1250);
        item.setSkuSnapshot("SKU-1");
        item.setTitleSnapshot("Men's quartz watch");
        item.setProductTitleZh("男士石英手表");
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-1");
        order.setCurrency("USD");
        order.setShippingCountry("ES");
        order.setItems(List.of(item));
        return order;
    }

    @Test
    @DisplayName("sin partida arancelaria no se llega a llamar al transportista")
    void withoutHsCodeTheCarrierIsNotCalled() {
        ProductEntity p = producto();
        p.setHsCode(null);
        Order order = orderOf(p);

        assertThatThrownBy(() -> service().createShipments(order)).isInstanceOf(FulfillmentFailure.class)
                .hasMessageContaining("partida arancelaria (HSCode)").hasMessageContaining("NX-1")
                .hasMessageContaining("SKU-1");
    }

    @Test
    @DisplayName("el bloqueo es permanente: reintentarlo no hará aparecer el dato que falta")
    void theBlockIsPermanent() {
        ProductEntity p = producto();
        p.setHsCode(null);
        Order order = orderOf(p);

        FulfillmentFailure failure = (FulfillmentFailure) org.assertj.core.api.Assertions
                .catchThrowable(() -> service().createShipments(order));

        assertThat(failure.isPermanent()).isTrue();
    }

    @Test
    @DisplayName("el aviso enumera TODOS los datos que faltan, no solo el primero")
    void theNoticeListsAllTheMissingData() {
        // Corregirlos de uno en uno obligaría al administrador a relanzar el envío por cada campo.
        ProductEntity p = producto();
        p.setHsCode(null);
        p.setWeightGrams(null);
        Order order = orderOf(p);
        order.getItems().get(0).setProductTitleZh("Reloj de pulsera"); // sin ideogramas: cuenta como ausente

        assertThatThrownBy(() -> service().createShipments(order)).hasMessageContaining("partida arancelaria (HSCode)")
                .hasMessageContaining("peso unitario (UnitWeight)").hasMessageContaining("nombre en chino (CName)");
    }

    @Test
    @DisplayName("una declaración completa no bloquea el envío")
    void aCompleteDeclarationDoesNotBlockTheShipment() {
        Order order = orderOf(producto());

        assertThatCode(() -> service().requireCompleteCustoms(order)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("un envío a la UE sin M-PID ni NS-PID se corta como fallo permanente con motivo claro")
    void aShipmentToTheEuWithoutPidIsPermanentlyStopped() {
        // Qué se rompería: desde el 1-nov-2026 la aduana de la UE retiene los B2C de hasta 150 EUR sin PID,
        // con el pedido ya cobrado. Mejor cortar aquí y que el administrador lo vea.
        ProductEntity p = producto();
        p.setExternalId("0"); // identificador de relleno: el PID queda vacío
        Order order = orderOf(p);

        FulfillmentFailure failure = (FulfillmentFailure) org.assertj.core.api.Assertions
                .catchThrowable(() -> service().requireCompleteCustoms(order));

        assertThat(failure.isPermanent()).isTrue();
        assertThat(failure.getMessage()).contains("M-PID (mpid)").contains("NS-PID (nspid)").contains("NX-1");
    }

    @Test
    @DisplayName("fuera de la UE la falta de PID no bloquea el envío")
    void outsideTheEuPidsAreNotRequired() {
        ProductEntity p = producto();
        p.setExternalId("0");
        Order order = orderOf(p);
        order.setShippingCountry("CO");

        assertThatCode(() -> service().requireCompleteCustoms(order)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("un envío a la UE con PID completos pasa")
    void aShipmentToTheEuWithPidPasses() {
        Order order = orderOf(producto());

        assertThatCode(() -> service().requireCompleteCustoms(order)).doesNotThrowAnyException();
    }
}
