package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import com.nx036.dropshipping.catalog.application.service.CustomsDataCheck;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.domain.enums.EuropeanUnion;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.application.service.DeclarationLine;
import com.nx036.dropshipping.customs.application.service.DutyParcel;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.application.port.ParcelPlanner;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentChannel;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentMessage;
import com.nx036.dropshipping.fulfillment.domain.enums.PackServiceType;
import com.nx036.dropshipping.fulfillment.domain.enums.SplitReason;
import com.nx036.dropshipping.identity.domain.model.StreetAddress;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.enums.OrderMessage;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.enums.PaymentStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.model.Payment;
import com.nx036.dropshipping.orders.domain.repository.PaymentRepository;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nx036.dropshipping.shipping.application.service.CarrierRateService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.OrderDeclaredValue;
import com.nx036.dropshipping.shipping.application.service.ParcelAggregator;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.application.service.ShippingPlan;
import com.nx036.dropshipping.shipping.application.service.SplitByClass;
import com.nx036.dropshipping.shipping.application.service.SplitByDeclaredCap;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.YunExpressClient;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.YunExpressRequests;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Proveedor de fulfillment con <b>YunExpress</b> (云途) — carrier ACTIVO del sistema.
 *
 * <p>Implementa {@link FulfillmentProvider}. Fue la única implementación durante mucho tiempo; desde
 * noviembre de 2026 convive con {@code FourPxFulfillmentService}, así que <b>nada de aquí puede dar por
 * hecho que es el único</b>: la cobertura, la tarifa y los límites por canal se consultan ya por
 * transportista. Sigue siendo <b>mock-first</b>: con {@code nexadrop.yunexpress.enabled=false} (por defecto) o sin
 * credenciales, genera datos deterministas — cobertura/tarifa desde la tabla de zonas y un tracking simulado
 * que avanza con el tiempo — para que TODO el flujo (despacho → en camino → entregado) funcione sin API real.
 * Activándolo, las ramas {@code real*} llaman a la Open Platform vía {@link YunExpressClient}:
 * <ul>
 *   <li>tarifa: {@code /v1/price-trial/get}, sumando los conceptos de coste de cada canal;</li>
 *   <li>envío: {@code /v1/order/package/create} + suscripción al push de trazabilidad;</li>
 *   <li>seguimiento: {@code /v1/track-service/info/get}, mapeado con {@link YunExpressTrackNode};</li>
 *   <li>etiqueta y anulación: {@code /v1/order/label/get} y {@code /v1/order/cancel}.</li>
 * </ul>
 *
 * <p>La cotización cae a la tabla de zonas si YunExpress no recomienda canal, para que un problema del
 * transportista no bloquee el checkout. La creación del envío, en cambio, sí propaga el error: dar un
 * pedido por despachado sin guía real dejaría al cliente sin nada que seguir.
 *
 * <p><b>Impuestos:</b> YunExpress usa canales <b>DDP</b> (aranceles/IVA incluidos, los paga el comercio) o
 * <b>DDU</b> (los paga el destinatario), y <b>IOSS</b> para el IVA de la UE. El modo por defecto y el IOSS se
 * configuran en {@code nexadrop.yunexpress.*}; el IOSS solo viaja en el envío cuando el pedido no supera el
 * umbral de minimis del destino.
 *
 * <p>Nota de cobertura: se reutiliza la tabla {@code cainiao_shipping_zone} (datos genéricos de país: base,
 * por-kg, ETA) como fuente de zonas mientras no exista una tabla propia de canales de YunExpress.
 */
@Slf4j
@Service
// @Primary queda como seguro por si mañana hay más de un FulfillmentProvider: sin él el contexto no
// arranca por ambigüedad. Hoy solo existe YunExpress, que es quien despacha todos los pedidos; lo que
// decide de verdad qué transportista lleva cada pedido es FulfillmentRouter, que los recibe en lista.
@Primary
@RequiredArgsConstructor
public class YunExpressFulfillmentService implements FulfillmentProvider, ParcelPlanner {

    /**
     * Cómo se llama este transportista dentro de la plataforma. Es lo que se guarda en el pedido al cobrar
     * y lo que decide, al despachar, a quién se le pide la guía.
     *
     * <p>Hay que declararlo aunque parezca redundante: {@code FulfillmentProvider.nombre()} trae
     * {@code DESCONOCIDO} por defecto, y con ese valor el pedido no sabría de quién es, la pantalla
     * enseñaría «Transporte estándar» en vez del nombre real y el despacho no encontraría a nadie a quien
     * pedirle la guía. El mismo texto que ya usan la migración v147 y el enum de la pantalla.
     */
    public static final String NAME = "YUNEXPRESS";

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String SHIPPED = "SHIPPED";
    private static final String SUCCESS = "success";
    private static final String RESULT = "result";

    /** Nombre de cara al cliente, sin exponer la marca del transportista. */
    private static final String CARRIER_NAME = "Standard Shipping";

    /** Como se le nombra al equipo: el comprador ve {@link #CARRIER_NAME}. */
    private static final String CARRIER_LABEL = "YunExpress";

    /** Canal de mercancía general que se ofrece en modo simulado cuando no hay uno fijado en configuración. */
    static final String SIMULATED_CHANNEL = "THPHR";
    /**
     * La divisa en la que tarifa YunExpress, con el código que entiende la tabla de cambios.
     *
     * <p><b>Es CNY y no «RMB».</b> El transportista devuelve «RMB» en sus respuestas —el nombre
     * coloquial del yuan— pero {@code currency_rate} guarda el código ISO. Pasarle «RMB» hacía que
     * la conversión fallara con «Falta la tasa de cambio de la divisa de origen», la cotización se
     * quedara sin ninguna opción y el checkout dijera que no se envía a España.
     */
    private static final String CARRIER_CURRENCY = "CNY";

    /** Etiqueta del servicio de prepago tal y como la nombra el transportista en su documentación. */
    private static final String PREPAID_VAT_LABEL = "云途预缴";

    /** Marca declarada SIEMPRE (decision del dueno): la columna brand del catalogo es la fabrica de 1688. */
    private static final String BRAND_UNBRANDED = "Unbranded";
    private static final String PLATFORM_NAME = "NX036";
    /** W = mercancia de compra en linea. */
    private static final String GOODS_TYPE_ONLINE = "W";

    /** Prefijo de las propiedades que permiten reapuntar una ruta de la Open Platform sin tocar código. */
    private static final String ROUTE_PROPERTY_PREFIX = "nexadrop.yunexpress.path.";

    private final CarrierShippingZoneRepository zoneRepository;
    private final YunExpressClient client;
    private final CustomsValuationService customsValuation;
    private final CustomsDutyLinesService customsDutyLines;
    /** Para la declaración aduanera por línea: nombre EN/ZH, partida, material, uso y peso del artículo. */
    private final ProductRepository productRepository;
    /** La tarifa de YunExpress llega en su divisa (RMB); el sistema cotiza en céntimos USD. */
    private final CurrencyRateService currencyRateService;
    /** Para saber si el entorno es productivo y, por tanto, si el modo simulado está permitido. */
    private final Environment environment;
    /**
     * Peso máximo por bulto y divisor volumétrico de cada canal en cada país. Puede llegar nulo en
     * pruebas unitarias que no tocan la tabla —como {@link #environment}—, y entonces se usan los
     * escalares de configuración, que es exactamente lo que hace el propio resolutor con un canal que no
     * está sembrado.
     */
    private final CarrierChannelLimitService channelLimits;
    /**
     * La tarifa guardada, con la que se cotiza sin llamar al transportista. Como {@link #channelLimits},
     * puede llegar nula en pruebas unitarias que no tocan la tabla; entonces se cotiza en vivo, que es
     * lo que se hacía antes de que esta tabla existiera.
     */
    private final CarrierRateService carrierRateService;
    /**
     * Qué se le declara a la aduana. Vive fuera del proveedor porque los DOS transportistas tienen que
     * declarar exactamente lo mismo: el derecho de 3 EUR se cobra por línea de declaración, y la clave
     * que agrupa esas líneas es la misma con la que el checkout contó lo que se le cobró al comprador.
     */
    private final OrderDeclaration declaration;
    /**
     * Revalida el canal del pedido contra el contrato justo antes de emitir cada guía. Es lo que impide
     * que un pedido salga por un canal que ya no admite su mercancía —o por uno elegido a ciegas.
     */
    private final ShipmentChannel shipmentChannel;

    /** Pagos del pedido, para declarar la transaccion de Stripe/PayPal. Nulo en pruebas unitarias que no la usan. */
    @Autowired(required = false)
    private PaymentRepository paymentRepository;

    @Value("${nexadrop.yunexpress.enabled:false}")
    private boolean enabled;
    /**
     * Remitente (NX036 LLC) que se declara en el alta. La API exige nombre, pais, provincia, ciudad, direccion, CP y
     * telefono: ver {@link #senderGaps()}.
     */
    @Value("${nexadrop.yunexpress.sender.first-name:NX036 LLC}")
    private String senderFirstName = "NX036 LLC";
    @Value("${nexadrop.yunexpress.sender.last-name:}")
    private String senderLastName = "";
    @Value("${nexadrop.yunexpress.sender.company:NX036 LLC}")
    private String senderCompany = "NX036 LLC";
    @Value("${nexadrop.yunexpress.sender.country-code:US}")
    private String senderCountryCode = "US";
    @Value("${nexadrop.yunexpress.sender.province:WY}")
    private String senderProvince = "WY";
    @Value("${nexadrop.yunexpress.sender.city:Sheridan}")
    private String senderCity = "Sheridan";
    @Value("${nexadrop.yunexpress.sender.address:30 N Gould St, Ste R}")
    private String senderAddress = "30 N Gould St, Ste R";
    @Value("${nexadrop.yunexpress.sender.postal-code:82801}")
    private String senderPostalCode = "82801";
    @Value("${nexadrop.yunexpress.sender.phone:}")
    private String senderPhone = "";
    @Value("${nexadrop.yunexpress.sender.email:support@nx036.com}")
    private String senderEmail = "support@nx036.com";
    /** Plataforma de venta que se declara: la web de la tienda y su correo de soporte. */
    @Value("${nexadrop.yunexpress.platform.url:https://nx036.com}")
    private String platformUrl = "https://nx036.com";
    @Value("${nexadrop.yunexpress.platform.email:support@nx036.com}")
    private String platformEmail = "support@nx036.com";
    /** DDP = impuestos incluidos (los paga el comercio); DDU = los paga el destinatario en destino. */
    @Value("${nexadrop.yunexpress.default-tax-mode:DDP}")
    private String defaultTaxMode;
    /** Número IOSS del comercio para despacho de IVA en la UE (pedidos <=150 EUR). Vacío = sin IOSS. */
    @Value("${nexadrop.yunexpress.ioss-number:}")
    private String iossNumber;

