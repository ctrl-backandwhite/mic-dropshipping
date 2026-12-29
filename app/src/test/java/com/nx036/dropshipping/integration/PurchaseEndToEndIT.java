package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.FulfillmentResult;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelContent;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingSnapshot;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingStep;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nx036.dropshipping.messaging.domain.enums.ShipmentPhaseMessage;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Certificación del recorrido COMPLETO de una compra por HTTP: desde que el cliente cotiza el envío
 * hasta que recibe el paquete en su casa.
 *
 * <p><b>Por qué existe.</b> Cada tramo tenía su prueba —el checkout, las transiciones del pedido, la
 * cola de compras al proveedor, el seguimiento— y ninguna recorría el camino entero. Los fallos que
 * cuestan dinero no viven dentro de un tramo sino en las costuras: un canal que se cotiza y se cobra
 * pero no se guarda, una guía internacional que se emite —y se paga— antes de que nadie haya comprado
 * la mercancía, un pedido que se queda en «pagado» mientras el paquete ya viaja. Aquí se recorre el
 * flujo tal y como lo recorren el cliente y el administrador, y se comprueba el DINERO al céntimo en
 * cada punto donde cambia de manos.
 *
 * <p><b>El transportista se sustituye por un doble</b> ({@link FulfillmentProvider}) y esto no es
 * negociable: las credenciales configuradas son de producción y cada guía emitida es real, se paga y
 * arranca el reloj del seguimiento. Lo que se certifica es NUESTRO camino desde que llegan las tarifas
 * y la trazabilidad, nunca la red del proveedor.
 *
 * <p><b>Cómo se consigue que las cuentas sean predecibles.</b> {@code BaseIntegration} vacía TODAS las
 * tablas antes de cada prueba, incluidas las que siembran las migraciones, así que el cálculo queda
 * desnudo y esta clase repone solo lo que necesita: producto en USD (la conversión de divisa es la
 * identidad), sin regla de margen (el precio de venta ES el coste), IVA del destino al 21% y un derecho
 * de aduana de 3,00 USD por partida arancelaria —en USD y no en euros a propósito, para que el importe
 * no dependa de la tasa de cambio del día—.
 */
// El sondeo periódico del transportista se apaga: corre cada 60 s sobre TODOS los pedidos despachados y
// crearía la guía —o avanzaría el estado— por su cuenta en mitad de la prueba, con lo que el resultado
// dependería del reloj. Aquí cada sincronización la provoca el administrador, que es como se quiere medir.
@TestPropertySource(properties = {"nexadrop.fulfillment.sync-enabled=false",
        "nexadrop.fulfillment.track-enabled=false"})
@Tag("shipping")
@Tag("orders")
@Tag("fulfillment")
class PurchaseEndToEndIT extends BaseIntegration {

    /* ---------- Endpoints del recorrido ---------- */

    private static final String QUOTE = "/api/shipping/quote";
    private static final String CHECKOUT = "/api/me/orders/checkout";
    private static final String ADDRESSES = "/api/me/addresses";
    private static final String MY_ORDERS = "/api/me/orders/";
    private static final String ADMIN_PURCHASES = "/api/admin/purchases";
    private static final String ADMIN_ORDERS = "/api/admin/orders/";

    /* ---------- El escenario, con sus importes calculados a mano ---------- */

    private static final String COUNTRY = "ES";
    /** Precio de proveedor en USD. Sin regla de margen, el precio de venta ES el coste: 20,00 $. */
    private static final String BASE_PRICE = "20.0000";
    private static final int UNIT_CENTS = 2000;
    private static final int UNITS = 2;
    /** 2 × 20,00 $. */
    private static final int SUBTOTAL_CENTS = 4000;

    /** La línea de ropa: la más barata, y la que se cotiza si el cliente no elige nada. */
    private static final String CHEAP_CHANNEL = "FZZXR";
    private static final int CHEAP_FREIGHT = 785;
    /** La línea generalista: más cara y más lenta. Es la que elige el cliente en esta prueba. */
    private static final String CHOSEN_CHANNEL = "THPHR";
    private static final int CHOSEN_FREIGHT = 900;

