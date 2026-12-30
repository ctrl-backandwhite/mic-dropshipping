package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierChannelLimitEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierChannelLimitRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * El despacho usa los límites del CANAL y del PAÍS, no un escalar global.
 *
 * <p>Estas dos cosas cuestan dinero cada vez que se equivocan:
 *
 * <ol>
 *   <li><b>Cuántos bultos.</b> La línea de ropa admite 30 kg a España y solo 15 a Dinamarca. Con un
 *       único número global, el mismo pedido se reparte igual para los dos destinos: o el danés viaja en
 *       un bulto que el transportista rechaza —con el pedido ya cobrado— o el español se parte en dos
 *       guías que se pagan enteras sin necesidad.</li>
 *   <li><b>Si hay peso volumétrico y con qué divisor.</b> La línea de ropa NO lo aplica
 *       («包裹实际重量不计材积»); la de carga general sí, pero dividiendo entre 8000, no entre los 6000 del
 *       aéreo estándar. Aplicarlo donde no toca encarece el envío al cliente por un dato que dice justo
 *       lo contrario; aplicarlo con el divisor equivocado deja la diferencia contra el margen.</li>
 * </ol>
 *
 * <p>Se monta el resolutor REAL sobre un repositorio simulado con las filas que siembra la migración: lo
 * que se comprueba es que el despacho pregunta y obedece, no que un doble devuelva lo que se le dijo.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class YunExpressLimitPerChannelTest {

    private static final String CLOTHING = "FZZXR";
    private static final String GENERAL_CARGO = "THPHR";
    /** El canal del entorno de pruebas: no existe en producción y por eso no está sembrado. */
    private static final String SANDBOX = "BPA";

    @Mock
    private ProductRepository productRepository;

    @Mock
    private CarrierChannelLimitRepository limitRepository;

    private CarrierChannelLimitService limits;

    @BeforeEach
    void seedTheQuoteLimits() {
        limits = new CarrierChannelLimitService(limitRepository,
                org.mockito.Mockito.mock(CarrierShippingZoneRepository.class));
        // Lo que hoy traen las variables de entorno del sandbox: 2 kg y divisor 6000.
        ReflectionTestUtils.setField(limits, "maxParcelWeightGramsGlobal", 2000);
        ReflectionTestUtils.setField(limits, "volumetricDivisorGlobal", 6000);

        row(CLOTHING, "*", 30000, 0, 0);
        row(CLOTHING, "DK", 15000, 0, 0);
        row(CLOTHING, "US", 30000, 0, 30);
        row(GENERAL_CARGO, "*", 30000, 8000, 0);
    }

    /** Una fila de {@code carrier_channel_limit} tal y como la deja la migración v145. */
    private void row(String channel, String country, int maxWeight, int divisor, int minChargeable) {
        CarrierChannelLimitEntity e = new CarrierChannelLimitEntity();
        e.setChannelCode(channel);
        e.setCountryCode(country);
        e.setMaxWeightGrams(maxWeight);
        e.setVolumetricDivisor(divisor);
        e.setMinBillableGrams(minChargeable);
        e.setMaxLengthMm(600);
        e.setMaxWidthMm(400);
        e.setMaxHeightMm(350);
        e.setSingleParcelOnly(true);
        e.setActive(true);
        when(limitRepository.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase("YUNEXPRESS",
                channel, country)).thenReturn(Optional.of(e));
    }

    /** El servicio con el reparto activo pero SIN topes globales de peso: el peso lo pone la tabla. */
    private YunExpressFulfillmentService service() {
        YunExpressFulfillmentService s = new YunExpressFulfillmentService(null, null, null,
                new CustomsDutyLinesService(limits), productRepository, null, null, limits, null,
                new OrderDeclaration(productRepository), null);
        ReflectionTestUtils.setField(s, "maxParcelWeightGrams", 0);
        ReflectionTestUtils.setField(s, "maxParcelValueCents", 0);
        ReflectionTestUtils.setField(s, "maxParcelUnits", 0);
        ReflectionTestUtils.setField(s, "volumetricDivisor", 6000.0);
        ReflectionTestUtils.setField(s, "volumetricMinCm3", 6000.0);
        return s;
    }

    private UUID productOf(int grams) {
        UUID id = UUID.randomUUID();
        ProductEntity p = new ProductEntity();
        p.setId(id);
        p.setPackageWeightGrams(grams);
        when(productRepository.findById(id)).thenReturn(Optional.of(p));
        return id;
    }

    /** Pedido de 5 abrigos de 4 kg (20 kg en total) al país y por el canal indicados. */
    private Order orderOf20Kg(String channel, String country) {
        OrderItem item = new OrderItem();
        item.setProductId(productOf(4000));
        item.setQuantity(5);
        item.setUnitPriceCents(3000);
        Order o = new Order();
        o.setOrderNumber("NX-1");
        o.setCurrency("USD");
        o.setShippingCountry(country);
        o.setShippingChannelCode(channel);
        o.setItems(new ArrayList<>(List.of(item)));
        return o;
    }

    // ─────────────────────────────────────────────────── cuántos bultos

    @Test
    @DisplayName("el mismo pedido se parte en más bultos a Dinamarca (15 kg) que a España (30 kg)")
    void theSameOrderIsSplitMoreForDenmarkThanForSpain() {
        YunExpressFulfillmentService s = service();

        List<?> spain = s.splitOrderBins(orderOf20Kg(CLOTHING, "ES")).bins();
        List<?> denmark = s.splitOrderBins(orderOf20Kg(CLOTHING, "DK")).bins();

        assertThat(spain).as("20 kg caben en el bulto de 30 kg que admite España").hasSize(1);
        assertThat(denmark).as("Dinamarca solo admite 15 kg: hacen falta dos guías").hasSize(2);
        assertThat(denmark.size()).isGreaterThan(spain.size());
    }

    @Test
    @DisplayName("el canal del sandbox, que no está en la tabla, sigue partiendo por el escalar global")
    void theSandboxChannelStillUsesTheGlobalScalar() {
        // 2 kg de tope global: el pedido de 20 kg se parte en cinco bultos de un abrigo cada uno, porque
        // una unidad de 4 kg ya excede el tope y no se puede partir un artículo.
        YunExpressFulfillmentService s = service();

        assertThat(s.splitOrderBins(orderOf20Kg(SANDBOX, "ES")).bins()).hasSize(5);
    }

    @Test
    @DisplayName("sin canal elegido se reparte por el canal configurado por defecto")
    void withoutChosenChannelTheConfiguredChannelPrevails() {
        // Entre la cotización y el despacho hay pasos donde el pedido aún no lleva canal. El fijado en
        // configuración es el que se va a usar para emitir la guía, así que es el que debe repartir.
        YunExpressFulfillmentService s = service();
        ReflectionTestUtils.setField(s, "productCode", CLOTHING);
        Order withoutChannel = orderOf20Kg(null, "DK");

        assertThat(s.splitOrderBins(withoutChannel).bins()).hasSize(2);
    }

    // ─────────────────────────────────────────────────── peso volumétrico

    /** Chaqueta voluminosa: 38 × 30 × 10 cm = 11.400 cm³ y 800 g reales. */
    private static final ParcelSpec JACKET = new ParcelSpec(800, 380, 300, 100, false);

    @Test
    @DisplayName("la línea de ropa NO aplica peso volumétrico: factura el peso real")
    void theClothingLineDoesNotApplyVolumetric() {
        // «所有国家：包裹实际重量不计材积». Con el divisor global de 6000 se habrían facturado 1.900 g:
        // 1.100 g de más por bulto que el transportista no cobra y el cliente sí pagaba.
        assertThat(service().chargeableWeightGrams(JACKET, CLOTHING, "ES")).isEqualTo(800);
    }

    @Test
    @DisplayName("la línea de carga general sí lo aplica, y divide entre 8000")
    void theGeneralCargoLineDividesBy8000() {
        // 11.400 / 8000 = 1,425 kg. Con el divisor de 6000 saldrían 1,9 kg.
        assertThat(service().chargeableWeightGrams(JACKET, GENERAL_CARGO, "ES")).isEqualTo(1425);
    }

    @Test
    @DisplayName("el canal del sandbox conserva el divisor de la configuración")
    void theSandboxChannelKeepsTheConfiguredDivisor() {
        assertThat(service().chargeableWeightGrams(JACKET, SANDBOX, "ES")).isEqualTo(1900);
    }

    @Test
    @DisplayName("el peso real manda cuando supera al volumétrico del canal")
    void actualWeightPrevailsIfItExceedsVolumetric() {
        ParcelSpec heavy = new ParcelSpec(3000, 380, 300, 100, false);

        assertThat(service().chargeableWeightGrams(heavy, GENERAL_CARGO, "ES")).isEqualTo(3000);
    }

    @Test
    @DisplayName("por debajo del mínimo facturable del país se cobra el mínimo")
    void theCountryMinimumChargeableIsRespected() {
        // Estados Unidos factura desde 30 g en la línea de ropa: cotizar 10 g promete un precio que el
        // transportista no va a cobrar.
        assertThat(service().chargeableWeightGrams(ParcelSpec.ofWeight(10), CLOTHING, "US")).isEqualTo(30);
        assertThat(service().chargeableWeightGrams(ParcelSpec.ofWeight(500), CLOTHING, "US")).isEqualTo(500);
    }

    /** El carrito enseña este peso: tiene que ser el que cobra la línea elegida, no otro. */
    @Test
    void theWeightShownIsTheOneTheLineBills() {
        ShippingCarrier.ParcelSpec bulky = new ShippingCarrier.ParcelSpec(800, 400, 300, 200, false);

        assertThat(service().billableWeight(bulky, CLOTHING, "ES")).as("la ropa va por peso real").isEqualTo(800);
        assertThat(service().billableWeight(bulky, GENERAL_CARGO, "ES")).as("24.000 cm3 / 8000").isEqualTo(3000);
    }
}