    /**
     * Código del servicio adicional con el que se le pide al transportista que prepague el IVA con su
     * propio IOSS ({@code V1} = 云途预缴). Vaciarlo desactiva la petición.
     */
    @Value("${nexadrop.yunexpress.prepaid-vat-service-code:V1}")
    private String prepaidVatServiceCode = "V1";
    /** Minutos por etapa del tracking simulado (mock) — pon un valor pequeño para ver el avance en demo. */
    @Value("${nexadrop.yunexpress.mock-stage-minutes:2}")
    private long mockStageMinutes;
    /**
     * Divisor del peso volumétrico <b>de reserva</b>: kg = L×W×H(cm) / divisor. 6000 es el estándar de
     * aéreo/small parcel, pero no vale para todas las líneas —la de ropa no aplica volumétrico y la de
     * carga general divide entre 8000—, así que el divisor real sale de {@link CarrierChannelLimitService}
     * y éste solo cubre los canales que no están en la tabla.
     */
    @Value("${nexadrop.yunexpress.volumetric-divisor:6000}")
    private double volumetricDivisor;
    /** Volumen (cm³) a partir del cual el transportista aplica peso volumétrico. Por debajo, factura el real. */
    @Value("${nexadrop.yunexpress.volumetric-min-cm3:6000}")
    private double volumetricMinCm3;
    /**
     * Producto logístico (canal) fijado a mano. Vacío = se elige automáticamente el más barato de los que
     * devuelve la simulación de tarifa. Los códigos salen de {@code /v1/basic-data/products/getlist}.
     */
    @Value("${nexadrop.yunexpress.product-code:}")
    private String productCode;
    /**
     * Grupo de producto al que se restringe la simulación (DH快递, EM经济, MA挂号, SP专线...). Vacío = todos.
     * Sirve para no cotizar por un canal que el contrato no cubre.
     */
    @Value("${nexadrop.yunexpress.product-group-code:}")
    private String productGroupCode;
    /**
     * Canales que el contrato permite usar, separados por comas (p. ej. {@code FZZXR,THPHR}). Vacío = no
     * se filtra, que es lo que necesita el entorno de pruebas —su canal {@code BPA} no existe en
     * producción— y cualquier cuenta sin esta restricción.
     *
     * <p>Existe porque el transportista cotiza más líneas de las que se pueden usar y cada una admite
     * una clase de mercancía: la de ropa solo textil, las económicas carga general, y las hay de
     * cosmética o de artículos con batería. Ver {@link #contractedRates}.
     */
    @Value("${nexadrop.yunexpress.allowed-product-codes:}")
    private String allowedProductCodes;
    /** Formato de la etiqueta que se pide al crear el envío: PDF, ZPL o PNG. */
    @Value("${nexadrop.yunexpress.label-type:PDF}")
    private String labelType;
    /** ¿Suscribir cada guía al push de trazabilidad al crearla? Requiere el webhook registrado. */
    @Value("${nexadrop.yunexpress.tracking-subscription-enabled:true}")
    private boolean trackingSubscriptionEnabled;
    /** Modo de suscripción: A = trazabilidad completa, F = solo origen, L = solo reparto final. */
    @Value("${nexadrop.yunexpress.tracking-subscribe-type:A}")
    private String trackingSubscribeType;
    /**
     * Segundos que se espera a la simulación de tarifa. Es corto a propósito: la cotización está en el
     * camino del checkout y hay un fallback local inmediato, así que más vale tarifar por la tabla de
     * zonas que dejar al cliente esperando a que YunExpress conteste.
     */
    @Value("${nexadrop.yunexpress.quote-timeout-seconds:5}")
    private long quoteTimeoutSeconds;
    /**
     * Peso máximo por bulto <b>de reserva</b>. El bueno sale de {@link CarrierChannelLimitService}, que
     * lo resuelve por (canal, país) porque el transportista lo publica así: 30 kg a España y 15 kg a
     * Dinamarca en la misma línea de ropa. Este escalar solo se usa cuando el canal no está en la tabla
     * —el {@code BPA} del entorno de pruebas, que no admite más de 2 kg— o en pruebas unitarias sin
     * resolutor. Con 0 no se reparte: todo el pedido viaja en un único envío.
     */
    @Value("${nexadrop.yunexpress.max-parcel-weight-grams:0}")
    private int maxParcelWeightGrams;
    @Value("${nexadrop.yunexpress.max-parcel-value-cents:0}")
    private int maxParcelValueCents;
    @Value("${nexadrop.yunexpress.max-parcel-units:0}")
    private int maxParcelUnits;

    /**
     * Ruta de la Open Platform usada por el flujo (ver open.yunexpress.cn → API字典). No van cableadas:
     * se resuelven contra {@code nexadrop.yunexpress.path.*} y la ruta de la spec vigente es solo el valor
     * por defecto, así que versionar un endpoint del transportista es cambiar una property y no publicar
     * una versión (java:S1075). Sin {@code Environment} (pruebas unitarias) se usa la de la spec.
     */
    private String route(String name, String specDefault) {
        return environment == null ? specDefault : environment.getProperty(ROUTE_PROPERTY_PREFIX + name, specDefault);
    }

    private String pathPriceTrial() {
        return route("price-trial", "/v1/price-trial/get");
    }

    private String pathCreate() {
        return route("create", "/v1/order/package/create");
    }

    private String pathTrack() {
        return route("track", "/v1/track-service/info/get");
    }

    private String pathLabel() {
        return route("label", "/v1/order/label/get");
    }

    private String pathCancel() {
        return route("cancel", "/v1/order/cancel");
    }

    private String pathSubscribe() {
        return route("subscribe", "/v1/track-service/subscribe-by-order");
    }

    private String pathProducts() {
        return route("products", "/v1/basic-data/products/getlist");
    }

    private boolean isActive() {
        return enabled && client.hasCredentials();
    }

    /**
     * ¿Está permitido el modo simulado en este entorno? Solo fuera de producción.
     *
     * <p>El mock inventa una guía y hace avanzar el tracking solo hasta "entregado". En desarrollo es lo
     * que permite recorrer el flujo entero sin API; en producción sería un desastre silencioso: si
     * caducan las credenciales o alguien deja {@code enabled=false}, la plataforma daría por entregados
     * pedidos que nunca se enviaron —y mandaría al cliente el correo de entrega—. Por eso en producción
     * se prefiere fallar y que el pedido quede pendiente a la vista del admin.
     */
    private boolean mockAllowed() {
        return !environment.acceptsProfiles(Profiles.of("pro", "pre"));
    }

    // ── Cobertura ────────────────────────────────────────────────────────────────────────────────

    @Override
    public String name() {
        return NAME;
    }

    /** YunExpress emite cada bulto por su canal: soporta el pedido dividido por clase. */
    @Override
    public boolean allowsSplitShipment() {
        return true;
    }

    @Override
    public boolean isSupported(String countryCode) {
        return zone(countryCode).isPresent();
    }

    @Override
    public List<SupportedCountry> supportedCountries() {
        return zoneRepository.findByCarrierIgnoreCaseAndEnabledTrueOrderByCountryNameAsc(NAME).stream()
                .map(z -> new SupportedCountry(z.getCountryCode(), z.getCountryName())).toList();
    }

    /**
     * Lo que cotiza cada canal utilizable para un peso limpio, en RMB: {@code canal -> importe}.
     *
     * <p>Se pide SIN dimensiones a propósito: lo que se mide es la tarifa por peso, y el
     * volumétrico lo aplica después quien cotiza con el divisor de cada canal.
     *
     * <p>Devuelve ya filtrado por lo que el contrato permite y por lo que puede cumplir el DDP, que es
     * exactamente el conjunto de canales que se le pueden ofrecer a un comprador.
     *
     * @see com.nx036.dropshipping.shipping.application.service.CarrierRateSyncService
     */
    @Override
    public Map<String, Poll> probeRateRmb(String countryCode, int grams) {
        Map<String, Poll> out = new LinkedHashMap<>();
        for (RateOption r : rateOptions(countryCode, ParcelSpec.ofWeight(grams), grams)) {
            out.put(r.productCode(), new Poll(r.amount(), r.productName(), r.etaMinDays(), r.etaMaxDays()));
        }
        return out;
    }

    private Optional<CarrierShippingZoneEntity> zone(String countryCode) {
        if (countryCode == null || countryCode.isBlank()) {
            return Optional.empty();
        }
        return zoneRepository.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(NAME, countryCode.trim())
                .filter(CarrierShippingZoneEntity::isEnabled);
    }

    // ── Cotización ───────────────────────────────────────────────────────────────────────────────

    @Override
    public ShippingQuote quote(String countryCode, ParcelSpec parcel) {
        Optional<CarrierShippingZoneEntity> z = zone(countryCode);
        if (z.isEmpty()) {
            return ShippingQuote.unsupported(countryCode);
        }
        CarrierShippingZoneEntity zn = z.get();
        // Al cotizar todavía no hay canal elegido —se pregunta justo para saber cuáles hay—, así que se
        // pesa con el canal fijado en configuración; sin él, con la configuración global.
        int chargeableGrams = chargeableWeightGrams(parcel, defaultChannel(), zn.getCountryCode());
        if (isActive()) {
            // Todas las formas de envío utilizables, no solo la más barata: el cliente elige en el
            // checkout entre precio y plazo, que es lo que cambia de un canal a otro.
            List<ShippingOption> options = shippingOptions(zn, parcel, chargeableGrams);
            if (!options.isEmpty()) {
                // Sin elección explícita se cobra la primera, que es la más barata utilizable.
                ShippingOption cheapest = options.getFirst();
                return new ShippingQuote(true, zn.getCountryCode(), cheapest.amountUsdCents(), CARRIER_NAME,
                        CARRIER_NAME, cheapest.etaMinDays(), cheapest.etaMaxDays(), zn.getZone(), options);
            }
        }
        double kg = Math.max(0.1, chargeableGrams / 1000.0);
        int amount = zn.getBaseCents() + (int) Math.round(zn.getPerKgCents() * kg);
        if (!isActive() && mockAllowed()) {
            // Modo simulado (local y pruebas): sin transportista real la tabla de zonas ES la tarifa, y se
            // ofrece como UNA opción con un canal de mercancía general. Sin esto no habría ningún canal
            // por el que despachar y no se podría crear ni un pedido de prueba. Nunca llega a pre ni pro:
            // allí la tabla de zonas es solo una reserva y NO es comprable (ver FulfillmentRouter).
            String channel = defaultChannel().isBlank() ? SIMULATED_CHANNEL : defaultChannel();
            ShippingOption simulated = new ShippingOption(channel,
                    FulfillmentMessage.SIMULATED_CARRIER.of(LocaleHolder.get()), amount, zn.getEtaMinDays(),
                    zn.getEtaMaxDays());
            return new ShippingQuote(true, zn.getCountryCode(), amount, CARRIER_NAME, CARRIER_NAME, zn.getEtaMinDays(),
                    zn.getEtaMaxDays(), zn.getZone(), List.of(simulated));
        }
        return new ShippingQuote(true, zn.getCountryCode(), amount, CARRIER_NAME, CARRIER_NAME, zn.getEtaMinDays(),
                zn.getEtaMaxDays(), zn.getZone());
    }

    /**
     * Las formas de envío que se le pueden ofrecer al cliente para ese destino y bulto, de más barata a
     * más cara y ya sin las que no pueden cumplir el DDP.
     *
     * <p>El plazo sale del propio canal, no de la tabla de zonas: cada uno tarda lo suyo y enseñar el de
     * la tabla prometería una fecha que no es la del envío que se está cobrando.
     *
     * <p>Lista vacía si el transportista no cotiza nada utilizable o si falla la llamada — nunca una
     * excepción: la cotización no puede tumbar el checkout, y el llamante cae a la tabla de zonas.
     */
    List<ShippingOption> shippingOptions(CarrierShippingZoneEntity zone, ParcelSpec parcel, int chargeableGrams) {
        List<ShippingOption> fromTable = storedRateOptions(zone.getCountryCode(), parcel);
        if (!fromTable.isEmpty()) {
            return fromTable;
        }
        List<RateOption> rates = rateOptions(zone.getCountryCode(), parcel, chargeableGrams);
        List<ShippingOption> out = new ArrayList<>();
        for (RateOption rate : rates) {
            BigDecimal usd = currencyRateService.toUsd(rate.amount(), rate.currency());
            if (usd == null) {
                log.warn("YunExpress: no se pudo convertir {} {} a USD para {}", rate.amount(), rate.currency(),
                        zone.getCountryCode());
                continue;
            }
            int cents = usd.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue();
            out.add(new ShippingOption(rate.productCode(), rate.productName(), cents, rate.etaMinDays(),
                    rate.etaMaxDays()));
        }
        return out;
    }

    /**
     * Las mismas opciones, pero calculadas con la tarifa guardada en vez de preguntándoselas al
     * transportista. Lista vacía si todavía no se ha medido ese destino, y entonces manda la llamada.
     *
     * <p>Esto es lo que permite enseñar el porte en un listado: cuesta una multiplicación por canal y
     * no una llamada por producto. La tarifa la refresca un cron cada tres horas, y lo que se cobra
     * de verdad se contrasta en vivo al confirmar el pedido.
     *
     * <p><b>Aquí el peso facturable se calcula POR CANAL</b>, con el divisor de cada uno, y no con uno
     * solo para todos como hace la llamada. Es más fiel: la línea de ropa no cobra volumétrico y la de
     * carga general divide entre 8000, así que un bulto voluminoso cuesta lo mismo por la primera y
     * bastante más por la segunda.
     */
    private List<ShippingOption> storedRateOptions(String countryCode, ParcelSpec parcel) {
        if (carrierRateService == null) {
            return List.of();
        }
        List<ShippingOption> out = new ArrayList<>();
        // UNA opción por canal, no una por fila: cada canal tiene dieciséis tramos guardados y
        // recorrerlos todos ofrecería el mismo canal dieciséis veces en el checkout.
        for (String channel : carrierRateService.channelsOf(NAME, countryCode)) {
            int billables = chargeableWeightGrams(parcel, channel, countryCode);
            CarrierRateEntity rate = carrierRateService.rateFor(NAME, channel, countryCode, billables).orElse(null);
            if (rate == null) {
                continue;
            }
            BigDecimal rmb = carrierRateService.freightRmb(NAME, channel, countryCode, billables).orElse(null);
            if (rmb == null) {
                continue;
            }
            BigDecimal usd = currencyRateService.toUsd(rmb, CARRIER_CURRENCY);
            if (usd == null) {
                log.warn("YunExpress: no se pudo convertir {} RMB a USD para {}", rmb, countryCode);
                continue;
            }
            int cents = usd.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue();
            out.add(new ShippingOption(channel, rate.getChannelName(), cents, rate.getMinDays(), rate.getMaxDays()));
        }
        out.sort(Comparator.comparingInt(ShippingOption::amountUsdCents));
        return out;
    }