    /** Derecho de aduana por partida arancelaria. El pedido lleva una sola partida → se cobra una vez. */
    private static final int DUTY_CENTS = 300;
    private static final int IVA_BPS = 2100;
    /**
     * El arancel cobrado al comprador SÍ entra en la base del impuesto (anexo de la Comisión a las notas
     * explicativas del IVA, 6-oct-2026): 21% de (4.000 + 900 + 300) = 1.092.
     */
    private static final int IVA_CENTS = 1092;
    /** Lo que se cobra por envío = tarifa del canal elegido + arancel: 900 + 300. */
    private static final int SHIPPING_CHARGED_CENTS = 1200;
    /**
     * Lo que ve el comprador. El arancel se enseña sin impuesto (300) y su 21 % (63) va en el precio de cada
     * unidad: 4.000 → 4.840 + 2 × 63 = 4.966. El porte sí lleva el suyo dentro: 900 → 1.089.
     */
    private static final int SHOWN_SUBTOTAL_CENTS = 4966;
    private static final int SHOWN_FREIGHT_CENTS = 1089;
    private static final int SHOWN_DUTY_CENTS = 300;
    /**
     * 4.966 + 1.089 + 300 − 63 (el arancel se cobra una vez y la segunda unidad devuelve su impuesto en el
     * descuento por la compra), que es también 4.000 + 1.200 + 1.092.
     */
    private static final int TOTAL_CENTS = 6292;

    private static final long INITIAL_BALANCE_CENTS = 100_000L;

    /** Asunto del único correo por paso intermedio que recibe el comprador: «en reparto». */
    private static final List<String> TRACKING_NOTICES = List.of(ShipmentPhaseMessage.OUT_FOR_DELIVERY.title("es"));

    /* ---------- Lo que devuelve el transportista doblado ---------- */

    private static final String CARRIER = "YUNEXPRESS";
    /** Nº de seguimiento que ve el cliente. */
    private static final String WAYBILL = "YT2600000012345";
    /** Referencia interna de la guía: es por ella por la que se sondea la trazabilidad de cada bulto. */
    private static final String WAYBILL_REFERENCE = "YTREF-0001";

    private static final List<ShippingOption> QUOTED_CHANNELS = List.of(
            new ShippingOption(CHEAP_CHANNEL, "Apparel line", CHEAP_FREIGHT, 5, 8),
            new ShippingOption(CHOSEN_CHANNEL, "Global line", CHOSEN_FREIGHT, 6, 10));

    /**
     * USE_BIG_DECIMAL_FOR_FLOATS: sin él Jackson lee los importes como {@code double} y una comparación
     * «al céntimo» pasaría a depender del binario en coma flotante, que no es lo que se quiere medir.
     */
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    /** El transportista, sustituido: ver la nota de la clase. */
    /**
     * Doble del transportista, declarado de la CLASE CONCRETA y no de la interfaz.
     *
     * <p>Y no es un detalle de estilo: {@code @MockitoBean} sustituye el bean existente conservando su
     * NOMBRE, {@code yunExpressFulfillmentService}. Pedido como {@code FulfillmentProvider}, el doble
     * deja de ser un {@code YunExpressFulfillmentService}, y {@code CarrierRateSyncService} —que
     * necesita el sondeo de tarifas, que solo existe en la clase— ya no puede inyectarlo: el contexto
     * entero se cae con un BeanNotOfRequiredTypeException. Como la clase implementa la interfaz, el
     * doble sigue valiendo para todo lo que esta prueba le pide.
     */
    @MockitoBean
    private YunExpressFulfillmentService fulfillment;

    /**
     * Las reglas de margen viven en una caché que se calienta al ARRANCAR el contexto, antes de que el
     * TRUNCATE se lleve las que siembra Liquibase: sin invalidarla, la regla global seguiría marcando el
     * precio de cada línea y los importes esperados dejarían de cuadrar.
     */
    @Autowired
    private MarginService marginService;

    private UUID customerId;
    private String customerToken;
    private String tokenAdmin;
    private UUID productId;
    private UUID addressId;

    @BeforeEach
    void prepareScenario() {
        marginService.invalidateCache();
        customerId = UUID.randomUUID();
        customerToken = jwt.userToken(customerId, customerEmail(), "USER");
        tokenAdmin = jwt.userToken(UUID.randomUUID(), "admin@nx036.local", "ADMIN");
        insertUser(customerId, customerEmail());
        creditWallet(customerId, INITIAL_BALANCE_CENTS);
        productId = insertDeclarableProduct();
        insertVat(COUNTRY, IVA_BPS);
        insertCustomsRule(COUNTRY, DUTY_CENTS);
        addressId = createAddress();

        // El transportista cotiza dos canales, del más barato al más caro, y `amountUsdCents` es el del
        // más barato: es exactamente lo que devuelve el servicio real.
        when(fulfillment.isSupported(anyString())).thenReturn(true);
        // Cómo se llama y que ya puede emitir la guía. Lo primero es lo que el pedido guarda al cobrar y
        // lo que decide después a quién pedírsela; lo segundo, lo que solo el transportista sabe —no
        // puede hasta tener la mercancía dada de alta—. Un simulacro contesta null y false a las dos
        // cosas, y entonces esta compra se quedaría sin despachar por un motivo ajeno a lo que prueba.
        when(fulfillment.name()).thenReturn(CARRIER);
        when(fulfillment.readyToShip(any())).thenReturn(true);
        when(fulfillment.quote(anyString(), any())).thenReturn(new ShippingQuote(true, COUNTRY, CHEAP_FREIGHT,
                "Standard Shipping", "Standard Shipping", 5, 8, "EU", QUOTED_CHANNELS));
        when(fulfillment.createShipments(any()))
                .thenReturn(List.of(new FulfillmentResult(CARRIER, WAYBILL, WAYBILL_REFERENCE, 12, 1, 1000,
                        SUBTOTAL_CENTS, CHOSEN_CHANNEL, List.of(new ParcelContent(0, UNITS)), null)));
        returnTraceability(registered());
    }

    /* ==================================================================================
     *  El recorrido completo
     * ================================================================================== */

    @Test
    @DisplayName("del pago a la entrega: se cobra lo cotizado, se compra, se despacha y el cliente lo recibe")
    void customerBuysAndReceivesTheirOrder() {
        // 1 · El cliente cotiza el envío y ve las dos formas disponibles.
        JsonNode defaultPreview = quote(null);
        assertThat(defaultPreview.get("options")).hasSize(2);
        assertThat(defaultPreview.get("selectedShippingOptionCode").asText())
                .as("sin elegir nada se cotiza la forma más barata").isEqualTo(CHEAP_CHANNEL);

        // 2 · Elige la forma de envío cara: el desglose se recalcula contra el servidor, porque el
        // impuesto sube con el porte y sumar la diferencia en el navegador dejaría el total corto.
        JsonNode previousOne = quote(CHOSEN_CHANNEL);
        assertThat(previousOne.get("selectedShippingOptionCode").asText()).isEqualTo(CHOSEN_CHANNEL);
        assertThat(previousOne.get("subtotalUsdCents").asInt()).isEqualTo(SUBTOTAL_CENTS);
        assertThat(previousOne.get("amountUsdCents").asInt())
                .as("el envío cotizado incluye el arancel, que es lo que se va a cobrar")
                .isEqualTo(SHIPPING_CHARGED_CENTS);
        assertThat(previousOne.get("customsHandlingUsdCents").asInt()).isEqualTo(DUTY_CENTS);
        assertThat(previousOne.get("saleTax").get("mode").asText()).isEqualTo("INCLUDED");
        assertThat(textCents(previousOne.get("subtotalFormatted").asText())).isEqualTo(SHOWN_SUBTOTAL_CENTS);
        assertThat(textCents(previousOne.get("totalFormatted").asText())).isEqualTo(TOTAL_CENTS);

        // 3 · Paga con el monedero. Lo enseñado antes de pagar tiene que ser lo cobrado, al céntimo.
        long balanceBefore = customerBalance();
        JsonNode order = payWithWallet(CHOSEN_CHANNEL);
        UUID orderId = UUID.fromString(order.get("id").asText());

        assertThat(order.get("status").asText()).isEqualTo(OrderStatus.PAID.name());
        assertThat(cents(order, "subtotal")).isEqualTo(SHOWN_SUBTOTAL_CENTS);
        assertThat(cents(order, "shipping"))
                .as("en el PEDIDO el envío es solo el porte: el arancel va en su propia línea, no dentro")
                .isEqualTo(SHOWN_FREIGHT_CENTS);
        assertThat(cents(order, "customsDuty"))
                .as("aparte, y ya pagado en parte con el IVA del arancel que iba en la segunda unidad y no se cobra")
                .isEqualTo(SHOWN_DUTY_CENTS - DUTY_CENTS * IVA_BPS / 10_000);
        assertThat(cents(order, "tax")).as("el IVA va dentro: no hay línea que sumar").isZero();
        assertThat(intOf("SELECT tax_cents FROM customer_order WHERE id = ?", orderId))
                .as("pero el pedido guarda cuánto es").isEqualTo(IVA_CENTS);
        assertThat(cents(order, "total")).isEqualTo(TOTAL_CENTS);
        assertThat(intOf("SELECT customs_duty_cents FROM customer_order WHERE id = ?", orderId))
                .as("el arancel se guarda aparte para que la factura pueda desglosar lo que se cobró")
                .isEqualTo(DUTY_CENTS);
        assertThat(intOf("SELECT uncovered_duty_cents FROM order_item WHERE order_id = ?", orderId))
                .as("la línea guarda su arancel sin cubrir: de ahí sale el precio que enseña la factura")
                .isEqualTo(DUTY_CENTS);
        assertThat(savedChannel(orderId))
                .as("sin la columna, la guía saldría por un canal distinto del cotizado y del cobrado")
                .isEqualTo(CHOSEN_CHANNEL);
        assertThat(balanceBefore - customerBalance())
                .as("del monedero sale EXACTAMENTE el total del pedido, ni un céntimo más").isEqualTo(TOTAL_CENTS);
        assertThat(customerEmailSubjects()).as("el pago con saldo cobra en el acto: su primer correo ya es la factura")
                .contains("Factura " + order.get("orderNumber").asText());

        // 4 · El administrador ve en su cola qué hay que comprarle al proveedor.
        JsonNode queue = purchaseQueue();
        assertThat(queue).hasSize(1);
        JsonNode purchase = queue.get(0);
        assertThat(purchase.get("orderId").asText()).isEqualTo(orderId.toString());
        assertThat(purchase.get("status").asText()).isEqualTo("PENDING");
        assertThat(purchase.get("items").get(0).get("quantity").asInt()).isEqualTo(UNITS);
        UUID purchaseId = UUID.fromString(purchase.get("id").asText());

        // 5 · Registra la compra en 1688. Con toda la mercancía comprada el pedido pasa por su cuenta a
        // «enviado al proveedor», sin que nadie tenga que acordarse de pulsarlo en otra pantalla.
        assertThat(registerPurchase(purchaseId).get("status").asText()).isEqualTo("PURCHASED");
        assertThat(orderStatus(orderId)).isEqualTo(OrderStatus.FORWARDED.name());

        // 6 · Y aun así la guía NO se emite: la mercancía está comprada pero sigue en casa del proveedor.
        syncTracking(orderId);
        verify(fulfillment, never()).createShipments(any());
        assertThat(orderWaybill(orderId))
                .as("emitir aquí la guía es pagarla y arrancar el seguimiento sobre un paquete que no existe").isNull();

        // 7 · El proveedor la despacha y el almacén chino la recibe.
        assertThat(registerSupplierShipment(purchaseId).get("status").asText()).isEqualTo("IN_TRANSIT");
        assertThat(registerWarehouseReception(purchaseId).get("status").asText()).isEqualTo("AT_WAREHOUSE");

        // 8 · El fichero de re-empaquetado se da por descargado y subido al OMS; solo queda cerrar el ciclo.
        markAsExported(purchaseId);
        assertThat(confirmRepacking(purchaseId).get("marked").asInt()).isEqualTo(1);
        assertThat(purchaseStatus(purchaseId)).isEqualTo("PACKED");

        // 9 · El administrador despacha el pedido. Ya lo estaba desde el paso 5, así que la operación es
        // idempotente: repetir el clic no puede romper nada ni dejar el pedido en otro estado.
        assertThat(dispatch(orderId)).isEqualTo(200);
        assertThat(orderStatus(orderId)).isEqualTo(OrderStatus.FORWARDED.name());

        // 10 · Ahora sí: con los bultos camino del almacén, sincronizar emite la guía internacional.
        syncTracking(orderId);
        verify(fulfillment).createShipments(any());
        assertThat(orderWaybill(orderId)).isEqualTo(WAYBILL);
        assertThat(orderStatus(orderId))
                .as("registrar la guía no adelanta el estado: el paquete todavía no lo ha recogido nadie")
                .isEqualTo(OrderStatus.FORWARDED.name());

        // 11 · Llega la trazabilidad: el transportista recoge y el pedido pasa a «en camino». La
        // llegada al país de destino que viene en la misma tanda se ve en el seguimiento, pero no se avisa:
        // al comprador solo se le escribe por los pasos esenciales.
        returnTraceability(onTheWay());
        syncTracking(orderId);
        assertThat(orderStatus(orderId)).isEqualTo(OrderStatus.SHIPPED.name());
        assertThat(customerEmailSubjects()).contains("Tu pedido va en camino");
        assertThat(trackingNotices()).as("la llegada al país de destino no es un aviso esencial").isZero();
        assertThat(noticesInTheInbox("ORDER_SHIPPED")).as("el aviso de «en camino» del buzón, una vez por pedido")
                .isEqualTo(1);

        // 12 · Y se entrega, con un paso intermedio más («En reparto») por el camino.
        returnTraceability(delivered());
        syncTracking(orderId);
        assertThat(orderStatus(orderId)).isEqualTo(OrderStatus.DELIVERED.name());
        assertThat(customerEmailSubjects()).contains("Tu pedido ha sido entregado");
        assertThat(trackingNotices())
                .as("el sondeo pasó de «llegó al país» directo a «entregado»: «en reparto» se atravesó sin que"
                        + " nadie lo viera y no se avisa tarde de ello; la entrega la avisa su propio correo")
                .isZero();
        assertThat(noticesInTheInbox("ORDER_OUT_FOR_DELIVERY")).isZero();
        assertThat(noticesInTheInbox("ORDER_DELIVERED")).isEqualTo(1);

        // 13 · Sondear otra vez lo mismo no puede volver a contarlo: el transportista reenvía sus eventos
        // en cada consulta, y avisar dos veces del mismo paso es el motivo por el que el comprador acaba
        // marcando los correos como spam.
        int emailsOnDelivery = customerEmailSubjects().size();
        syncTracking(orderId);
        assertThat(customerEmailSubjects()).hasSize(emailsOnDelivery);
        assertThat(descriptionsOf(myTracking(orderId))).as("ni un paso repetido en el timeline")
                .doesNotHaveDuplicates();

        // 14 · La guía quedó archivada con el canal por el que se cotizó y se cobró.
        assertThat(jdbcTemplate.queryForObject("SELECT product_code FROM order_shipment WHERE order_id = ?",
                String.class, orderId)).isEqualTo(CHOSEN_CHANNEL);

        // 15 · Lo que el cliente ve al final en su ficha y en su seguimiento.
        JsonNode finalSheet = myOrder(orderId);
        assertThat(finalSheet.get("status").asText()).isEqualTo(OrderStatus.DELIVERED.name());
        assertThat(finalSheet.get("trackingNumber").asText()).isEqualTo(WAYBILL);
        assertThat(finalSheet.get("trackingCarrier").asText()).isEqualTo(CARRIER);
        assertThat(cents(finalSheet, "total"))
                .as("el total de la ficha sigue siendo el que se cobró el día de la compra").isEqualTo(TOTAL_CENTS);

        JsonNode tracking = myTracking(orderId);
        assertThat(tracking.get("status").asText()).isEqualTo(OrderStatus.DELIVERED.name());
        assertThat(tracking.get("trackingNumber").asText()).isEqualTo(WAYBILL);
        assertThat(descriptionsOf(tracking))
                .as("el cliente ve los pasos clave, en su idioma y sin las frases del transportista")
                .containsExactly("En tránsito", "En el país de destino", "En reparto", "Entregado");
    }