    /**
     * Peso FACTURABLE sin saber por qué canal viaja: se usa el divisor de la configuración. Queda para
     * los llamantes que de verdad no lo conocen.
     */
    int chargeableWeightGrams(ParcelSpec parcel) {
        return chargeableWeightGrams(parcel, null, null);
    }

    @Override
    public int billableWeight(ParcelSpec parcel, String channel, String countryCode) {
        return chargeableWeightGrams(parcel, channel, countryCode);
    }

    /**
     * Peso FACTURABLE del bulto en gramos: el mayor entre el peso real y el volumétrico
     * ({@code L×W×H cm / divisor}), que es como tarifa el transportista, y nunca por debajo del mínimo
     * facturable del destino.
     *
     * <p><b>El volumétrico no se aplica en todos los canales, y donde se aplica no siempre divide entre
     * lo mismo.</b> La línea de ropa factura el peso real en todos los países
     * («所有国家：包裹实际重量不计材积») y la de carga general divide entre 8000, no entre los 6000 del aéreo
     * estándar. Por eso el divisor sale de {@code (canal, país)}: aplicarlo donde el transportista no lo
     * cobra encarece el envío al cliente por un dato que dice lo contrario, y usar un divisor menor del
     * real deja la diferencia contra el margen cuando el carrier repesa en almacén.
     *
     * <p>El volumétrico sigue entrando solo a partir de {@link #volumetricMinCm3}: las líneas de small
     * parcel no lo aplican a bultos pequeños comprimidos en bolsa.
     *
     * @param channelCode canal del transportista; vacío = todavía no se sabe, manda la configuración
     * @param countryCode país de destino (ISO-2)
     */
    int chargeableWeightGrams(ParcelSpec parcel, String channelCode, String countryCode) {
        ChannelLimit limit = limitsFor(channelCode, countryCode);
        int real = Math.max(1, parcel.weightGrams());
        int billable = Math.max(real, limit.minBillableGrams());
        double volumeCm3 = parcel.volumeCm3();
        if (volumeCm3 < volumetricMinCm3 || !limit.appliesVolumetric()) {
            return billable;
        }
        int volumetric = (int) Math.round(volumeCm3 / limit.volumetricDivisor() * 1000.0);
        return Math.max(billable, volumetric);
    }

    /**
     * Límites del canal en ese destino. Sin resolutor (pruebas unitarias) se responde con los escalares
     * de configuración, que es el mismo último recurso que aplica él con un canal sin sembrar.
     */
    private ChannelLimit limitsFor(String channelCode, String countryCode) {
        if (channelLimits != null) {
            return channelLimits.resolve(NAME, channelCode, countryCode);
        }
        return new ChannelLimit(channelCode, countryCode, maxParcelWeightGrams, (int) volumetricDivisor, 0, 0, 0, 0,
                false, CarrierChannelLimitService.LimitSource.GLOBAL);
    }

    /**
     * {@code package_type} de YunExpress: {@code C} = 普货 (carga general), {@code E} = 带电 (con batería),
     * {@code F} = 特货 (mercancía especial). Determina qué canales pueden cotizar el bulto.
     */
    static String packageType(ParcelSpec parcel) {
        return parcel.withBattery() ? "E" : "C";
    }

    /**
     * Un canal cotizado por {@code /v1/price-trial/get}: código y nombre del producto logístico, coste
     * total y plazo. La respuesta de YunExpress viene desglosada por CONCEPTO de coste ({@code fee_name}:
     * flete, registro, arancel...), así que se agrupa por {@code product_code} y se suman los conceptos —
     * quedarse con una sola línea cotizaría el envío por debajo del coste real.
     */
    record RateOption(String productCode, String productName, BigDecimal amount, String currency, int etaMinDays,
            int etaMaxDays) {
    }

    /**
     * Tarifa real vía YunExpress (céntimos USD), o {@code null} si no hay canal disponible o la llamada
     * falla — en ese caso el llamante cae a la tabla de zonas y el checkout sigue funcionando.
     */
    private Integer tryRealShippingCents(CarrierShippingZoneEntity zone, ParcelSpec parcel, int chargeableGrams) {
        RateOption best = cheapestRate(zone.getCountryCode(), parcel, chargeableGrams);
        if (best == null) {
            return null;
        }
        BigDecimal usd = currencyRateService.toUsd(best.amount(), best.currency());
        if (usd == null) {
            log.warn("YunExpress: no se pudo convertir {} {} a USD para {}", best.amount(), best.currency(),
                    zone.getCountryCode());
            return null;
        }
        return usd.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue();
    }

    /**
     * Simula la tarifa y devuelve el canal más barato. Devuelve {@code null} —sin propagar el fallo— si
     * YunExpress no recomienda ninguno: la cotización nunca debe tumbar el checkout.
     */
    RateOption cheapestRate(String countryCode, ParcelSpec parcel, int chargeableGrams) {
        List<RateOption> options = rateOptions(countryCode, parcel, chargeableGrams);
        return options.isEmpty() ? null : options.getFirst();
    }