    @Test
    @DisplayName("la guía internacional no se emite mientras quede mercancía sin comprar o sin salir")
    void waybillWaitsUntilGoodsAreOnTheWayToWarehouse() {
        UUID orderId = UUID.fromString(payWithWallet(CHOSEN_CHANNEL).get("id").asText());
        UUID purchaseId = UUID.fromString(purchaseQueue().get(0).get("id").asText());

        // Despachado a mano por el administrador con la compra todavía sin hacer: es el punto en el que
        // el sistema podía emitir —y pagar— una guía para mercancía que nadie ha comprado.
        assertThat(dispatch(orderId)).isEqualTo(200);
        assertThat(purchaseStatus(purchaseId)).isEqualTo("PENDING");
        syncTracking(orderId);
        verify(fulfillment, never()).createShipments(any());
        assertThat(orderWaybill(orderId)).isNull();

        // Comprada, pero aún en casa del proveedor: sigue sin haber nada que enviar.
        registerPurchase(purchaseId);
        assertThat(purchaseStatus(purchaseId)).isEqualTo("PURCHASED");
        syncTracking(orderId);
        verify(fulfillment, never()).createShipments(any());
        assertThat(orderWaybill(orderId)).isNull();

        // En cuanto el bulto va camino del almacén, la guía se emite.
        registerSupplierShipment(purchaseId);
        assertThat(purchaseStatus(purchaseId)).isEqualTo("IN_TRANSIT");
        syncTracking(orderId);
        verify(fulfillment).createShipments(any());
        assertThat(orderWaybill(orderId)).isEqualTo(WAYBILL);
    }

    /* ==================================================================================
     *  La trazabilidad que devuelve el doble del transportista, por fases
     * ================================================================================== */

    /**
     * Los textos de los pasos son los del transportista, en su idioma y con sus palabras
     * ({@code YunExpressTrackNode}), no traducciones nuestras: el timeline guarda lo que llega y mezclarlo
     * con nuestros propios literales es lo que haría pasar por «repetido» algo que no lo es —o al revés—.
     */
    private static final String STEP_REGISTRATION = "Order created";
    private static final String STEP_PICKUP = "Collected by carrier";
    private static final String STEP_ARRIVAL = "Arrive at the destination country";
    private static final String STEP_OUT_FOR_DELIVERY = "The parcel is currently being attempted for delivery.";
    private static final String STEP_DELIVERY = "Delivered";

    /** Guía dada de alta: el paquete existe en el sistema del transportista pero no se ha movido. */
    private static TrackingSnapshot registered() {
        return new TrackingSnapshot(OrderStatus.FORWARDED,
                List.of(step(OrderStatus.FORWARDED, STEP_REGISTRATION, "Dongguan, CN", 0, ShipmentPhase.EN_ALMACEN)),
                false, ShipmentPhase.EN_ALMACEN, List.of());
    }

    /** El transportista ya lo lleva encima y el paquete ha llegado al país de destino. */
    private static TrackingSnapshot onTheWay() {
        return new TrackingSnapshot(OrderStatus.SHIPPED,
                List.of(step(OrderStatus.FORWARDED, STEP_REGISTRATION, "Dongguan, CN", 0, ShipmentPhase.EN_ALMACEN),
                        step(OrderStatus.SHIPPED, STEP_PICKUP, "Dongguan, CN", 2, ShipmentPhase.EN_TRANSITO),
                        step(OrderStatus.SHIPPED, STEP_ARRIVAL, "Madrid, ES", 6, ShipmentPhase.EN_DESTINO)),
                false, ShipmentPhase.EN_DESTINO, List.of());
    }