    /**
     * Todas las tarifas utilizables del destino, de más barata a más cara. Devuelve lista vacía —nunca
     * excepción— si el transportista no recomienda ninguna o la llamada falla: la cotización no puede
     * tumbar el checkout.
     */
    List<RateOption> rateOptions(String countryCode, ParcelSpec parcel, int chargeableGrams) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("country_code", countryCode);
        query.put("weight", BigDecimal.valueOf(Math.max(1, chargeableGrams))
                .divide(BigDecimal.valueOf(1000), 3, RoundingMode.HALF_UP).toPlainString());
        query.put("weight_unit", "KG");
        query.put("package_type", packageType(parcel));
        if (parcel.hasDimensions()) {
            query.put("length", cm(parcel.lengthMm()));
            query.put("width", cm(parcel.widthMm()));
            query.put("height", cm(parcel.heightMm()));
            query.put("size_unit", "CM");
        }
        if (productGroupCode != null && !productGroupCode.isBlank()) {
            query.put("product_group_code", productGroupCode.trim());
        }
        try {
            JsonNode response = client.get(pathPriceTrial(), query, Duration.ofSeconds(quoteTimeoutSeconds));
            if (!response.path(SUCCESS).asBoolean(false)) {
                log.warn("YunExpress: sin tarifa para {} ({} g) -> {} {}", countryCode, chargeableGrams,
                        response.path("code").asText(""), response.path("msg").asText(""));
                return List.of();
            }
            // Solo entre los canales que pueden cumplir lo que se le prometió al cliente: donde el
            // transportista prepaga el IVA, los postales y los de Amazon quedan fuera aunque sean más
            // baratos. Si no queda ninguno, se devuelve null y el llamante cae a la tabla de zonas.
            // Dos filtros, en este orden: primero fuera los que no pueden cumplir lo prometido al cliente
            // (postales y Amazon donde el transportista prepaga el IVA), y después los que el contrato
            // no permite usar. Si no queda ninguno, el llamante cae a la tabla de zonas.
            return contractedRates(deliverableRates(parseRates(response.path(RESULT)),
                    customsValuation.carrierPrepaysVatFor(countryCode)), contractedChannels());
        } catch (RuntimeException e) {
            log.warn("YunExpress: fallo simulando tarifa para {} -> {}", countryCode, e.getMessage());
            return List.of();
        }
    }

    /**
     * Canales de correo postal. Son <b>DAP y no admiten declaración IOSS</b>
     * («邮局渠道为DAP模式（税费由收件人支付），暂不支持IOSS申报»), así que con ellos el IVA se lo
     * reclaman al destinatario aunque ya lo haya pagado en la tienda.
     */
    private static final Set<String> POSTAL_CHANNELS = Set.of("CNDWA", "EUB-SZ", "SZEMS", "SNETK");

    /** Sufijo de los canales que solo aceptan el IOSS de Amazon («该产品只支持使用亚马逊平台IOSS号下单»). */
    private static final String AMAZON_ONLY_SUFFIX = "-AMZ";

    /**
     * Canales que se le pueden ofrecer al cliente, del más barato al más caro.
     *
     * <p>Cuando el destino lleva el <b>IVA prepagado</b> por el transportista hay que descartar los que
     * no pueden cumplir esa promesa: los postales, que van DAP, y los de Amazon, que exigen un IOSS que
     * no es el nuestro. Y son de los más baratos, así que quedarse con «el más barato que cotice» los
     * elige a menudo —en Alemania, Italia, México, Brasil, Colombia y Argentina, medido contra la API—.
     *
     * <p>Fuera de ese régimen no se descarta nada: allí el impuesto lo paga el destinatario con cualquier
     * canal, y quitar los baratos solo encarecería el envío sin ganar nada a cambio.
     */
    static List<RateOption> deliverableRates(List<RateOption> rates, boolean prepaidVat) {
        if (rates == null || rates.isEmpty()) {
            return List.of();
        }
        return rates.stream().filter(r -> !prepaidVat || isCompatibleWithPrepaidVat(r.productCode()))
                .sorted(Comparator.comparing(RateOption::amount)).toList();
    }

    /**
     * Deja solo los canales que el contrato permite usar, conservando el orden por precio.
     *
     * <p>El transportista cotiza para la cuenta más líneas de las que se pueden usar, y cada una admite
     * una clase de mercancía distinta: la de ropa ({@code FZZXR}) solo textil en bolsa, las de carga
     * general ({@code THPHR}) mercancía normal sin batería, y las hay de cosmética, de artículos con
     * batería o de gran volumen. Ofrecer en el checkout un canal que luego no acepta lo que va dentro
     * es cobrar un envío y descubrir en el almacén que no se puede despachar.
     *
     * <p>La lista es CONFIGURACIÓN, no código: al ampliar el contrato se añade el canal en una variable
     * de entorno, sin desplegar. <b>Vacía = no se filtra nada</b>, que es lo que necesitan el entorno de
     * pruebas —cuyo canal {@code BPA} no existe en producción— y cualquier cuenta sin esta restricción.
     *
     * <p>La comparación es exacta: {@code FZZXR-AMZ} es la misma línea por la red de Amazon y exige SU
     * número de IOSS, así que parecerse no basta para poder usarla.
     */
    /** Los canales contratados, leídos de la configuración. Conjunto vacío = sin restricción. */
    private Set<String> contractedChannels() {
        if (allowedProductCodes == null || allowedProductCodes.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(allowedProductCodes.split(",")).map(String::trim).filter(c -> !c.isEmpty())
                .map(c -> c.toUpperCase(Locale.ROOT)).collect(Collectors.toSet());
    }

    static List<RateOption> contractedRates(List<RateOption> rates, Set<String> allowed) {
        if (rates == null || rates.isEmpty()) {
            return List.of();
        }
        if (allowed == null || allowed.isEmpty()) {
            return rates;
        }
        Set<String> normalized = allowed.stream().filter(c -> c != null && !c.isBlank())
                .map(c -> c.trim().toUpperCase(Locale.ROOT)).collect(Collectors.toSet());
        if (normalized.isEmpty()) {
            return rates;
        }
        return rates.stream().filter(
                r -> r.productCode() != null && normalized.contains(r.productCode().trim().toUpperCase(Locale.ROOT)))
                .toList();
    }

    private static boolean isCompatibleWithPrepaidVat(String productCode) {
        if (productCode == null || productCode.isBlank()) {
            return false;
        }
        String code = productCode.trim().toUpperCase(Locale.ROOT);
        return !POSTAL_CHANNELS.contains(code) && !code.endsWith(AMAZON_ONLY_SUFFIX);
    }

    /** Agrupa las líneas de coste por canal y suma sus importes; el plazo viene como "3-8" días. */
    static List<RateOption> parseRates(JsonNode result) {
        Map<String, RateOption> byProduct = new LinkedHashMap<>();
        for (JsonNode item : result) {
            String code = item.path("product_code").asText(null);
            if (code == null || code.isBlank()) {
                continue;
            }
            // convert_amount/convert_currency es el importe ya llevado a la divisa de facturación de la
            // cuenta; si no viene, se usa el calculado en la divisa original del rate card.
            BigDecimal amount = item.hasNonNull("convert_amount")
                    ? item.path("convert_amount").decimalValue()
                    : item.path("calculate_amount").decimalValue();
            String currency = item.path("convert_currency").asText(null);
            if (currency == null || currency.isBlank()) {
                currency = item.path("currency").asText("CNY");
            }
            int[] eta = parseEtaDays(item.path("interval_day").asText(""));
            RateOption previous = byProduct.get(code);
            if (previous == null) {
                byProduct.put(code, new RateOption(code, item.path("product_name").asText(code), amount,
                        normalizeCurrency(currency), eta[0], eta[1]));
            } else {
                byProduct.put(code,
                        new RateOption(previous.productCode(), previous.productName(), previous.amount().add(amount),
                                previous.currency(), previous.etaMinDays(), previous.etaMaxDays()));
            }
        }
        return new ArrayList<>(byProduct.values());
    }

    /** YunExpress denomina RMB a lo que en ISO-4217 es CNY, que es como lo conoce el conversor. */
    private static String normalizeCurrency(String currency) {
        return "RMB".equalsIgnoreCase(currency) ? "CNY" : currency.toUpperCase();
    }

    /** Plazo declarado por el canal ("3-8", "7", vacío) a [mínimo, máximo] en días; 0 si no lo informa. */
    static int[] parseEtaDays(String intervalDay) {
        if (intervalDay == null || intervalDay.isBlank()) {
            return new int[]{0, 0};
        }
        String[] parts = intervalDay.trim().split("-");
        try {
            int min = Integer.parseInt(parts[0].trim());
            int max = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : min;
            return new int[]{min, max};
        } catch (NumberFormatException e) {
            return new int[]{0, 0};
        }
    }

    /** Milímetros a centímetros con un decimal, que es la unidad que pide la API ({@code size_unit=CM}). */
    private static String cm(int millimeters) {
        return BigDecimal.valueOf(millimeters).divide(BigDecimal.valueOf(10), 1, RoundingMode.HALF_UP).toPlainString();
    }

    /** Canales contratados (código → nombre), tal cual los publica la cuenta. Para diagnóstico y admin. */
    public List<SupportedCountry> logisticsProducts() {
        JsonNode response = client.get(pathProducts(), Map.of());
        List<SupportedCountry> out = new ArrayList<>();
        JsonNode list = response.has("detail") ? response.path("detail") : response.path(RESULT).path("list");
        for (JsonNode item : list) {
            out.add(new SupportedCountry(item.path("product_code").asText(""), item.path("product_name").asText("")));
        }
        return out;
    }

    // ── Crear envío ──────────────────────────────────────────────────────────────────────────────

    /**
     * Crea TODAS las guías del pedido: una por bulto.
     *
     * <p>Se reparte con {@link ParcelSplitter} según los límites del canal ({@code max-parcel-*}). Si un
     * bulto falla, se propaga el error: dejar un pedido con la mitad de los envíos creados sería peor que
     * reintentarlo entero — las guías ya creadas se pueden anular desde el panel.
     */
    @Override
    public List<FulfillmentResult> createShipments(Order order) {
        return createShipments(order, java.util.Set.of());
    }

    /**
     * Emite las guías de los bultos que AÚN no la tienen. YunExpress no deja consultar antes de crear, así
     * que el reintento tras un fallo a mitad tiene que saber cuáles existen: si no, duplicaría guías pagadas.
     */
    @Override
    public List<FulfillmentResult> createShipments(Order order, java.util.Set<Integer> alreadyIssued) {
        // Lo PRIMERO: el pedido lleva el transportista y el canal por los que se cobró. Sin ellos no hay
        // nada que revalidar ni por dónde emitir, y caer en el canal de configuración o en «el más
        // barato de ahora» es emitir sin mirar qué lleva el pedido.
        shipmentChannel.requireChannel(order, NAME);
        requireSender(order);
        // Antes de repartir bultos y antes de llamar a nadie: una declaración incompleta no sale. Antes
        // solo se dejaba un aviso en el registro y la guía se transmitía igual.
        requireCompleteCustoms(order);
        List<ParcelSplitter.Bin> bins = splitOrder(order);
        // TODOS los bultos se revalidan antes de emitir NINGUNA guía: si el segundo no es admisible y el
        // primero ya se emitió, esa guía está pagada y hay que anularla a mano.
        boolean split = ShippingPlan.de(order.getShippingGroups()) != null;
        for (ParcelSplitter.Bin bin : bins) {
            if (split) {
                // Cada bulto contra el canal de SU clase, no contra el del pedido (que es el del grupo general).
                shipmentChannel.require(order, NAME, bin, channelFor(order, bin));
            } else {
                shipmentChannel.require(order, NAME, bin);
            }
        }
        if (bins.size() > 1) {
            log.info("YunExpress: pedido {} repartido en {} bultos por los límites del canal", order.getOrderNumber(),
                    bins.size());
        }
        // Lo que se declara de cada bulto: mercancía neta de descuento y, donde el transportista cobra su
        // impuesto sobre lo declarado (UE con V1, México), también el porte y los derechos cobrados.
        List<OrderDeclaredValue.Parcel> values = declaration.declaredValue(order, bins, parcelRates(order, bins),
                declaredValueRule(order).chargesOnDeclared());
        // También con un solo bulto se pasa por createShipmentForBin: así el envío guarda su peso y su
        // valor declarado. Delegar en createShipment() los dejaba a cero y el dato se perdía.
        List<FulfillmentResult> results = new ArrayList<>();
        for (int i = 0; i < bins.size(); i++) {
            if (alreadyIssued != null && alreadyIssued.contains(i + 1)) {
                log.info("YunExpress: el bulto {} del pedido {} ya tiene guía; no se vuelve a pedir", i + 1,
                        order.getOrderNumber());
                continue;
            }
            try {
                results.add(createShipmentForBin(order, bins.get(i), i + 1, values.get(i)));
            } catch (RuntimeException e) {
                // Las guías de los bultos anteriores YA existen y están pagadas en el transportista. Antes
                // esta excepción se las llevaba por delante: no se persistía ninguna, así que no aparecían
                // ni en el pedido, ni en order_shipment, ni en el registro, y el panel no podía anularlas.
                log.error("YunExpress: el bulto {} del pedido {} falló con {} guía(s) ya emitida(s): {}", i + 1,
                        order.getOrderNumber(), results.size(), e.getMessage());
                throw new PartialShipmentException(results, e);
            }
        }
        return results;
    }

    /** Corta la emisión si falta un dato del remitente: YunExpress rechazaría la guía con el pedido ya cobrado. */
    private void requireSender(Order order) {
        if (!isActive()) {
            return; // el envío simulado no llama a nadie
        }
        List<String> missing = senderGaps();
        if (!missing.isEmpty()) {
            throw FulfillmentFailure.senderIncomplete(order.getOrderNumber(), missing);
        }
    }

    /** Los datos del remitente que la API exige y no están configurados, con la variable que los pone. */
    List<String> senderGaps() {
        Map<String, String> required = new LinkedHashMap<>();
        required.put(FulfillmentMessage.SENDER_FIRST_NAME.of(LocaleHolder.get()) + " (YUNEXPRESS_SENDER_FIRST_NAME)",
                senderFirstName);
        required.put(FulfillmentMessage.SENDER_COUNTRY.of(LocaleHolder.get()) + " (YUNEXPRESS_SENDER_COUNTRY)",
                senderCountryCode);
        required.put(FulfillmentMessage.SENDER_PROVINCE.of(LocaleHolder.get()) + " (YUNEXPRESS_SENDER_PROVINCE)",
                senderProvince);
        required.put(FulfillmentMessage.SENDER_CITY.of(LocaleHolder.get()) + " (YUNEXPRESS_SENDER_CITY)", senderCity);
        required.put(FulfillmentMessage.SENDER_ADDRESS.of(LocaleHolder.get()) + " (YUNEXPRESS_SENDER_ADDRESS)",
                senderAddress);
        required.put(FulfillmentMessage.SENDER_POSTAL_CODE.of(LocaleHolder.get()) + " (YUNEXPRESS_SENDER_POSTAL_CODE)",
                senderPostalCode);
        required.put(FulfillmentMessage.SENDER_PHONE.of(LocaleHolder.get()) + " (YUNEXPRESS_SENDER_PHONE)",
                senderPhone);
        return required.entrySet().stream().filter(e -> e.getValue() == null || e.getValue().isBlank())
                .map(Map.Entry::getKey).toList();
    }

    /** Al arrancar se dice ya, en vez de descubrirlo con el primer pedido cobrado. No impide arrancar: la tienda vende. */
    @EventListener(ApplicationReadyEvent.class)
    void warnIfSenderIncomplete() {
        List<String> missing = isActive() ? senderGaps() : List.of();
        if (!missing.isEmpty()) {
            log.error("YunExpress: NO se podrá emitir ninguna guía porque falta {}", String.join(", ", missing));
        }
    }

    /**
     * El plan de envío del pedido, o vacío si hoy NO podría salir: falta un dato de aduana, el canal no admite la
     * mercancía o no hay tarifa guardada. Usa el mismo reparto, la misma revalidación y la misma declaración que
     * {@link #createShipments(Order)}: lo que aquí cabe en un bulto se emite en un bulto.
     */
    @Override
    public Optional<ParcelPlan> planOf(Order order) {
        try {
            shipmentChannel.requireChannel(order, NAME);
            requireCompleteCustoms(order);
            List<ParcelSplitter.Bin> bins = splitOrder(order);
            List<OrderDeclaredValue.Parcel> values = declaration.declaredValue(order, bins, parcelRates(order, bins),
                    declaredValueRule(order).chargesOnDeclared());
            int weight = 0;
            int billable = 0;
            int largestValue = 0;
            int cost = customsValuation.perLineDutyUsdCents(order.getShippingCountry(), dutyParcelsOf(order));
            for (int i = 0; i < bins.size(); i++) {
                ParcelSplitter.Bin bin = bins.get(i);
                String channel = channelFor(order, bin);
                shipmentChannel.require(order, NAME, bin, channel);
                Optional<Integer> rate = storedRateOptions(order.getShippingCountry(), bin.spec()).stream()
                        .filter(o -> o.code().equalsIgnoreCase(channel)).map(ShippingOption::amountUsdCents)
                        .findFirst();
                if (rate.isEmpty()) {
                    return Optional.empty();
                }
                cost = Math.addExact(cost, rate.get());
                weight += bin.spec().weightGrams();
                billable += chargeableWeightGrams(bin.spec(), channel, order.getShippingCountry());
                largestValue = Math.max(largestValue, Math.toIntExact(values.get(i).valueCents()));
            }
            return Optional.of(new ParcelPlan(bins.size(), weight, billable, largestValue, cost));
        } catch (FulfillmentFailure e) {
            log.debug("YunExpress: el pedido {} no se puede planificar: {}", order.getOrderNumber(), e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public int warehouseCents(int incomingParcels) {
        BigDecimal cny = BigDecimal.valueOf(PackServiceType.forIncomingParcels(incomingParcels).priceCnyCents(), 2);
        return currencyRateService.toUsd(cny, "CNY").movePointRight(2).setScale(0, RoundingMode.HALF_UP)
                .intValueExact();
    }

    @Override
    public Optional<SplitReason> splitReasonOf(Order order) {
        if (ShippingPlan.de(order.getShippingGroups()) != null) {
            return Optional.of(SplitReason.BUYER_CHOICE);
        }
        List<ParcelSplitter.Unit> units = declaration.unitsOf(order);
        if (units.isEmpty() || splitOrder(order).size() <= 1) {
            return Optional.empty();
        }
        ParcelSplitter.Limits limits = splitLimits(limitChannelOf(order), order.getShippingCountry());
        if (limits.maxWeightGrams() > 0 && ParcelSplitter.billableWeight(units, List.of(),
                limits.volumetricDivisor()) > limits.maxWeightGrams()) {
            return Optional.of(SplitReason.WEIGHT);
        }
        boolean tooManyUnits = limits.maxUnitsPerParcel() > 0 && units.size() > limits.maxUnitsPerParcel();
        return Optional.of(tooManyUnits ? SplitReason.UNITS : SplitReason.VALUE);
    }

    /** Reparte el pedido en bultos según los límites configurados del canal. */
    ParcelSplitterBins splitOrderBins(Order order) {
        return new ParcelSplitterBins(splitOrder(order));
    }

    /** Envoltorio para poder exponer el reparto a los tests sin filtrar el tipo interno. */
    public record ParcelSplitterBins(List<ParcelSplitter.Bin> bins) {
    }

    private List<ParcelSplitter.Bin> splitOrder(Order order) {
        // El peso máximo NO es el escalar de configuración: lo fija el canal por el que va a salir la
        // guía y el país al que va. Los topes de valor y de unidades siguen siendo de configuración
        // porque el transportista no los publica por país.
        //
        // PEDIDO DIVIDIDO (v212): si el pedido guarda un plan con una línea por clase de bultos, cada clase se
        // reparte con los límites de SU canal (peso máximo y divisor volumétrico) y sin mezclar clases: es el
        // mismo reparto, función pura, con el que la cotización y la aduana contaron los bultos.
        ShippingPlan plan = ShippingPlan.de(order.getShippingGroups());
        List<ParcelSplitter.Bin> byWeight = plan == null
                ? ParcelSplitter.split(declaration.unitsOf(order),
                        splitLimits(limitChannelOf(order), order.getShippingCountry()))
                : SplitByClass.allocate(declaration.unitsOf(order),
                        splitLimits(plan.generalChannel(), order.getShippingCountry()),
                        splitLimits(plan.batteryChannel(), order.getShippingCountry()));
        // El bulto que con el porte y los derechos cobrados llegaría al tope del transportista se parte. Es
        // la MISMA función, con los mismos totales guardados en el pedido, que usó el checkout para cobrar
        // el porte y los 5 EUR del bulto extra: lo cobrado y lo emitido no pueden contar bultos distintos.
        CustomsValuationService.DeclaredValueRule rule = declaredValueRule(order);
        if (!rule.chargesOnDeclared() || rule.capCents() <= 0) {
            return byWeight;
        }
        OrderDeclaredValue.ChargedAmounts chargedOnes = OrderDeclaredValue.charged(order.getChargedFreightCents(),
                order.getChargedDutyCents(), order.getShippingCents(), order.getCustomsDutyCents());
        // Descuento 0: los bultos salen de unitsOf(), con las unidades ya netas del descuento del pedido.
        return SplitByDeclaredCap.applies(byWeight, rule.capCents(), 0, chargedOnes.shippingCents(),
                chargedOnes.dutyCents());
    }

    /**
     * Los límites con que se parte un bulto de ese canal en ese destino: peso máximo, valor y unidades, y el
     * divisor volumétrico del canal (0 si no lo aplica o no está sembrado). Es lo que cuenta también la aduana.
     */
    private ParcelSplitter.Limits splitLimits(String channel, String country) {
        ChannelLimit limit = limitsFor(channel, country);
        return new ParcelSplitter.Limits(limit.maxWeightGrams(), maxParcelValueCents, maxParcelUnits)
                .withDivisor(limit.splitDivisor());
    }

    /** Cómo se declara a ese destino; sin reglas (pruebas) se declara solo la mercancía neta. */
    private CustomsValuationService.DeclaredValueRule declaredValueRule(Order order) {
        CustomsValuationService.DeclaredValueRule rule = customsValuation == null
                ? null
                : customsValuation.declaredValueRule(order.getShippingCountry());
        return rule != null ? rule : CustomsValuationService.DeclaredValueRule.GOODS_ONLY;
    }

    /**
     * La tarifa de cada bulto en el canal del pedido, de la tabla guardada, para repartir el porte entre
     * bultos en proporción a lo que cuesta cada uno. Nulo si falta la de alguno: entonces se reparte por peso.
     */
    private List<Integer> parcelRates(Order order, List<ParcelSplitter.Bin> bins) {
        if (carrierRateService == null || bins.size() < 2) {
            return null;
        }
        List<Integer> rates = new ArrayList<>();
        for (ParcelSplitter.Bin bin : bins) {
            // Cada bulto se tarifa por el canal de SU clase (en un pedido dividido no es el mismo para todos).
            String channel = channelFor(order, bin);
            Integer rate = storedRateOptions(order.getShippingCountry(), bin.spec()).stream()
                    .filter(o -> o.code().equalsIgnoreCase(channel)).map(ShippingOption::amountUsdCents).findFirst()
                    .orElse(null);
            if (rate == null) {
                return null;
            }
            rates.add(rate);
        }
        return rates;
    }

    /**
     * Canal con el que se resuelven los límites del reparto.
     *
     * <p>Manda el que <b>eligió el cliente</b> y que se va a usar para emitir la guía. Si el pedido aún
     * no lo lleva —entre la cotización y el despacho hay pasos donde todavía no está decidido— se usa el
     * canal fijado en configuración, que es por el que saldría el envío. Y si tampoco lo hay, se devuelve
     * vacío y la resolución cae a la configuración global: NO se llama aquí a la simulación de tarifa
     * para averiguarlo, porque repartir bultos no puede depender de que el transportista conteste.
     */
    private String limitChannelOf(Order order) {
        String chosen = order.getShippingChannelCode();
        if (chosen != null && !chosen.isBlank()) {
            return chosen.trim();
        }
        return defaultChannel();
    }

    /** Crea la guía de UN bulto concreto del pedido. */
    private FulfillmentResult createShipmentForBin(Order order, ParcelSplitter.Bin bin, int sequenceNo,
            OrderDeclaredValue.Parcel value) {
        int etaMax = parcelMaxEta(order, bin);
        CustomsValuation valuation = declarationFor(order);
        // Destinatario y líneas se arman UNA vez y sirven para dos cosas: mandarlos y dejar constancia de
        // lo mandado. Construirlos dos veces abriría la puerta a que lo archivado no fuese lo transmitido,
        // que es justo lo que este registro viene a evitar.
        YunExpressRequests.Receiver receiver = receiverOf(order);
        List<YunExpressRequests.DeclarationLine> lines = declarationInfoOfBin(order, bin, value);
        // Lo que se declara de verdad, que es lo que se guarda: la suma de las líneas transmitidas.
        int declaredValueCents = declaredCentsOf(lines);
        FulfillmentProvider.ShipmentDeclaration declared = declaredCopy(receiver, lines);
        if (!isActive()) {
            if (!mockAllowed()) {
                throw new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT,
                        FulfillmentMessage.NO_SIMULATED_SHIPMENTS.of(LocaleHolder.get(), CARRIER_LABEL, enabled,
                                client.hasCredentials()));
            }
            // El simulado también archiva la declaración: es la única forma de probar la ficha del pedido
            // en desarrollo, y el mock está prohibido en pre/pro, así que no puede confundir a nadie.
            String hex = order.getId().toString().replace("-", "").substring(0, 10).toUpperCase() + sequenceNo;
            return new FulfillmentResult(CARRIER_NAME, "YT" + hex + "YE", "YE" + hex, etaMax, sequenceNo,
                    bin.spec().weightGrams(), declaredValueCents, channelFor(order, bin), contentsOf(bin), declared);
        }
        String channel = channelFor(order, bin);
        // El número de cliente debe ser único por guía: el mismo para dos envíos lo rechaza el carrier.
        YunExpressRequests.CreateShipment payload = createPayload(order, bin.spec(), channel, valuation,
                order.getOrderNumber() + "-" + sequenceNo, lines, receiver);
        JsonNode response;
        try {
            response = client.post(pathCreate(), payload);
        } catch (RuntimeException e) {
            throw FulfillmentFailure.of(e);
        }
        if (!response.path(SUCCESS).asBoolean(false)) {
            throw FulfillmentFailure.from(FulfillmentMessage.PARCEL_REJECTED.of(LocaleHolder.get(), CARRIER_LABEL,
                    sequenceNo, order.getOrderNumber(),
                    response.path("code").asText("") + " " + response.path("msg").asText("")));
        }
        JsonNode result = response.path(RESULT);
        String waybill = result.path("waybill_number").asText("");
        if (waybill.isBlank()) {
            throw new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT, FulfillmentMessage.PARCEL_WITHOUT_NUMBER
                    .of(LocaleHolder.get(), CARRIER_LABEL, sequenceNo, order.getOrderNumber()));
        }
        subscribeTracking(waybill);
        return new FulfillmentResult(CARRIER_NAME, trackingOf(result, waybill), waybill, etaMax, sequenceNo,
                bin.spec().weightGrams(), declaredValueCents, channel, contentsOf(bin), declared);
    }

    /**
     * Plazo máximo de entrega del bulto. Con el pedido junto es el de la zona, como siempre; en uno DIVIDIDO cada
     * clase viaja por una línea con su propio plazo, y es el de la línea del bulto si la tarifa guardada lo da
     * (el del pedido es después el MAYOR de todos los bultos).
     */
    private int parcelMaxEta(Order order, ParcelSplitter.Bin bin) {
        int ofZone = zone(order.getShippingCountry()).map(CarrierShippingZoneEntity::getEtaMaxDays).orElse(20);
        if (ShippingPlan.de(order.getShippingGroups()) == null) {
            return ofZone;
        }
        String channel = channelFor(order, bin);
        return storedRateOptions(order.getShippingCountry(), bin.spec()).stream()
                .filter(o -> o.code().equalsIgnoreCase(channel)).map(ShippingOption::etaMaxDays).findFirst()
                .orElse(ofZone);
    }

    /**
     * Copia de lo que se transmite al transportista, en los tipos del puerto.
     *
     * <p>No se archiva el cuerpo de YunExpress tal cual porque lo que el administrador tiene que poder
     * comprobar es la DECLARACIÓN, no el formato de un transportista concreto: el día que se cambie de
     * carrier, lo ya archivado tiene que seguir leyéndose igual. Y por lo mismo se copia campo a campo y
     * no se serializa la petición entera: así no hay forma de que un dato de la llamada (credenciales,
     * firma) acabe en la base de datos por descuido.
     */
    static FulfillmentProvider.ShipmentDeclaration declaredCopy(YunExpressRequests.Receiver receiver,
            List<YunExpressRequests.DeclarationLine> lines) {
        List<FulfillmentProvider.DeclaredLine> declared = new ArrayList<>();
        for (YunExpressRequests.DeclarationLine line : lines) {
            // Marca y origen son los que viajan en declaration_info (la API de YunExpress los acepta desde que
            // se mandan): la copia es «lo que se transmitió», asi que lleva lo mismo que la peticion.
            declared.add(new FulfillmentProvider.DeclaredLine(line.nameEn(), line.nameLocal(), line.hsCode(),
                    line.brand(), line.originCountry(), line.quantity(), line.unitPrice(), line.currency(),
                    line.unitWeight(), line.material(), line.purpose(), line.skuCode(), line.salesUrl(), line.mpid(),
                    line.nspid(), line.spid()));
        }
        FulfillmentProvider.DeclaredReceiver to = new FulfillmentProvider.DeclaredReceiver(receiver.firstName(),
                receiver.lastName(), receiver.countryCode(), receiver.province(), receiver.city(),
                receiver.addressLines(), receiver.postalCode(), receiver.phoneNumber(), receiver.email());
        return new FulfillmentProvider.ShipmentDeclaration(to, declared);
    }

    /**
     * Qué líneas del pedido —y cuántas unidades de cada una— viajan en este bulto.
     *
     * <p>El reparto ya está hecho: cada unidad colocada recuerda de qué línea salió. Se agrupa aquí para
     * que el seguimiento pueda enseñar las fotos de lo que lleva cada paquete, en lugar de un «Paquete
     * 1/2» a ciegas.
     */
    private static List<FulfillmentProvider.ParcelContent> contentsOf(ParcelSplitter.Bin bin) {
        Map<Integer, Integer> byLine = new LinkedHashMap<>();
        for (ParcelSplitter.Unit unit : bin.units()) {
            byLine.merge(unit.lineIndex(), 1, Integer::sum);
        }
        List<FulfillmentProvider.ParcelContent> out = new ArrayList<>();
        byLine.forEach((line, quantity) -> out.add(new FulfillmentProvider.ParcelContent(line, quantity)));
        return out;
    }

    /**
     * Declaración aduanera limitada a lo que viaja en ESTE bulto.
     *
     * <p>Se construye desde las unidades del bulto, no recortando las líneas fusionadas del pedido: esas
     * se indexan por línea de declaración y las unidades por artículo, y en cuanto una fusión juntaba dos
     * artículos (o un PID partía una línea) los índices dejaban de coincidir y el bulto declaraba las
     * cantidades de otro artículo. Así cada bulto declara exactamente lo que lleva, con sus PID.
     */
    private List<YunExpressRequests.DeclarationLine> declarationInfoOfBin(Order order, ParcelSplitter.Bin bin,
            OrderDeclaredValue.Parcel value) {
        List<YunExpressRequests.DeclarationLine> lines = new ArrayList<>();
        for (OrderDeclaration.Line line : declaration.parcelLines(order, bin, value)) {
            ParcelDeclaration parcel = toParcel(line);
            lines.add(toDeclarationLine(parcel, parcel.quantity()));
        }
        return lines;
    }

    /** Valor declarado de un bulto en céntimos: la suma de {@code unit_price × cantidad} de lo que se transmite. */
    private static int declaredCentsOf(List<YunExpressRequests.DeclarationLine> lines) {
        BigDecimal total = BigDecimal.ZERO;
        for (YunExpressRequests.DeclarationLine line : lines) {
            total = total.add(line.unitPrice().multiply(BigDecimal.valueOf(line.quantity())));
        }
        return total.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /**
     * Corta el envío si a la declaración le falta cualquiera de los datos obligatorios.
     *
     * <p>Antes esto solo escribía un aviso en el registro y el envío se transmitía igual, con la
     * declaración coja: el transportista podía rechazar la guía —y a esas alturas el pedido ya está
     * cobrado— o la aduana retener el paquete. Nadie leía ese aviso hasta que reclamaba el cliente.
     *
     * <p>El fallo se marca PERMANENTE porque reintentarlo no va a hacer aparecer una partida arancelaria:
     * así el pedido cae de inmediato en la bandeja de incidencias del panel —con correo y aviso al
     * administrador— en lugar de gastar tres intentos en silencio. Corregido el producto, el botón de
     * relanzar del panel vuelve a intentarlo, de modo que el pedido cobrado nunca se queda sin salida.
     */
    void requireCompleteCustoms(Order order) {
        List<ParcelDeclaration> parcels = declaredParcels(order);
        List<String> gaps = new ArrayList<>(customsGaps(parcels));
        gaps.addAll(pidGaps(order.getShippingCountry(), parcels));
        if (gaps.isEmpty()) {
            return;
        }
        throw new FulfillmentFailure(FulfillmentFailure.Kind.PERMANENT, FulfillmentMessage.CUSTOMS_DATA_MISSING
                .of(LocaleHolder.get(), order.getOrderNumber(), String.join("; ", gaps)));
    }

    /**
     * Identificadores de producto que faltan para un destino de la UE (vacío = completos o destino fuera
     * de la UE).
     *
     * <p>Desde el 1-nov-2026 la aduana de la UE retiene los B2C de hasta 150 EUR sin {@code mpid} y
     * {@code nspid}. Con la regla actual no debería pasar —el {@code externalId} del producto es
     * obligatorio—, pero si un día llega un identificador de relleno (un solo carácter, ceros…) mejor
     * cortar aquí, con un motivo que el administrador entienda, que dejar el paquete parado en destino.
     */
    List<String> pidGaps(String country, List<ParcelDeclaration> parcels) {
        List<String> gaps = new ArrayList<>();
        if (!EuropeanUnion.contains(country)) {
            return gaps;
        }
        for (ParcelDeclaration p : parcels) {
            String who = p.sku() != null ? p.sku() : p.eName();
            if (p.mpid() == null || p.mpid().isBlank()) {
                gaps.add(FulfillmentMessage.MPID_MISSING.of(LocaleHolder.get(), who));
            }
            if (p.nspid() == null || p.nspid().isBlank()) {
                gaps.add(FulfillmentMessage.NSPID_MISSING.of(LocaleHolder.get(), who));
            }
        }
        return gaps;
    }

    /**
     * Crea el envío del pedido como UN solo bulto, sin repartir. Se conserva para las pruebas de
     * integración contra el sandbox; el flujo real entra por {@link #createShipments(Order)}, que es
     * quien rellena peso, valor declarado y canal de cada bulto.
     */
    public FulfillmentResult createShipment(Order order) {
        shipmentChannel.requireChannel(order, NAME);
        int etaMax = zone(order.getShippingCountry()).map(CarrierShippingZoneEntity::getEtaMaxDays).orElse(20);
        CustomsValuation valuation = declarationFor(order);
        List<ParcelDeclaration> parcels = declaredParcels(order);
        requireCompleteCustoms(order);
        if (!isActive()) {
            if (!mockAllowed()) {
                throw new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT,
                        FulfillmentMessage.NO_SIMULATED_SHIPMENTS.of(LocaleHolder.get(), CARRIER_LABEL, enabled,
                                client.hasCredentials()));
            }
            String hex = order.getId().toString().replace("-", "").substring(0, 12).toUpperCase();
            log.info("YunExpress mock-mode: envío simulado para pedido {} ({} líneas declaradas, {} céntimos USD, {})",
                    order.getOrderNumber(), parcels.size(), valuation.declaredValueCents(), valuation.taxMode());
            return new FulfillmentResult(CARRIER_NAME, "YT" + hex + "YE", "YE" + hex, etaMax);
        }
        return realCreateShipment(order, etaMax, valuation);
    }

    /**
     * Una línea de {@code Parcels[]} de {@code /api/WayBill/CreateOrder}, con los nombres de la API.
     *
     * <p>Obligatorios según la especificación: {@code EName}, {@code Quantity}, {@code UnitPrice},
     * {@code UnitWeight} y {@code CurrencyCode}. {@code HSCode}, {@code InvoicePart} (材质, material) e
     * {@code InvoiceUsage} (用途, uso) figuran como opcionales, pero son justo lo que la aduana de destino
     * usa para clasificar y liquidar: sin ellos el despacho DDP se ralentiza o se liquida de más.
     */
    public record ParcelDeclaration(String eName, String cName, String hsCode, String brand, String originCountry,
            int quantity, double unitPrice, String currencyCode, double unitWeightKg, String invoicePart,
            String invoiceUsage, String productUrl, String sku, String mpid, String nspid, String spid,
            String manufacturer, String spec) {

        /** Declaracion sin fabricante ni especificacion. */
        public ParcelDeclaration(String eName, String cName, String hsCode, String brand, String originCountry,
                int quantity, double unitPrice, String currencyCode, double unitWeightKg, String invoicePart,
                String invoiceUsage, String productUrl, String sku, String mpid, String nspid, String spid) {
            this(eName, cName, hsCode, brand, originCountry, quantity, unitPrice, currencyCode, unitWeightKg,
                    invoicePart, invoiceUsage, productUrl, sku, mpid, nspid, spid, null, null);
        }
    }

    /**
     * Declaración aduanera del pedido: una entrada de {@code Parcels[]} <b>por línea de declaración</b>,
     * no por artículo del pedido.
     *
     * <p>El derecho de 3 EUR se cobra por línea, y lo que separa una línea de otra es la terna
     * clasificación + descripción + origen. Emitir una entrada por artículo hacía que dos productos que
     * el checkout contó como UNA línea —porque comparten grupo aprobado y viajan con la misma
     * descripción— llegaran a la aduana como DOS: el segundo derecho lo acababa poniendo el comercio al
     * despachar. Aquí se fusiona con la misma clave con la que cuenta
     * {@code CustomsDutyLinesService}, para que lo cobrado y lo declarado coincidan.
     *
     * <p>Al fusionar, la <b>cantidad se suma</b> y el <b>unitario se promedia</b> — una línea de la API
     * lleva un solo {@code UnitPrice}—. Lo que NO cambia es el valor declarado total: sobre él se miden
     * el umbral de 150 EUR del régimen y la base del IVA. Repartirlo distinto entre líneas está bien;
     * alterar la suma, no.
     */
    public List<ParcelDeclaration> declaredParcels(Order order) {
        List<ParcelDeclaration> out = new ArrayList<>();
        for (OrderDeclaration.Line line : declaration.linesOf(order)) {
            out.add(toParcel(line));
        }
        return out;
    }

    /** De la línea neutra a la forma de YunExpress; {@code sales_url} es la ficha de la tienda. */
    private static ParcelDeclaration toParcel(OrderDeclaration.Line line) {
        return new ParcelDeclaration(line.nameEn(), line.localName(), line.tariffLine(), line.brand(),
                line.originCountry(), line.quantity(), line.unitAmount(), line.currency(), line.unitWeightKg(),
                line.material(), line.purpose(), line.salesUrl(), line.sku(), line.mpid(), line.nspid(), line.spid(),
                line.manufacturer(), line.specification());
    }

    /**
     * Qué le falta a la declaración para pasar aduana sin fricción (vacío = completa).
     *
     * <p>Los cinco datos obligatorios los decide {@link CustomsDataCheck}, y la comprobación vive en
     * {@link OrderDeclaration}: son los mismos que el panel exige para dar un producto por listo
     * para vender, y los mismos para los dos transportistas. Aquí solo se traduce la declaración de
     * YunExpress a la forma neutra con la que se comprueba.
     */
    public List<String> customsGaps(List<ParcelDeclaration> parcels) {
        List<OrderDeclaration.Line> lines = new ArrayList<>();
        for (ParcelDeclaration p : parcels) {
            lines.add(new OrderDeclaration.Line(p.eName(), p.cName(), p.hsCode(), p.brand(), p.originCountry(),
                    p.quantity(), p.unitPrice(), p.currencyCode(), p.unitWeightKg(), p.invoicePart(), p.invoiceUsage(),
                    p.sku(), null, p.mpid(), p.nspid(), p.spid(), p.productUrl(), p.manufacturer(), p.spec()));
        }
        return declaration.customsGaps(lines);
    }

    /**
     * ¿El texto lleva algún ideograma? Es lo que YunExpress comprueba para dar por válido el CName.
     *
     * <p>El criterio es uno solo para toda la plataforma: un título que el panel dé por chino tiene que
     * serlo también al declarar, y con los dos transportistas tiene que serlo igual para los dos.
     */
    static boolean hasChinese(String text) {
        return OrderDeclaration.hasChinese(text);
    }

    /**
     * Valoración aduanera del pedido: el importe que se declara es el valor INTRÍNSECO de los bienes —
     * lo que el cliente pagó por el producto (subtotal − descuento) — nunca el coste de compra al
     * proveedor. Declarar el coste haría que el transportista liquidase menos impuesto del cobrado al
     * cliente (diferencia retenida que no corresponde) y constituiría infradeclaración en aduana.
     */
    public CustomsValuation declarationFor(Order order) {
        int intrinsic = Math.max(0, order.getSubtotalCents() - order.getDiscountCents());
        // El derecho fijo va por línea de declaración (partida arancelaria) y por bulto — los MISMOS bultos
        // que se van a despachar, así que se reutiliza el reparto real del transportista.
        return customsValuation.valuate(order.getShippingCountry(), intrinsic, order.getTaxCents(),
                dutyParcelsOf(order));
    }

    /**
     * Creación REAL del envío: {@code POST /v1/order/package/create}.
     *
     * <p>El canal ({@code product_code}) es obligatorio: se usa el fijado en configuración y, si no lo
     * hay, el más barato que devuelva la simulación de tarifa para este bulto y destino.
     *
     * <p>El bloque aduanero sale de {@code valuation}: se declara el valor INTRÍNSECO de los bienes y el
     * IOSS solo se envía cuando el pedido NO supera el umbral de minimis del destino — por encima de
     * 150 € el régimen IOSS no aplica y mandarlo haría que la aduana rechazase la liquidación.
     */
    private FulfillmentResult realCreateShipment(Order order, int etaMax, CustomsValuation valuation) {
        ParcelSpec parcel = parcelOf(order);
        String channel = channelFor(order);
        YunExpressRequests.CreateShipment payload = createPayload(order, parcel, channel, valuation);
        JsonNode response;
        try {
            response = client.post(pathCreate(), payload);
        } catch (RuntimeException e) {
            // Red, timeout o 5xx: no sabemos si el envío llegó a crearse, así que se reintenta.
            throw FulfillmentFailure.of(e);
        }
        if (!response.path(SUCCESS).asBoolean(false)) {
            // Aquí el carrier SÍ contestó: el código dice si el problema se arregla con el tiempo o si
            // hace falta que alguien cambie el canal, el peso o la declaración.
            throw FulfillmentFailure.from(FulfillmentMessage.SHIPMENT_REJECTED.of(LocaleHolder.get(), CARRIER_LABEL,
                    order.getOrderNumber(), response.path("code").asText("") + " " + response.path("msg").asText("")));
        }
        JsonNode result = response.path(RESULT);
        String waybill = result.path("waybill_number").asText("");
        if (waybill.isBlank()) {
            throw new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT, FulfillmentMessage.SHIPMENT_WITHOUT_NUMBER
                    .of(LocaleHolder.get(), CARRIER_LABEL, order.getOrderNumber(), result));
        }
        log.info("YunExpress: envío creado pedido={} canal={} guía={}", order.getOrderNumber(), channel, waybill);
        subscribeTracking(waybill);
        return new FulfillmentResult(CARRIER_NAME, trackingOf(result, waybill), waybill, etaMax);
    }

    /**
     * Suscribe la guía al push de trazabilidad para que YunExpress empuje los eventos a nuestro webhook
     * en vez de esperar al sondeo.
     *
     * <p>Un fallo aquí NO tumba la creación del envío: el paquete ya está dado de alta y el sondeo
     * periódico sigue actualizando el seguimiento, así que perder la suscripción es degradación, no error.
     */
    void subscribeTracking(String waybillNumber) {
        if (!trackingSubscriptionEnabled) {
            return;
        }
        YunExpressRequests.SubscribeTracking payload = new YunExpressRequests.SubscribeTracking(List.of(waybillNumber),
                trackingSubscribeType, List.of("Y"));
        try {
            JsonNode response = client.post(pathSubscribe(), payload);
            if (!response.path(SUCCESS).asBoolean(false)) {
                log.warn("YunExpress: no se pudo suscribir la guía {} al push -> {} {}", waybillNumber,
                        response.path("code").asText(""), response.path("msg").asText(""));
            }
        } catch (RuntimeException e) {
            log.warn("YunExpress: fallo suscribiendo la guía {} al push -> {}", waybillNumber, e.getMessage());
        }
    }

    /**
     * Número de seguimiento que se le enseña al cliente: el del tramo final si el canal ya lo ha asignado
     * y, si no, la propia guía. Al crear el envío {@code tracking_number} suele venir vacío o nulo —lo
     * asigna el transportista de destino más tarde—, así que sin este respaldo el pedido se quedaría sin
     * número que consultar.
     */
    static String trackingOf(JsonNode result, String waybill) {
        String tracking = result.path("tracking_number").asText("");
        return tracking.isBlank() ? waybill : tracking;
    }

    /** Cuerpo de {@code /v1/order/package/create} con los nombres de campo de la API. */
    YunExpressRequests.CreateShipment createPayload(Order order, ParcelSpec parcel, String channel,
            CustomsValuation valuation) {
        return createPayload(order, parcel, channel, valuation, order.getOrderNumber(), declarationInfoOf(order),
                receiverOf(order));
    }

    /**
     * Cuerpo del alta de envío. El número de cliente, la declaración y el destinatario se pasan aparte
     * porque, al repartir un pedido en varios bultos, cada guía lleva su propio sufijo y solo lo que
     * viaja en ese bulto — y porque de esos mismos objetos se saca la copia que queda archivada.
     */
    YunExpressRequests.CreateShipment createPayload(Order order, ParcelSpec parcel, String channel,
            CustomsValuation valuation, String customerOrderNumber,
            List<YunExpressRequests.DeclarationLine> declaration, YunExpressRequests.Receiver receiver) {
        YunExpressRequests.Parcel box = new YunExpressRequests.Parcel(
                new BigDecimal(Math.max(1, parcel.weightGrams())).divide(BigDecimal.valueOf(1000), 3,
                        RoundingMode.HALF_UP),
                parcel.hasDimensions() ? new BigDecimal(cm(parcel.lengthMm())) : null,
                parcel.hasDimensions() ? new BigDecimal(cm(parcel.widthMm())) : null,
                parcel.hasDimensions() ? new BigDecimal(cm(parcel.heightMm())) : null);

        String ioss = declaresIoss(valuation) ? iossNumberOrNull() : null;
        YunExpressRequests.CustomsNumber customs = ioss != null ? new YunExpressRequests.CustomsNumber(ioss) : null;

        return new YunExpressRequests.CreateShipment(channel, customerOrderNumber, "KG", "CM", "W", labelType,
                List.of(box), receiver, declaration, customs, prepaidVatServices(valuation), senderOf(), platformOf(),
                paymentOf(order), new YunExpressRequests.OrderNumbers(order.getOrderNumber()));
    }

    /** Remitente: NX036 LLC, desde {@code nexadrop.yunexpress.sender.*}. */
    private YunExpressRequests.Sender senderOf() {
        return new YunExpressRequests.Sender(senderFirstName, senderLastName, senderCompany, senderCountryCode,
                senderProvince, senderCity,
                senderAddress == null || senderAddress.isBlank() ? null : List.of(senderAddress.trim()),
                senderPostalCode, senderPhone, senderEmail);
    }

    private YunExpressRequests.Platform platformOf() {
        return new YunExpressRequests.Platform(PLATFORM_NAME, platformEmail, platformUrl, GOODS_TYPE_ONLINE);
    }

    /**
     * Pago del pedido por una pasarela externa. Con wallet (o sin pago confirmado) no hay transaccion externa
     * que declarar y el objeto no se manda.
     */
    private YunExpressRequests.Payment paymentOf(Order order) {
        if (paymentRepository == null || order.getId() == null) {
            return null;
        }
        for (Payment payment : paymentRepository.findByOrderIdOrderByCreatedAtDesc(order.getId())) {
            if (payment.getStatus() != PaymentStatus.SUCCEEDED || payment.getProviderRef() == null
                    || payment.getProviderRef().isBlank()) {
                continue;
            }
            String platform = payPlatformOf(payment.getProvider());
            if (platform != null) {
                return new YunExpressRequests.Payment(platform, payment.getProviderRef().trim());
            }
        }
        return null;
    }

    private static String payPlatformOf(String provider) {
        if ("stripe".equalsIgnoreCase(provider)) {
            return "Stripe";
        }
        return "paypal".equalsIgnoreCase(provider) ? "PayPal" : null;
    }

    /**
     * Servicios adicionales del envío. Hoy solo el prepago del IVA por el transportista.
     *
     * <p>Se pide cuando el destino tiene marcado que <b>el transportista liquida su IVA</b> —hoy los 27
     * de la UE vía IOSS—, el pedido va <b>DDP</b> —el impuesto ya se le cobró al cliente en el checkout—
     * y <b>no supera el umbral</b> de minimis, que es donde el régimen simplificado aplica. En DDU lo
     * paga el destinatario, así que pedirlo lo cobraría dos veces; por encima del umbral el despacho es
     * formal y el prepago no tiene dónde liquidarse. Y sin la marca del país se pediría para destinos sin
     * ese régimen —todos están en DDP—, lo que tumbaría el alta del envío.
     *
     * <p>El código es configurable y vaciarlo desactiva el servicio: si la cuenta del transportista no lo
     * tiene dado de alta, mandarlo hace fallar la creación del envío, y eso debe poder apagarse sin
     * desplegar.
     */
    private List<YunExpressRequests.ExtraService> prepaidVatServices(CustomsValuation valuation) {
        // EL CÓDIGO SALE DEL PAÍS, no de la configuración. `V1` está definido por el transportista como
        // «prepago del IOSS de la reforma fiscal de la UE» (云途预缴IOSS附加服务费), así que mandarlo a un
        // destino de fuera hace fallar el alta del envío y deja el pedido cobrado y sin guía.
        //
        // Y hay destinos donde el transportista SÍ prepaga y NO hay que pedirle nada, porque el canal ya
        // va DDP por contrato: Emiratos, Arabia Saudí, Canadá y México con nuestras líneas FZZXR y THPHR
        // (v149). Ahí la marca está puesta y el código es nulo, y eso es exactamente lo que significa.
        String countryService = valuation == null ? null : valuation.vatPrepayServiceCode();
        boolean applies = countryService != null && !countryService.isBlank() && prepaidVatServiceCode != null
                && !prepaidVatServiceCode.isBlank() && valuation.carrierPrepaysVat()
                && valuation.taxMode() == TaxMode.DDP && !valuation.deMinimisExceeded();
        // null y no lista vacía: así el campo desaparece del JSON en vez de viajar como `[]`, que algunas
        // validaciones del transportista rechazan.
        return applies ? List.of(new YunExpressRequests.ExtraService(countryService.trim(), PREPAID_VAT_LABEL)) : null;
    }

    /**
     * ¿Se declara nuestro IOSS en este envío? Solo si se dan las tres cosas (20-dic-2026):
     * <ul>
     * <li>el destino es de la UE: el IOSS es su ventanilla única del IVA. México también va DDP, pero su impuesto lo
     * prepaga el transportista por la línea contratada, sin IOSS;</li>
     * <li>va DDP: en DDU el IVA lo paga el destinatario, y declarar el IOSS diría que ya lo cobramos nosotros;</li>
     * <li>no supera la franquicia: por encima el régimen IOSS no aplica y la aduana rechaza la liquidación.</li>
     * </ul>
     */
    static boolean declaresIoss(CustomsValuation valuation) {
        return valuation != null && EuropeanUnion.contains(valuation.countryCode())
                && valuation.taxMode() == TaxMode.DDP && !valuation.deMinimisExceeded();
    }

    /** Destinatario a partir del snapshot de dirección del pedido. */
    private YunExpressRequests.Receiver receiverOf(Order order) {
        String[] name = splitName(order.getShippingFullName());
        return new YunExpressRequests.Receiver(name[0], name[1], upper(order.getShippingCountry()),
                order.getShippingState(), order.getShippingCity(), addressLines(order), order.getShippingPostalCode(),
                order.getShippingPhone(), order.getShippingEmail(), blankToNull(order.getShippingHouseNumber()));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static List<String> addressLines(Order order) {
        List<String> lines = new ArrayList<>();
        if (order.getShippingLine1() != null && !order.getShippingLine1().isBlank()) {
            // La etiqueta se imprime desde address_lines: el numero va pegado a la calle o el paquete no se entrega.
            lines.add(StreetAddress.withNumber(order.getShippingLine1(), order.getShippingHouseNumber()));
        }
        if (order.getShippingLine2() != null && !order.getShippingLine2().isBlank()) {
            lines.add(order.getShippingLine2().trim());
        }
        return lines;
    }

    /**
     * Parte el nombre completo en nombre y apellidos, que es como los pide la API. Con una sola palabra
     * se repite en ambos campos: dejar el apellido vacío hace que la etiqueta salga incompleta.
     */
    static String[] splitName(String fullName) {
        if (fullName == null || fullName.isBlank()) {
            return new String[]{"Customer", "Customer"};
        }
        String trimmed = fullName.trim().replaceAll("\\s+", " ");
        int cut = trimmed.indexOf(' ');
        if (cut < 0) {
            return new String[]{trimmed, trimmed};
        }
        return new String[]{trimmed.substring(0, cut), trimmed.substring(cut + 1)};
    }

    /** {@code declaration_info[]}: la declaración aduanera ya construida, con los nombres de la API. */
    private List<YunExpressRequests.DeclarationLine> declarationInfoOf(Order order) {
        List<YunExpressRequests.DeclarationLine> lines = new ArrayList<>();
        for (ParcelDeclaration parcel : declaredParcels(order)) {
            lines.add(toDeclarationLine(parcel, parcel.quantity()));
        }
        return lines;
    }

    /** Una línea de la declaración con la cantidad que realmente viaja (puede diferir al repartir bultos). */
    private static YunExpressRequests.DeclarationLine toDeclarationLine(ParcelDeclaration parcel, int quantity) {
        return new YunExpressRequests.DeclarationLine(parcel.eName(), parcel.cName(), quantity,
                BigDecimal.valueOf(parcel.unitPrice()), BigDecimal.valueOf(parcel.unitWeightKg()),
                parcel.currencyCode(), parcel.hsCode(), parcel.invoicePart(), parcel.invoiceUsage(),
                parcel.productUrl(), parcel.sku(), parcel.mpid(), parcel.nspid(), parcel.spid(), BRAND_UNBRANDED,
                parcel.spec(), parcel.manufacturer(), parcel.originCountry(), fabricOf(parcel.hsCode()),
                BigDecimal.valueOf(parcel.unitPrice()), parcel.originCountry());
    }

    /**
     * Metodo de confeccion de la prenda: K (punto) en el capitulo 61 del arancel y W (tejido plano) en el 62.
     * Fuera de esos capitulos no aplica y el campo no se manda.
     */
    static String fabricOf(String hsCode) {
        String digits = hsCode == null ? "" : hsCode.replaceAll("\\D", "");
        if (digits.startsWith("61")) {
            return "K";
        }
        return digits.startsWith("62") ? "W" : null;
    }

    /**
     * Canal por el que se emite la guía: el que <b>eligió el cliente</b> y quedó anotado en el pedido, y
     * ninguno más. Entre el pedido y el despacho la tarifa cambia, así que recalcular «el más barato»
     * ahora significaría cobrar una forma de envío y usar otra, con otro plazo.
     *
     * <p>Un pedido sin canal NO cae en el {@code product-code} de configuración ni en la simulación de
     * tarifa, como hacía antes: ninguno de los dos mira qué lleva el pedido, y un reloj con pila acababa
     * por una línea sin batería. Se corta con un fallo PERMANENTE; {@link ShipmentChannel} ya lo habría
     * parado antes, y este es el cinturón por si alguien llama aquí sin pasar por él.
     */
    String channelFor(Order order) {
        String chosen = order.getShippingChannelCode();
        if (chosen == null || chosen.isBlank()) {
            throw FulfillmentFailure.inadmissibleChannel(order.getOrderNumber(),
                    FulfillmentMessage.CHANNEL_MISSING.of(LocaleHolder.get()));
        }
        return chosen.trim();
    }

    /**
     * El canal por el que sale la guía de UN bulto: en un pedido dividido el de su clase (general o con batería);
     * si no, el único del pedido ({@link #channelFor(Order)}).
     */
    String channelFor(Order order, ParcelSplitter.Bin bin) {
        ShippingPlan plan = ShippingPlan.de(order.getShippingGroups());
        if (plan == null) {
            return channelFor(order);
        }
        return plan.channelOf(SplitByClass.classOf(bin)).trim();
    }

    /** Canal fijado en configuración, o vacío si se deja elegir al transportista. Solo sirve para cotizar. */
    private String defaultChannel() {
        return productCode != null ? productCode.trim() : "";
    }

    /** Reconstruye el bulto del pedido con las mismas reglas que la vista previa del checkout. */
    ParcelSpec parcelOf(Order order) {
        ParcelAggregator aggregator = new ParcelAggregator();
        for (OrderItem item : order.getItems()) {
            ProductEntity product = item.getProductId() != null
                    ? productRepository.findById(item.getProductId()).orElse(null)
                    : null;
            if (product == null) {
                aggregator.addUnknown(item.getQuantity());
                continue;
            }
            ProductVariantEntity variant = null;
            if (item.getVariantId() != null && product.getVariants() != null) {
                variant = product.getVariants().stream().filter(v -> item.getVariantId().equals(v.getId())).findFirst()
                        .orElse(null);
            }
            aggregator.add(product, variant, item.getQuantity());
        }
        return aggregator.build();
    }

    private static String upper(String value) {
        return value != null ? value.trim().toUpperCase() : null;
    }

    // ── Etiqueta y cancelación ───────────────────────────────────────────────────────────────────

    /**
     * Etiqueta del envío. Admite guía, número de cliente o tracking.
     *
     * <p>YunExpress devuelve la etiqueta de una de dos formas según el canal: {@code url} (un PDF alojado
     * por ellos, que es lo que devuelve el sandbox) o {@code label_string} con el contenido embebido en
     * Base64. Se prefiere el contenido embebido cuando viene, porque la URL caduca.
     */
    public String labelFor(String orderNumber) {
        JsonNode response = client.get(pathLabel(), Map.of("order_number", orderNumber));
        if (!response.path(SUCCESS).asBoolean(false)) {
            throw new IllegalStateException("YunExpress no devolvió etiqueta para " + orderNumber + ": "
                    + response.path("code").asText("") + " " + response.path("msg").asText(""));
        }
        JsonNode result = response.path(RESULT);
        if (result.isArray() && !result.isEmpty()) {
            result = result.get(0);
        }
        return labelOf(result);
    }

    /** Extrae la etiqueta del {@code result}: contenido embebido si lo hay, si no la URL. */
    static String labelOf(JsonNode result) {
        String embedded = result.path("label_string").asText("");
        if (!embedded.isBlank()) {
            return embedded;
        }
        String url = result.path("url").asText("");
        return url.isBlank() ? result.path("label_url").asText("") : url;
    }

    /** Anula la guía en YunExpress (solo posible antes de que el envío entre en almacén). */
    public boolean cancelShipment(String waybillNumber) {
        JsonNode response = client.post(pathCancel(), new YunExpressRequests.CancelShipment(waybillNumber));
        boolean ok = response.path(SUCCESS).asBoolean(false);
        if (!ok) {
            log.warn("YunExpress: no se pudo anular la guía {} -> {} {}", waybillNumber,
                    response.path("code").asText(""), response.path("msg").asText(""));
        }
        return ok;
    }

    // ── Tracking ─────────────────────────────────────────────────────────────────────────────────

    /**
     * Enlace público de seguimiento. Es el visor de YunTrack, que acepta la guía o el número de cliente.
     * <b>Formato sin medir contra un envío real</b>: si cambian la ruta, el enlace lleva a su portada.
     */
    @Override
    public String trackingUrl(String trackingNumber) {
        return trackingNumber == null || trackingNumber.isBlank()
                ? null
                : "https://www.yuntrack.com/Track/Detail/" + trackingNumber.trim();
    }

    @Override
    public TrackingSnapshot track(String trackingNumber, Instant forwardedAt, String countryCode) {
        if (isActive()) {
            return realTrack(trackingNumber, countryCode);
        }
        if (!mockAllowed()) {
            // Sin proveedor real no hay trazabilidad que dar: se deja el envío como registrado en vez de
            // inventar un avance que acabaría marcando el pedido como entregado.
            return TrackingSnapshot.withoutReply();
        }
        Instant start = forwardedAt != null ? forwardedAt : Instant.now();
        long elapsedMin = Math.max(0, Duration.between(start, Instant.now()).toMinutes());
        long stageDur = Math.max(1, mockStageMinutes);
        int stage = (int) Math.min(5, elapsedMin / stageDur);
        String country = countryCode != null ? countryCode : "destino";

        String lang = LocaleHolder.get();
        String[][] plan = {{"FORWARDED", FulfillmentMessage.SHIPMENT_REGISTERED.of(lang), "Shenzhen, CN", "EN_ALMACEN"},
                {SHIPPED, OrderMessage.PICKED_UP.of(lang), "Shenzhen, CN", "EN_ALMACEN"},
                {SHIPPED, FourPxTrackSegment.LINE_HAUL.description(), FulfillmentMessage.SIMULATED_HUB.of(lang),
                        "EN_TRANSITO"},
                {SHIPPED, FulfillmentMessage.SIMULATED_ARRIVAL.of(lang), country, "EN_DESTINO"},
                {SHIPPED, FourPxTrackSegment.DESTINATION_DELIVERY.description(),
                        FulfillmentMessage.SIMULATED_LOCAL_HUB.of(lang), "EN_REPARTO"},
                {"DELIVERED", OrderMessage.DELIVERED.of(lang), country, "ENTREGADO"},};
        List<TrackingStep> steps = new ArrayList<>();
        for (int i = 0; i <= stage; i++) {
            steps.add(new TrackingStep(OrderStatus.valueOf(plan[i][0]), plan[i][1], plan[i][2],
                    start.plus(Duration.ofMinutes(i * stageDur)), ShipmentPhase.valueOf(plan[i][3]), null));
        }
        OrderStatus current = OrderStatus.valueOf(plan[stage][0]);
        return new TrackingSnapshot(current, steps, false, ShipmentPhase.valueOf(plan[stage][3]), List.of());
    }

    /**
     * Tracking REAL: {@code GET /v1/track-service/info/get}. El parámetro admite guía, número de cliente
     * o tracking, así que sirve tanto el número que guardamos como la referencia de fulfillment.
     */
    private TrackingSnapshot realTrack(String trackingNumber, String countryCode) {
        JsonNode response = client.get(pathTrack(), Map.of("order_number", trackingNumber));
        if (!response.path(SUCCESS).asBoolean(false)) {
            log.warn("YunExpress: sin trazabilidad para {} -> {} {}", trackingNumber, response.path("code").asText(""),
                    response.path("msg").asText(""));
            return TrackingSnapshot.withoutReply();
        }
        JsonNode entry = firstTrackEntry(response.path(RESULT));
        if (entry == null) {
            return TrackingSnapshot.withoutReply();
        }
        return toSnapshot(entry.path("track_Info").path("track_events"), countryCode);
    }

    /**
     * Trazabilidad del envío consultado. YunExpress devuelve unas veces un array (una entrada por número
     * consultado) y otras el objeto suelto; como aquí siempre se pregunta por UN número, se toma la
     * primera entrada. Un array vacío es "sin trazabilidad todavía" → {@code null}.
     */
    private static JsonNode firstTrackEntry(JsonNode result) {
        if (!result.isArray()) {
            return result;
        }
        return result.isEmpty() ? null : result.get(0);
    }

    /**
     * Convierte los {@code track_events} de YunExpress en la línea temporal del pedido.
     *
     * <p>Los eventos se ordenan por fecha y el estado resultante es el del ÚLTIMO evento conocido, no el
     * más avanzado de la lista: si un paquete se devuelve después de un intento de entrega, el pedido no
     * puede quedarse en "entregado".
     */
    public TrackingSnapshot toSnapshot(JsonNode trackEvents, String countryCode) {
        List<TrackingStep> steps = new ArrayList<>();
        for (JsonNode event : trackEvents) {
            String nodeCode = event.path("track_node_code").asText("");
            YunExpressTrackNode node = YunExpressTrackNode.from(nodeCode);
            if (node == null && !nodeCode.isBlank()) {
                log.warn("YunExpress: nodo de trazabilidad desconocido '{}' — se trata como en tránsito", nodeCode);
            }
            OrderStatus status = node != null ? node.status() : OrderStatus.SHIPPED;
            String description = event.path("process_content").asText("");
            if (description.isBlank()) {
                description = node != null ? node.description() : nodeCode;
            }
            ShipmentPhase phase = node != null ? node.phase() : null;
            if (node == YunExpressTrackNode.TAXES_PAYABLE && taxAlreadyPaid(countryCode)) {
                // En DDP el impuesto ya lo hemos pagado: si la aduana lo reclama es cosa del equipo, y al comprador
                // no se le cuenta «está en la aduana, no tienes que hacer nada» por un hito que es una anomalía.
                phase = null;
            }
            steps.add(new TrackingStep(status, description, location(event, countryCode), parseInstant(event), phase,
                    nodeCode));
        }
        steps.sort(Comparator.comparing(TrackingStep::occurredAt));
        OrderStatus current = steps.isEmpty() ? OrderStatus.FORWARDED : steps.get(steps.size() - 1).status();
        // La fase del bulto es la del último nodo que CLASIFICA; un nodo sin fase (una fecha estimada, un
        // aviso de retraso) no mueve nada. Y una incidencia sale como tal para que el panel la abra.
        ShipmentPhase phase = null;
        List<TrackingIncident> incidents = new ArrayList<>();
        for (TrackingStep step : steps) {
            if (YunExpressTrackNode.TAXES_PAYABLE.name().equals(step.code()) && step.phase() == null) {
                // «De nuestros datos»: abre la incidencia y avisa al equipo, pero el comprador no recibe nada.
                incidents.add(
                        new TrackingIncident(step.code(), FulfillmentMessage.DDP_TAX_CLAIMED.of(LocaleHolder.get()),
                                true, step.description(), step.occurredAt()));
                continue;
            }
            if (step.phase() == null) {
                continue;
            }
            phase = step.phase();
            if (step.phase() == ShipmentPhase.INCIDENCIA) {
                incidents.add(new TrackingIncident(step.code(), step.description(), false, step.description(),
                        step.occurredAt()));
            }
        }
        return new TrackingSnapshot(current, steps, false, phase, List.copyOf(incidents));
    }

    /** ¿El impuesto de importación de ese destino lo pagamos nosotros (DDP)? Colombia va en DDU. */
    private boolean taxAlreadyPaid(String countryCode) {
        return taxModeFor(countryCode) != TaxMode.DDU;
    }

    /** Ubicación legible del evento: la más específica que informe YunExpress. */
    private static String location(JsonNode event, String countryCode) {
        for (String field : new String[]{"process_location", "process_city", "process_province", "process_country"}) {
            String value = event.path(field).asText("");
            if (!value.isBlank()) {
                return value;
            }
        }
        return countryCode != null ? countryCode : "";
    }

    /**
     * Fecha del evento. Se prefiere {@code process_utc_time} (viene en UTC); {@code process_time} es hora
     * local del punto de escaneo y usarla desordenaría la línea temporal entre husos horarios.
     */
    private static Instant parseInstant(JsonNode event) {
        for (String field : new String[]{"process_utc_time", "process_time"}) {
            String value = event.path(field).asText("");
            if (value.isBlank()) {
                continue;
            }
            try {
                return OffsetDateTime.parse(value).toInstant();
            } catch (DateTimeParseException e) {
                log.debug("YunExpress: fecha de trazabilidad no parseable '{}'", value);
            }
        }
        return Instant.now();
    }

    // ── Impuestos (DDP/DDU + IOSS) ───────────────────────────────────────────────────────────────

    /**
     * Modo de despacho fiscal (DDP/DDU) del país destino. Se resuelve por país en
     * {@code country_customs_rule}; el valor de {@code nexadrop.yunexpress.default-tax-mode} solo se usa
     * como red de seguridad para destinos sin regla configurada.
     */
    @Override
    public TaxMode taxModeFor(String countryCode) {
        TaxMode configured = customsValuation.taxModeFor(countryCode);
        return configured != null ? configured : TaxMode.from(defaultTaxMode);
    }

    /** Número IOSS configurado del comercio (o null), para despacho de IVA en la UE. */
    public String iossNumberOrNull() {
        return iossNumber != null && !iossNumber.isBlank() ? iossNumber.trim() : null;
    }

    /**
     * Bultos del pedido con sus partidas arancelarias, a partir del reparto real en bultos.
     *
     * <p>Se cuentan con el MISMO transportista y canal que usa el reparto: si el derecho se contase
     * sobre otro número de bultos, lo cobrado al cliente y lo liquidado en aduana dejarían de coincidir.
     */
    private List<DutyParcel> dutyParcelsOf(Order order) {
        return declaration.dutiableParcels(order, NAME, limitChannelOf(order));
    }

}