    /** Entregado al destinatario, con el intento de reparto por el camino. */
    private static TrackingSnapshot delivered() {
        return new TrackingSnapshot(OrderStatus.DELIVERED,
                List.of(step(OrderStatus.FORWARDED, STEP_REGISTRATION, "Dongguan, CN", 0, ShipmentPhase.EN_ALMACEN),
                        step(OrderStatus.SHIPPED, STEP_PICKUP, "Dongguan, CN", 2, ShipmentPhase.EN_TRANSITO),
                        step(OrderStatus.SHIPPED, STEP_ARRIVAL, "Madrid, ES", 6, ShipmentPhase.EN_DESTINO),
                        step(OrderStatus.SHIPPED, STEP_OUT_FOR_DELIVERY, "Madrid, ES", 8, ShipmentPhase.EN_REPARTO),
                        step(OrderStatus.DELIVERED, STEP_DELIVERY, "Madrid, ES", 9, ShipmentPhase.ENTREGADO)),
                false, ShipmentPhase.ENTREGADO, List.of());
    }

    /** Un paso ocurrido hace {@code hace} horas, para que el timeline salga en orden cronológico. */
    private static TrackingStep step(OrderStatus status, String description, String place, int issuedLongAgo,
            ShipmentPhase phase) {
        return new TrackingStep(status, description, place, Instant.now().minus(24L - issuedLongAgo, ChronoUnit.HOURS),
                phase, null);
    }

    private void returnTraceability(TrackingSnapshot snapshot) {
        when(fulfillment.track(anyString(), any(), anyString())).thenReturn(snapshot);
        // «Sincronizar» del panel salta el freno: en un doble de Mockito el método por defecto no delega.
        when(fulfillment.trackUnthrottled(anyString(), any(), anyString())).thenReturn(snapshot);
    }

    /* ==================================================================================
     *  Peticiones del cliente
     * ================================================================================== */

    private JsonNode quote(String channel) {
        String body = """
                {"country":"%s","region":null,"couponCode":null,"shippingOptionCode":%s,
                 "items":[{"productId":"%s","quantity":%d}]}
                """.formatted(COUNTRY, channel == null ? "null" : "\"" + channel + "\"", productId, UNITS);
        return body(client.post().uri(QUOTE).header(HttpHeaders.AUTHORIZATION, bearer(customerToken))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isOk());
    }

    private JsonNode payWithWallet(String channel) {
        String body = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET","shippingOptionCode":"%s",
                 "items":[{"productId":"%s","quantity":%d}]}
                """.formatted(addressId, channel, productId, UNITS);
        return body(client.post().uri(CHECKOUT).header(HttpHeaders.AUTHORIZATION, bearer(customerToken))
                // La clave de idempotencia es OBLIGATORIA en todo lo que mueve dinero: sin ella el
                // servidor responde 400. Un arnés de prueba es un cliente más y tiene que mandarla.
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body).exchange().expectStatus().isCreated());
    }

    private JsonNode myOrder(UUID orderId) {
        return body(client.get().uri(MY_ORDERS + orderId).header(HttpHeaders.AUTHORIZATION, bearer(customerToken))
                .exchange().expectStatus().isOk());
    }

    private JsonNode myTracking(UUID orderId) {
        return body(client.get().uri(MY_ORDERS + orderId + "/tracking")
                .header(HttpHeaders.AUTHORIZATION, bearer(customerToken)).exchange().expectStatus().isOk());
    }

    /* ==================================================================================
     *  Peticiones del administrador
     * ================================================================================== */

    /**
     * La cola de compras del administrador, ya desenvuelta de su página.
     *
     * <p><b>Esta vista pagina en servidor</b> y devuelve {@code {items, page, size, totalElements,
     * totalPages}}, no un array. Leer la raíz como si fuera la lista no da un error que lo diga: la
     * comprobación del tamaño veía los CINCO campos del sobre («expected size 1 but was 5») y el
     * acceso por índice devolvía nulo, con lo que el segundo caso moría en un
     * {@code NullPointerException} a cincuenta líneas de donde estaba el problema.
     */
    private JsonNode purchaseQueue() {
        JsonNode currentPage = body(client.get().uri(ADMIN_PURCHASES)
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenAdmin)).exchange().expectStatus().isOk());
        return currentPage.has("items") ? currentPage.get("items") : currentPage;
    }

    private JsonNode registerPurchase(UUID purchaseId) {
        return postAdmin(ADMIN_PURCHASES + "/" + purchaseId + "/bought",
                "{\"purchaseRef\":\"1688-000123\",\"costCny\":\"88.00\",\"shippingCny\":\"6.00\"}");
    }

    private JsonNode registerSupplierShipment(UUID purchaseId) {
        return postAdmin(ADMIN_PURCHASES + "/" + purchaseId + "/shipped",
                "{\"domesticTracking\":\"SF1234567890\",\"domesticCarrier\":\"SF\"}");
    }

    private JsonNode registerWarehouseReception(UUID purchaseId) {
        return postAdmin(ADMIN_PURCHASES + "/" + purchaseId + "/received", null);
    }

    private JsonNode confirmRepacking(UUID purchaseId) {
        return postAdmin(ADMIN_PURCHASES + "/pack-sheet/confirm", "[\"" + purchaseId + "\"]");
    }

    private int dispatch(UUID orderId) {
        return client.post().uri(ADMIN_ORDERS + orderId + "/forward")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenAdmin)).exchange().returnResult(Void.class).getStatus()
                .value();
    }

    private void syncTracking(UUID orderId) {
        client.post().uri(ADMIN_ORDERS + orderId + "/sync-tracking")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenAdmin)).exchange().expectStatus().isOk();
    }

    private JsonNode postAdmin(String uri, String bodyJson) {
        WebTestClient.RequestBodySpec request = client.post().uri(uri).header(HttpHeaders.AUTHORIZATION,
                bearer(tokenAdmin));
        WebTestClient.ResponseSpec reply = bodyJson == null
                ? request.exchange()
                : request.contentType(MediaType.APPLICATION_JSON).bodyValue(bodyJson).exchange();
        return body(reply.expectStatus().isOk());
    }

    /* ==================================================================================
     *  Lecturas de la base
     * ================================================================================== */

    private long customerBalance() {
        Long balance = jdbcTemplate.queryForObject("SELECT balance_usd_cents FROM wallet WHERE user_id = ?", Long.class,
                customerId);
        return balance == null ? 0L : balance;
    }

    private String orderStatus(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM customer_order WHERE id = ?", String.class, orderId);
    }

    private String orderWaybill(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT tracking_number FROM customer_order WHERE id = ?", String.class,
                orderId);
    }

    private String savedChannel(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT shipping_channel_code FROM customer_order WHERE id = ?",
                String.class, orderId);
    }

    private String purchaseStatus(UUID purchaseId) {
        return jdbcTemplate.queryForObject("SELECT status FROM supplier_purchase WHERE id = ?", String.class,
                purchaseId);
    }

    private int intOf(String sql, UUID id) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, id);
        return value == null ? 0 : value;
    }

    /** Asuntos de los correos encolados para el cliente, en orden. */
    private List<String> customerEmailSubjects() {
        return jdbcTemplate.queryForList(
                "SELECT subject FROM outbound_email WHERE to_address = ?" + " ORDER BY created_at ASC", String.class,
                customerEmail());
    }

    /** Cuántos avisos de paso intermedio del envío («Actualización de tu envío») ha recibido el cliente. */
    /** Avisos del buzón de la aplicación del comprador de ese tipo, con el pedido en su payload. */
    private int noticesInTheInbox(String eventType) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE event_type = ? AND payload ->> 'orderId' IS NOT NULL",
                Integer.class, eventType);
        return n == null ? 0 : n;
    }

    private int trackingNotices() {
        return (int) customerEmailSubjects().stream().filter(TRACKING_NOTICES::contains).count();
    }

    /**
     * El fichero de re-empaquetado se da por descargado y subido al OMS.
     *
     * <p>Marcar la compra como exportada es lo único que ese paso deja en el sistema, y sin ello la
     * confirmación se rechaza: el número de la orden de re-empaquetado lo devuelve el OMS al importar el
     * fichero, así que no puede existir antes. Generar el .xls no aporta nada a lo que aquí se certifica y
     * tiene su propia prueba.
     */
    private void markAsExported(UUID purchaseId) {
        jdbcTemplate.update("UPDATE supplier_purchase SET exported_at = now() WHERE id = ?", purchaseId);
    }

    /* ==================================================================================
     *  Siembra del escenario
     * ================================================================================== */

    private String customerEmail() {
        return "compra-" + customerId + "@nx036.local";
    }

    private void insertUser(UUID id, String email) {
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', now(), now())", id, email);
    }

    private void creditWallet(UUID id, long cents) {
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents,"
                + " currency_default, status, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())", id, cents);
    }

    /**
     * Producto con TODO lo que la aduana exige, porque sin ello el despacho se corta antes de empezar:
     * nombre en inglés, nombre en chino con ideogramas de verdad, partida arancelaria, peso y precio.
     * Lleva proveedor porque es lo que agrupa la compra en 1688.
     */
    private UUID insertDeclarableProduct() {
        UUID supplierId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO supplier (id, external_id, source, name, created_at, updated_at)"
                        + " VALUES (?, ?, '1688', 'Proveedor de prueba', now(), now())",
                supplierId, "sup-" + supplierId);

        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update("INSERT INTO product (id, slug, external_id, source, supplier_id, title_zh,"
                + " status, moq, base_price, currency, hs_code, weight_grams, created_at, updated_at)"
                + " VALUES (?, ?, ?, '1688', ?, '棉质T恤', 'ACTIVE', 1, ?::numeric, 'USD', '610910', 500,"
                + " now(), now())", id, "producto-" + suffix, "ext-" + suffix, supplierId, BASE_PRICE);

        insertTranslation(id, "es", "Camiseta de algodón");
        insertTranslation(id, "en", "Cotton T-Shirt");
        insertTranslation(id, "zh", "棉质T恤");
        return id;
    }

    private void insertTranslation(UUID productId, String language, String title) {
        jdbcTemplate.update("INSERT INTO product_translation (id, product_id, language, title, created_at,"
                + " updated_at) VALUES (gen_random_uuid(), ?, ?, ?, now(), now())", productId, language, title);
    }

    private void insertVat(String country, int rateBps) {
        jdbcTemplate.update(
                "INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active,"
                        + " created_at, updated_at) VALUES (gen_random_uuid(), ?, 'IVA', ?, true, now(), now())",
                country, rateBps);
    }

    /**
     * Regla de aduana del destino con el derecho por partida en USD.
     *
     * <p>El importe real es de 3 EUR y depende de la tasa del día; aquí se siembra su equivalente en
     * dólares para que el número esperado no cambie con el cambio. La franquicia se deja a cero —«sin
     * configurar»— porque lo que se certifica es el recorrido de la compra, no el umbral de importación.
     */
    private void insertCustomsRule(String country, int dutyUsdCents) {
        jdbcTemplate.update("INSERT INTO country_customs_rule (id, country_code, tax_mode, de_minimis_amount,"
                + " de_minimis_currency, over_threshold_policy, per_article_fee_amount,"
                + " per_article_fee_currency, active, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, 'DDP', 0, 'USD', 'SURCHARGE', ?::numeric, 'USD', true,"
                + " now(), now())", country, BigDecimal.valueOf(dutyUsdCents, 2).toPlainString());
    }

    private UUID createAddress() {
        String body = """
                {"fullName":"Comprador de prueba","phone":"+34600000000","line1":"Gran Via 1",
                 "city":"Madrid","state":"M","postalCode":"28013","country":"%s","isDefault":true}
                """.formatted(COUNTRY);
        JsonNode created = body(client.post().uri(ADDRESSES).header(HttpHeaders.AUTHORIZATION, bearer(customerToken))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isCreated());
        return UUID.fromString(created.get("id").asText());
    }

    /* ==================================================================================
     *  Utilidades
     * ================================================================================== */

    private JsonNode body(WebTestClient.ResponseSpec reply) {
        String text = reply.expectBody(String.class).returnResult().getResponseBody();
        try {
            return JSON.readTree(text == null ? "{}" : text);
        } catch (JacksonException e) {
            throw new IllegalStateException("Respuesta no es JSON: " + text, e);
        }
    }

    private static int cents(JsonNode node, String field) {
        JsonNode value = node.get(field);
        assertThat(value).as("falta el campo monetario «%s» en la respuesta: %s", field, node).isNotNull();
        return value.decimalValue().movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /** Céntimos de un importe ya formateado por el backend ("$62.29"). */
    private static int textCents(String formatted) {
        String cleaned = formatted.replace(",", "").replaceAll("[^0-9.\\-]", "");
        return new BigDecimal(cleaned).movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /** Las descripciones del timeline de seguimiento, en el orden en que las ve el cliente. */
    private static List<String> descriptionsOf(JsonNode tracking) {
        List<String> steps = new ArrayList<>();
        tracking.get("events").forEach(event -> steps.add(event.get("description").asText()));
        return steps;
    }
}
