package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import com.nx036.dropshipping.common.domain.enums.EuropeanUnion;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentChannel;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentMessage;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.SupplierPurchaseRepository;
import com.nx036.dropshipping.identity.domain.model.StreetAddress;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nx036.dropshipping.shipping.application.service.CarrierRateService;
import com.nx036.dropshipping.shipping.application.service.OrderDeclaredValue;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.application.service.ValueLimitedSplit;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FourPxClient;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FourPxErrorCode;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FourPxRequests;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FourPxResponse;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Proveedor de fulfillment con <b>4PX</b> (递四方), el transportista de las líneas 联邮通 — el segundo
 * del sistema, que <b>convive</b> con {@link YunExpressFulfillmentService} y no lo sustituye.
 *
 * <p>No compiten por decreto: {@code FulfillmentRouter} pregunta a los dos, se queda con la más barata
 * de cada plazo y el comprador elige. 4PX gana en la mayoría de los destinos compartidos y <b>llega a
 * 17 que YunExpress no cubre</b> —casi todos África y Rusia—, pero no llega a otros 17 que sí cubre el
 * otro, y por eso ninguno puede apagarse.
 *
 * <p><b>Arranca invisible.</b> Con {@code nexadrop.fourpx.enabled=false} —el valor por defecto en los
 * cuatro entornos— o sin credenciales, {@link #isSupported(String)} y {@link #supportedCountries()}
 * responden que no cubre nada, así que el checkout sigue viendo solo YunExpress. A diferencia de
 * YunExpress, <b>aquí no hay modo simulado</b>: inventar guías de un transportista que todavía no está
 * en marcha sería dar por despachados pedidos que nadie ha enviado.
 *
 * <p><b>Cuatro cosas de su contrato que condicionan este código</b> (detalle en
 * {@code docs/cainiao/API-4PX.md}):
 *
 * <ul>
 *   <li><b>Los envíos no se editan.</b> Para cambiar algo hay que cancelar y volver a crear. De ahí que
 *       el {@code ref_no} sea estable —{@code pedido-bulto}— y que antes de crear se consulte: un
 *       reintento tras un corte de red crearía una segunda guía pagada para el mismo paquete.</li>
 *   <li><b>La cotización y el seguimiento SOLO existen en producción.</b> Contra {@code open-test} la
 *       cotización en vivo falla siempre, y por eso el precio sale de la tarifa guardada y la llamada en
 *       vivo es el segundo recurso, no el primero.</li>
 *   <li><b>No hay webhook de seguimiento.</b> Lo que lo parece va en el otro sentido. Es sondeo, y con
 *       límite de ritmo ({@code DS000006}).</li>
 *   <li><b>La mercancía hay que anunciarla a su almacén</b> con la mensajería china y su número de
 *       seguimiento ({@code deliver_type=2}). YunExpress no pide nada de esto, y es lo que hace que
 *       {@link #readyToShip(Order)} aquí sí tenga trabajo.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FourPxFulfillmentService implements FulfillmentProvider {

    /**
     * Cómo se llama este transportista dentro de la plataforma. Es lo que se guarda en
     * {@code customer_order.shipping_carrier} al cobrar y lo que decide, al despachar, a quién se le pide
     * la guía.
     */
    public static final String NAME = "FOURPX";

    /** Nombre con el que viaja de cara al cliente. Se enseña: el comprador sabe con quién va su paquete. */
    private static final String CARRIER_NAME = "4PX";

    /** {@code business_type} del envío directo global, que es el servicio que usamos. */
    private static final String BUSINESS_TYPE = "BDS";

    /** {@code cargo_type} «otros», que es el valor por defecto de su API para mercancía general. */
    private static final String CARGO_TYPE_OTHER = "5";

    /** La mercancía llega a su almacén por mensajería china. En dropshipping desde 1688 es siempre este. */
    private static final String DELIVER_TYPE_COURIER_TO_WAREHOUSE = "2";

    /** {@code transport_mode} de 联邮通, la familia de líneas del canal cotizado. */
    private static final String TRANSPORT_MODE_LIANYOUTONG = "5";

    private static final String YES = "Y";
    private static final String NO = "N";

    /** Moneda en la que 4PX devuelve sus importes de tarifa ({@code lump_sum_fee}). */
    private static final String ITS_RATE_CURRENCY = "CNY";

    /** Moneda obligatoria para declarar dentro de la Unión Europea. */
    private static final String EU_CURRENCY = "EUR";

    /** Moneda obligatoria para declarar fuera de la Unión Europea. */
    private static final String NON_EU_CURRENCY = "USD";

    private final CarrierShippingZoneRepository zoneRepository;
    private final FourPxClient client;
    private final CustomsValuationService customsValuation;
    /** La declaración aduanera, compartida con el otro transportista: los dos declaran lo mismo. */
    private final OrderDeclaration declaration;
    /** Su tarifa llega en RMB; la plataforma cotiza en céntimos USD. */
    private final CurrencyRateService currencyRateService;
    private final CarrierChannelLimitService channelLimits;
    private final CarrierRateService carrierRateService;
    /**
     * Las compras al proveedor chino. De aquí salen las dos cosas que 4PX necesita y YunExpress no: si
     * la mercancía va ya camino de su almacén y con qué guía interna la va a reconocer.
     */
    private final SupplierPurchaseRepository purchases;
    /**
     * Revalida el canal del pedido contra el contrato justo antes de emitir cada guía. Es lo que impide
     * que un pedido salga por un canal que ya no admite su mercancía —o por uno elegido a ciegas.
     */
    private final ShipmentChannel shipmentChannel;

    @Value("${nexadrop.fourpx.enabled:false}")
    private boolean enabled;

    /**
     * Canal por el que se emite la guía ({@code logistics_product_code}). Vacío = se resuelve con el que
     * eligió el cliente y, si no hay, con el más barato medido.
     *
     * <p>No se adivina: su formato de dos caracteres coincide con los códigos reales, pero el canal de la
     * oferta no aparece en su catálogo público. Sale de {@link #logisticsProducts()}.
     */
    @Value("${nexadrop.fourpx.product-code:}")
    private String productCode;

    /** Canales contratados, separados por comas. Vacío = sin restricción. */
    @Value("${nexadrop.fourpx.allowed-product-codes:}")
    private String allowedProductCodes;

    /**
     * Destinos donde 4PX tiene habilitado {@code duty_type=F} (DDP_Platform: recaudan y liquidan el IVA
     * ellos), separados por comas.
     *
     * <p><b>Arranca VACÍO a propósito.</b> Es la única forma honesta: mientras 4PX no confirme por
     * escrito que ese modo está habilitado para la cuenta y en qué países, no se puede vender DDP por
     * este canal. Con la lista vacía todo sale DDU —el impuesto lo paga el destinatario—, que es lo que
     * de verdad pasaría. Prometer impuestos incluidos y que luego se los reclamen al comprador en su
     * puerta es el fallo que esto evita.
     */
    @Value("${nexadrop.fourpx.ddp-countries:}")
    private String ddpCountries;

    /** Espera de la cotización en vivo. Corta a propósito: el checkout no puede quedarse colgado. */
    @Value("${nexadrop.fourpx.quote-timeout-seconds:6}")
    private long quoteTimeoutSeconds;

    /** Valor máximo declarado por bulto, en céntimos USD. 0 = sin tope. */
    @Value("${nexadrop.fourpx.max-parcel-value-cents:0}")
    private int maxParcelValueCents;

    /** Unidades máximas por bulto. 0 = sin tope. */
    @Value("${nexadrop.fourpx.max-parcel-units:0}")
    private int maxParcelUnits;

    /** Peso máximo por bulto cuando el canal no tiene límite sembrado, en gramos. */
    @Value("${nexadrop.fourpx.max-parcel-weight-grams:30000}")
    private int maxParcelWeightGrams;

    /**
     * Cada cuánto, como mínimo, se vuelve a preguntar por la trayectoria de la MISMA guía.
     *
     * <p>Es el freno de ritmo que pide su API: 4PX responde {@code DS000006 操作太频繁} cuando se llama
     * demasiado seguido, y no hay webhook que evite el sondeo. El planificador recorre todos los pedidos
     * activos <b>cada minuto</b>, y una trayectoria no cambia cada minuto: preguntarlo a ese ritmo es
     * gastar el cupo para enterarse de lo mismo sesenta veces por hora. Con el freno, cada guía se
     * consulta como mucho una vez cada media hora y las demás vueltas del planificador no la tocan.
     */
    @Value("${nexadrop.fourpx.track-min-interval-minutes:30}")
    private long trackMinIntervalMinutes;

    /**
     * Cuándo se sondeó por última vez cada guía.
     *
     * <p>Vive en memoria y por réplica a propósito: el planificador corre con cerrojo en una sola réplica
     * ({@code ShedLock}), así que no hace falta compartirlo, y perderlo al reiniciar solo cuesta una
     * vuelta de sondeo de más. Guardarlo en base de datos sería una escritura por pedido y por minuto
     * para ahorrar una lectura.
     */
    private final Map<String, Instant> lastPoll = new ConcurrentHashMap<>();

    /**
     * Guías a las que 4PX respondió {@code DS000006} (límite de ritmo) y hasta cuándo se las deja en paz.
     * Aparte del freno normal porque ese se puede apagar con intervalo 0 —para probar— y el límite de ritmo
     * de un servidor ajeno no se negocia.
     */
    private final Map<String, Instant> throttledByLimit = new ConcurrentHashMap<>();

    /** Cuánto se deja una guía en paz tras un {@code DS000006}. */
    private static final Duration RATE_LIMIT_BACKOFF = Duration.ofHours(1);

    /** Códigos de trayectoria con una forma que no reconocemos que ya se han avisado (una vez por código). */
    private final Set<String> notifiedUnknownCodes = ConcurrentHashMap.newKeySet();

    /** Guías cuyo número de última milla se ha consultado hace poco, para no repetir la consulta cada minuto. */
    private final Map<String, Instant> lastNumberQuery = new ConcurrentHashMap<>();

    /** Tope del registro de sondeos, para que no crezca sin fin con las guías ya entregadas. */
    private static final int MAX_REMEMBERED_WAYBILLS = 10_000;

    /**
     * Las operaciones del router con su versión. En un enum porque la versión es parte del contrato de
     * cada operación —no una sola para toda la API— y porque entra en la firma: equivocarla no da un
     * error que lo diga, da un rechazo genérico.
     */
    private enum ApiMethod {

        /** Crear el envío directo. El núcleo. */
        CREATE("ds.xms.order.create", "1.1.0"),

        /** Consultar el envío: estado, pesos verificados y el número que llegó vacío. */
        QUERY("ds.xms.order.get", "1.1.0"),

        /** Anular el envío. Solo antes de que entre en su almacén. */
        CANCEL("ds.xms.order.cancel", "1.0.0"),

        /** Pedir la etiqueta. */
        LABEL("ds.xms.label.get", "1.1.0"),

        /** Los canales realmente abiertos de la cuenta. */
        CANALES("ds.xms.logistics_product.getlist", "1.0.0"),

        /** Corregir el peso preavisado sin cancelar y volver a crear. <b>Solo producción.</b> */
        CORRECT_WEIGHT("ds.xms.order.updateweight", "1.0.0"),

        /** Trayectoria del envío. <b>Solo producción.</b> */
        TRACK("tr.order.tracking.get", "1.0.0"),

        /** Cotización. <b>Solo producción.</b> */
        QUOTE("ds.xms.estimated_cost.get", "1.0.0");

        private final String name;
        private final String version;

        ApiMethod(String name, String version) {
            this.name = name;
            this.version = version;
        }
    }

    private FourPxResponse call(ApiMethod method, Object payload) {
        return client.call(method.name, method.version, payload);
    }

    /** ¿Encendido y con credenciales? Si no, el transportista no existe para el resto de la plataforma. */
    private boolean isActive() {
        return enabled && client.hasCredentials();
    }

    // ── Cobertura ────────────────────────────────────────────────────────────────────────────────

    @Override
    public String name() {
        return NAME;
    }

    /**
     * ¿Llega a este destino?
     *
     * <p>Apagado responde que <b>no llega a ninguna parte</b>, y no es lo mismo que no tener filas: con
     * la cobertura sembrada y el interruptor en falso, decir que sí haría que el checkout ofreciera un
     * transportista que después no puede emitir ni una guía.
     */
    @Override
    public boolean isSupported(String countryCode) {
        return zone(countryCode).isPresent();
    }

    @Override
    public List<SupportedCountry> supportedCountries() {
        if (!isActive()) {
            return List.of();
        }
        return zoneRepository.findByCarrierIgnoreCaseAndEnabledTrueOrderByCountryNameAsc(NAME).stream()
                .map(z -> new SupportedCountry(z.getCountryCode(), z.getCountryName())).toList();
    }

    private Optional<CarrierShippingZoneEntity> zone(String countryCode) {
        if (!isActive() || countryCode == null || countryCode.isBlank()) {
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
        CarrierShippingZoneEntity zone = z.get();
        List<ShippingOption> options = storedRateOptions(zone.getCountryCode(), parcel);
        if (options.isEmpty()) {
            options = liveQuotedOptions(zone.getCountryCode(), parcel);
        }
        if (!options.isEmpty()) {
            // Sin elección explícita se cobra la primera, que es la más barata.
            ShippingOption cheapest = options.getFirst();
            return new ShippingQuote(true, zone.getCountryCode(), cheapest.amountUsdCents(), CARRIER_NAME, CARRIER_NAME,
                    cheapest.etaMinDays(), cheapest.etaMaxDays(), zone.getZone(), options);
        }
        // Último recurso: la tarifa de reserva de la cobertura. Así el checkout nunca se queda sin
        // respuesta, que es lo que dejaría la venta sin cerrar.
        int billables = chargeableWeightGrams(parcel, defaultChannel(), zone.getCountryCode());
        double kg = Math.max(0.1, billables / 1000.0);
        int amount = zone.getBaseCents() + (int) Math.round(zone.getPerKgCents() * kg);
        return new ShippingQuote(true, zone.getCountryCode(), amount, CARRIER_NAME, CARRIER_NAME, zone.getEtaMinDays(),
                zone.getEtaMaxDays(), zone.getZone());
    }

    /**
     * Las opciones calculadas con la <b>tarifa guardada</b>, que es la vía normal.
     *
     * <p>Y aquí lo es más que con el otro transportista: la cotización de 4PX <b>no existe en su entorno
     * de pruebas</b>, así que sin tarifa medida no hay precio que enseñar hasta que se apunte a
     * producción. El peso facturable se calcula por canal, con el divisor de cada uno.
     */
    private List<ShippingOption> storedRateOptions(String countryCode, ParcelSpec parcel) {
        if (carrierRateService == null) {
            return List.of();
        }
        Set<String> contracted = contractedChannels();
        List<ShippingOption> out = new ArrayList<>();
        // UNA opción por canal, no una por fila: cada canal guarda varios tramos y recorrerlos todos
        // ofrecería el mismo canal repetido en el checkout.
        for (String channel : carrierRateService.channelsOf(NAME, countryCode)) {
            if (!contracted.isEmpty() && !contracted.contains(channel)) {
                continue;
            }
            int billables = chargeableWeightGrams(parcel, channel, countryCode);
            CarrierRateEntity rate = carrierRateService.rateFor(NAME, channel, countryCode, billables).orElse(null);
            BigDecimal rmb = carrierRateService.freightRmb(NAME, channel, countryCode, billables).orElse(null);
            if (rate == null || rmb == null) {
                continue;
            }
            Integer cents = toUsdCents(rmb, ITS_RATE_CURRENCY, countryCode);
            if (cents == null) {
                continue;
            }
            out.add(new ShippingOption(channel, rate.getChannelName(), cents, rate.getMinDays(), rate.getMaxDays()));
        }
        out.sort(Comparator.comparingInt(ShippingOption::amountUsdCents));
        return out;
    }

    /**
     * Cotización en vivo con {@code ds.xms.estimated_cost.get}.
     *
     * <p><b>Solo funciona en producción</b> («只支持生产环境调用»), así que contra el entorno de pruebas
     * esto falla siempre y de forma esperada. Por eso el fallo se registra en {@code debug} y no en
     * {@code warn}: llenar el registro de avisos por algo que sabemos que no existe acabaría tapando los
     * avisos que sí importan. Y nunca propaga: una cotización no puede tumbar el checkout.
     */
    private List<ShippingOption> liveQuotedOptions(String countryCode, ParcelSpec parcel) {
        int billables = chargeableWeightGrams(parcel, defaultChannel(), countryCode);
        List<String> channels = new ArrayList<>(contractedChannels());
        FourPxRequests.EstimatedCost request = new FourPxRequests.EstimatedCost(countryCode, Math.max(1, billables),
                parcel.hasDimensions() ? cm(parcel.lengthMm()) : null,
                parcel.hasDimensions() ? cm(parcel.widthMm()) : null,
                parcel.hasDimensions() ? cm(parcel.heightMm()) : null, "P", null, channels.isEmpty() ? null : channels);
        try {
            FourPxResponse reply = client.call(ApiMethod.QUOTE.name, ApiMethod.QUOTE.version, request,
                    Duration.ofSeconds(quoteTimeoutSeconds));
            return optionsOf(reply, countryCode);
        } catch (RuntimeException e) {
            log.debug("4PX: sin cotización en vivo para {} ({} g) -> {}", countryCode, billables, e.getMessage());
            return List.of();
        }
    }

    /**
     * Las opciones que salen de una respuesta de cotización.
     *
     * <p>Su {@code data} llega como <b>cadena con un array JSON dentro</b> en esta interfaz; de
     * normalizarlo se encarga {@link FourPxResponse}, así que aquí ya es una lista.
     */
    List<ShippingOption> optionsOf(FourPxResponse reply, String countryCode) {
        List<ShippingOption> out = new ArrayList<>();
        for (JsonNode row : reply.data()) {
            String channel = row.path("logistics_product_code").asText("");
            String amount = row.path("lump_sum_fee").asText("");
            if (channel.isBlank() || amount.isBlank()) {
                continue;
            }
            Integer cents = toUsdCents(new BigDecimal(amount), ITS_RATE_CURRENCY, countryCode);
            if (cents == null) {
                continue;
            }
            int[] deadline = deadlineOf(row.path("estimated_time").asText(""));
            out.add(new ShippingOption(channel, row.path("remarks").asText(""), cents, deadline[0], deadline[1]));
        }
        out.sort(Comparator.comparingInt(ShippingOption::amountUsdCents));
        return out;
    }

    /**
     * El plazo que declara el canal ({@code "3 - 7"}, {@code "7"}, vacío) como [mínimo, máximo] en días.
     * Cero cuando no lo informa, que es como la plataforma dice «no lo sé» y no «llega hoy».
     */
    static int[] deadlineOf(String estimatedTime) {
        if (estimatedTime == null || estimatedTime.isBlank()) {
            return new int[]{0, 0};
        }
        String[] parts = estimatedTime.split("-");
        try {
            int min = Integer.parseInt(parts[0].trim());
            int max = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : min;
            return new int[]{min, max};
        } catch (NumberFormatException e) {
            return new int[]{0, 0};
        }
    }

    /** De la divisa del transportista a céntimos USD, o {@code null} si falta la tasa de cambio. */
    private Integer toUsdCents(BigDecimal amount, String currency, String countryCode) {
        BigDecimal usd = currencyRateService.toUsd(amount, currency);
        if (usd == null) {
            log.warn("4PX: no se pudo convertir {} {} a USD para {}", amount, currency, countryCode);
            return null;
        }
        return usd.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue();
    }

    /**
     * Lo que cotiza cada canal para un peso limpio, en RMB. Es lo que usa el refresco de tarifas para
     * MEDIR, y por eso está en el puerto.
     *
     * <p>Devuelve vacío mientras se apunte al entorno de pruebas, porque allí la cotización no existe:
     * la tabla de tarifa de 4PX solo se puede sembrar contra producción.
     */
    @Override
    public Map<String, Poll> probeRateRmb(String countryCode, int grams) {
        if (!isActive()) {
            return Map.of();
        }
        FourPxRequests.EstimatedCost request = new FourPxRequests.EstimatedCost(countryCode, Math.max(1, grams), null,
                null, null, "P", null, contractedChannelsOrNull());
        Map<String, Poll> out = new LinkedHashMap<>();
        try {
            for (JsonNode row : call(ApiMethod.QUOTE, request).data()) {
                String channel = row.path("logistics_product_code").asText("");
                String amount = row.path("lump_sum_fee").asText("");
                if (channel.isBlank() || amount.isBlank()) {
                    continue;
                }
                int[] deadline = deadlineOf(row.path("estimated_time").asText(""));
                out.put(channel,
                        new Poll(new BigDecimal(amount), row.path("remarks").asText(""), deadline[0], deadline[1]));
            }
        } catch (RuntimeException e) {
            log.debug("4PX: no se pudo sondear la tarifa de {} a {} g -> {}", countryCode, grams, e.getMessage());
        }
        return out;
    }

    private List<String> contractedChannelsOrNull() {
        Set<String> contracted = contractedChannels();
        return contracted.isEmpty() ? null : new ArrayList<>(contracted);
    }

    /** Los canales contratados, leídos de la configuración. Conjunto vacío = sin restricción. */
    private Set<String> contractedChannels() {
        if (allowedProductCodes == null || allowedProductCodes.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(allowedProductCodes.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .map(s -> s.toUpperCase(Locale.ROOT)).collect(Collectors.toSet());
    }

    @Override
    public int billableWeight(ParcelSpec parcel, String channel, String countryCode) {
        return chargeableWeightGrams(parcel, channel, countryCode);
    }

    /**
     * Peso FACTURABLE del bulto: el mayor entre el real y el volumétrico, y nunca por debajo del mínimo
     * del canal.
     *
     * <p>El divisor sale de la pareja {@code (canal, país)} de {@code carrier_channel_limit}, igual que
     * con el otro transportista — y esa tabla ya lleva el transportista en la clave, así que el divisor
     * de un canal de 4PX no se mezcla con el de un canal del otro aunque el código coincida.
     *
     * <p>Lo que <b>no</b> se copia de YunExpress es su umbral de volumen mínimo: ese es un comportamiento
     * de sus líneas de small parcel, no de 4PX. Aquí quien dice si el volumétrico entra en la factura es
     * su propia tabla de canales ({@code billing_volume_weight}), reflejada en el límite sembrado.
     */
    int chargeableWeightGrams(ParcelSpec parcel, String channelCode, String countryCode) {
        ChannelLimit limit = limitsFor(channelCode, countryCode);
        int real = Math.max(1, parcel.weightGrams());
        int billable = Math.max(real, limit.minBillableGrams());
        if (!limit.appliesVolumetric() || !parcel.hasDimensions()) {
            return billable;
        }
        int volumetric = (int) Math.round(parcel.volumeCm3() / limit.volumetricDivisor() * 1000.0);
        return Math.max(billable, volumetric);
    }

    private ChannelLimit limitsFor(String channelCode, String countryCode) {
        if (channelLimits != null) {
            return channelLimits.resolve(NAME, channelCode, countryCode);
        }
        return new ChannelLimit(channelCode, countryCode, maxParcelWeightGrams, 0, 0, 0, 0, 0, false,
                CarrierChannelLimitService.LimitSource.GLOBAL);
    }

    /** Canal fijado en configuración, o vacío si se resuelve por tarifa. */
    private String defaultChannel() {
        return productCode != null ? productCode.trim() : "";
    }

    // ── Crear envío ──────────────────────────────────────────────────────────────────────────────

    /**
     * ¿Puede 4PX emitir ya la guía de este pedido?
     *
     * <p>Aquí este método sí hace trabajo, y es la diferencia operativa de fondo con el otro
     * transportista: 4PX <b>recibe</b> la mercancía en su almacén de Shenzhen, así que al crear el envío
     * hay que decirle con qué mensajería china y con qué número de seguimiento va a llegarle. Sin ese
     * dato el alta se acepta igual y su almacén se queda con un paquete que no sabe de quién es.
     *
     * <p>Se exige que <b>TODAS</b> las compras del pedido lleven ya su guía interna, no solo una: un
     * pedido de dos proveedores donde uno ha enviado y el otro no tiene mercancía a medias, y anunciar
     * media mercancía arranca el reloj del seguimiento del comprador sobre un paquete que no está.
     *
     * <p>Un «no» es <b>todavía no</b>: el pedido espera y se reintenta, sin ensuciar la bandeja de
     * incidencias.
     */
    @Override
    public boolean readyToShip(Order order) {
        List<SupplierPurchaseEntity> ofOrder = purchases.findByOrderId(order.getId());
        if (ofOrder.isEmpty()) {
            // Pedidos anteriores a que existieran las compras registradas: su mercancía se gestionó fuera
            // del sistema, y bloquearlos ahora congelaría envíos que ya estaban en marcha.
            return true;
        }
        return ofOrder.stream().allMatch(c -> c.getDomesticTracking() != null && !c.getDomesticTracking().isBlank());
    }

    /**
     * Crea TODAS las guías del pedido: una por bulto.
     *
     * <p>Si un bulto falla a mitad se lanza {@link PartialShipmentException} con las guías ya emitidas
     * dentro: están pagadas y tienen que quedar persistidas y a la vista de quien las anule. Perderlas
     * aquí significaría que nadie sabe que existen.
     */
    @Override
    public List<FulfillmentResult> createShipments(Order order) {
        if (!isActive()) {
            throw new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT, FulfillmentMessage.CARRIER_NOT_OPERATIONAL
                    .of(LocaleHolder.get(), CARRIER_NAME, enabled, client.hasCredentials()));
        }
        // Lo PRIMERO, antes de repartir y antes de llamar a nadie: el pedido lleva transportista y canal,
        // y una declaración incompleta no sale. Son cosas del PEDIDO y no de cada bulto, así que se
        // comprueban aquí: dentro del bucle, el fallo saldría envuelto en un «envío parcial» de cero
        // bultos, que no es lo que ha pasado y confunde a quien lo mire en la bandeja de incidencias.
        shipmentChannel.requireChannel(order, NAME);
        requireCompleteCustoms(order);
        String channel = channelOf(order);
        List<ParcelSplitter.Bin> parcels = splitOrder(order);
        // TODOS los bultos se revalidan antes de emitir NINGUNA guía: si el segundo no es admisible y el
        // primero ya se emitió, esa guía está pagada y hay que anularla a mano.
        for (ParcelSplitter.Bin parcel : parcels) {
            shipmentChannel.require(order, NAME, parcel);
        }
        if (parcels.size() > 1) {
            log.info("4PX: pedido {} repartido en {} bultos por los límites del canal", order.getOrderNumber(),
                    parcels.size());
        }
        // Lo que se declara de cada bulto: la mercancía NETA de descuento (lo que paga el comprador sin su impuesto), por
        // bulto y por línea, igual que YunExpress. Las unidades del reparto ya son netas (unitsOf).
        List<OrderDeclaredValue.Parcel> values = declaration.declaredValue(order, parcels, null, false);
        List<FulfillmentResult> results = new ArrayList<>();
        for (int i = 0; i < parcels.size(); i++) {
            try {
                results.add(createParcelWaybill(order, parcels.get(i), i + 1, channel, values.get(i)));
            } catch (RuntimeException e) {
                log.error("4PX: el bulto {} del pedido {} falló con {} guía(s) ya emitida(s): {}", i + 1,
                        order.getOrderNumber(), results.size(), e.getMessage());
                throw new PartialShipmentException(results, e);
            }
        }
        return results;
    }

    /**
     * Corta el envío si a la declaración le falta cualquiera de los datos obligatorios.
     *
     * <p>PERMANENTE porque reintentarlo no va a hacer aparecer una partida arancelaria: el pedido cae de
     * inmediato en la bandeja del panel en vez de gastar tres intentos en silencio, y el botón de
     * relanzar vuelve a intentarlo cuando el producto esté corregido.
     */
    void requireCompleteCustoms(Order order) {
        List<String> gaps = declaration.customsGaps(declaration.linesOf(order));
        if (gaps.isEmpty()) {
            return;
        }
        throw new FulfillmentFailure(FulfillmentFailure.Kind.PERMANENT, FulfillmentMessage.CUSTOMS_DATA_MISSING
                .of(LocaleHolder.get(), order.getOrderNumber(), String.join("; ", gaps)));
    }

    @Override
    public List<PlannedParcel> plannedParcels(Order order) {
        List<PlannedParcel> planned = new ArrayList<>();
        for (ParcelSplitter.Bin parcel : splitOrder(order)) {
            planned.add(new PlannedParcel(planned.size() + 1, parcel.spec().weightGrams(),
                    Math.toIntExact(parcel.valueCents()), channelOf(order), contentOf(parcel)));
        }
        return planned;
    }

    /** El reparto del pedido en bultos, para las pruebas. */
    List<ParcelSplitter.Bin> splitOrderBins(Order order) {
        return splitOrder(order);
    }

    private List<ParcelSplitter.Bin> splitOrder(Order order) {
        ChannelLimit limit = limitsFor(channelOf(order), order.getShippingCountry());
        CarrierChannelLimitService.VolumeCap volume = channelLimits == null
                ? new CarrierChannelLimitService.VolumeCap(limit.volumetricDivisor(), 0)
                : channelLimits.volumeCap(order.getShippingCountry());
        ParcelSplitter.Limits limits = limit.splitLimits(volume, maxParcelValueCents, maxParcelUnits);
        CustomsValuationService.DeclaredValueRule rule = customsValuation.declaredValueRule(order.getShippingCountry());
        return OrderDeclaration.chargedParcels(order, ValueLimitedSplit.of(declaration.unitsOf(order), limits),
                rule != null ? rule : CustomsValuationService.DeclaredValueRule.GOODS_ONLY);
    }

    /**
     * Canal por el que se emite la guía: el que <b>eligió el cliente</b> y quedó anotado en el pedido, y
     * ninguno más. Entre el pedido y el despacho la tarifa cambia, así que recalcular «el más barato»
     * ahora significaría cobrar una forma de envío y usar otra, con otro plazo.
     *
     * <p>Un pedido sin canal NO cae en el {@code product-code} de configuración: no mira qué lleva el
     * pedido. Se corta con un fallo PERMANENTE; {@link ShipmentChannel} ya lo habría parado antes y este es
     * el cinturón por si alguien llega aquí sin pasar por él.
     */
    private String channelOf(Order order) {
        String chosen = order.getShippingChannelCode();
        if (chosen == null || chosen.isBlank()) {
            throw FulfillmentFailure.inadmissibleChannel(order.getOrderNumber(),
                    FulfillmentMessage.CHANNEL_MISSING.of(LocaleHolder.get()));
        }
        return chosen.trim();
    }

    /**
     * Crea la guía de UN bulto, de forma <b>idempotente</b>.
     *
     * <p>Antes de crear se consulta por el {@code ref_no}. Es lo que evita la guía duplicada: sus envíos
     * no se editan y un alta repetida responde «ya existe», así que un reintento tras un corte de red —
     * donde no se sabe si la primera llegó— crearía un segundo envío pagado para el mismo paquete. Y la
     * consulta se lee por la <b>longitud de {@code data}</b>, no por el {@code result}: 4PX dice «no
     * existe» con un éxito y la lista vacía.
     */
    private FulfillmentResult createParcelWaybill(Order order, ParcelSplitter.Bin parcel, int sequenceNo,
            String channel, OrderDeclaredValue.Parcel value) {
        String refNo = order.getOrderNumber() + "-" + sequenceNo;
        int etaMax = zone(order.getShippingCountry()).map(CarrierShippingZoneEntity::getEtaMaxDays).orElse(20);
        JsonNode alreadyCreated = existingShipment(refNo);
        if (alreadyCreated != null) {
            log.info("4PX: el bulto {} del pedido {} ya existía con ref {}; se reutiliza en vez de duplicarlo",
                    sequenceNo, order.getOrderNumber(), refNo);
            return resultOf(alreadyCreated.path("consignment_info"), order, parcel, sequenceNo, etaMax, channel,
                    parcelDeclaration(order, parcel, value), value);
        }
        ShipmentDeclaration declaredOne = parcelDeclaration(order, parcel, value);
        FourPxRequests.CreateOrder request = registrationBody(order, parcel, refNo, channel, value);
        FourPxResponse reply = call(ApiMethod.CREATE, request);
        if (!reply.hasData()) {
            throw new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT,
                    FulfillmentMessage.PARCEL_ACCEPTED_WITHOUT_NUMBER.of(LocaleHolder.get(), sequenceNo,
                            order.getOrderNumber()));
        }
        return resultOf(reply.data(), order, parcel, sequenceNo, etaMax, channel, declaredOne, value);
    }

    /**
     * El envío que ya existe con ese {@code ref_no}, o {@code null} si no hay ninguno.
     *
     * <p>Un fallo de la consulta <b>no</b> se traga: si no se puede comprobar si el envío existe, crear a
     * ciegas es justamente lo que duplica la guía. Se propaga como transitorio y se reintenta.
     */
    private JsonNode existingShipment(String refNo) {
        FourPxResponse reply = call(ApiMethod.QUERY, new FourPxRequests.GetOrder(refNo));
        if (!reply.hasData()) {
            return null;
        }
        JsonNode data = reply.data();
        return data.isArray() ? data.get(0) : data;
    }

    /** El resultado del puerto a partir de los números que devuelve 4PX, en el alta o en la consulta. */
    private FulfillmentResult resultOf(JsonNode numbers, Order order, ParcelSplitter.Bin parcel, int sequenceNo,
            int etaMax, String channel, ShipmentDeclaration declaredOne, OrderDeclaredValue.Parcel value) {
        String itsNumber = numbers.path("4px_tracking_no").asText("");
        String waybill = numbers.path("ds_consignment_no").asText("");
        if (itsNumber.isBlank() && waybill.isBlank()) {
            throw new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT, FulfillmentMessage.PARCEL_WITHOUT_NUMBER
                    .of(LocaleHolder.get(), CARRIER_NAME, sequenceNo, order.getOrderNumber()) + ": " + numbers);
        }
        // El número del proveedor final —el del seguimiento de última milla— PUEDE VENIR VACÍO: lo toman
        // de forma asíncrona. Se enseña el de 4PX, que ya sirve para seguir el envío desde el preaviso, y
        // la consulta posterior lo completa. Sin este respaldo el pedido se quedaría sin número.
        String lastMile = numbers.path("logistics_channel_no").asText("");
        String tracking = !lastMile.isBlank() ? lastMile : (!itsNumber.isBlank() ? itsNumber : waybill);
        return new FulfillmentResult(CARRIER_NAME, tracking, !waybill.isBlank() ? waybill : itsNumber, etaMax,
                sequenceNo, parcel.spec().weightGrams(), (int) value.valueCents(), channel, contentOf(parcel),
                declaredOne);
    }

    /** Qué líneas del pedido —y cuántas unidades de cada una— viajan en este bulto. */
    private static List<ParcelContent> contentOf(ParcelSplitter.Bin parcel) {
        Map<Integer, Integer> byLine = new LinkedHashMap<>();
        for (ParcelSplitter.Unit unit : parcel.units()) {
            byLine.merge(unit.lineIndex(), 1, Integer::sum);
        }
        List<ParcelContent> out = new ArrayList<>();
        byLine.forEach((line, quantity) -> out.add(new ParcelContent(line, quantity)));
        return out;
    }

    /**
     * Cuerpo del alta de un bulto.
     *
     * <p>La moneda la decide el <b>destino</b> y no el pedido: EUR dentro de la Unión Europea y USD
     * fuera, y todas las monedas del mensaje coherentes entre sí («货币类型保持一致»). Mandar la moneda del
     * pedido haría que un comprador que paga en pesos declarase en pesos, y eso lo rechazan.
     */
    FourPxRequests.CreateOrder registrationBody(Order order, ParcelSplitter.Bin parcel, String refNo, String channel) {
        return registrationBody(order, parcel, refNo, channel,
                declaration.declaredValue(order, List.of(parcel), null, false).getFirst());
    }

    /** El alta con el valor declarado del bulto ya repartido ({@link OrderDeclaration#declaredValue}). */
    FourPxRequests.CreateOrder registrationBody(Order order, ParcelSplitter.Bin parcel, String refNo, String channel,
            OrderDeclaredValue.Parcel value) {
        String destination = order.getShippingCountry();
        String currency = declaredCurrency(destination);
        CustomsValuation valuation = customsValuation.valuate(destination,
                Math.max(0, order.getSubtotalCents() - order.getDiscountCents()), order.getTaxCents(),
                OrderDeclaration.dutiableParcels(splitOrder(order)));
        List<FourPxRequests.DeclareProduct> declaredOnes = declaredLines(order, parcel, currency, value);
        FourPxRequests.Parcel packageBox = new FourPxRequests.Parcel(Math.max(1, parcel.spec().weightGrams()),
                parcel.spec().hasDimensions() ? cm(parcel.spec().lengthMm()) : null,
                parcel.spec().hasDimensions() ? cm(parcel.spec().widthMm()) : null,
                parcel.spec().hasDimensions() ? cm(parcel.spec().heightMm()) : null,
                inTargetCurrency((int) value.valueCents(), currency), currency, parcel.spec().withBattery() ? YES : NO,
                declaredOnes);
        // El IOSS solo viaja a la UE, en DDP y bajo la franquicia: la misma regla que YunExpress.
        String ioss = YunExpressFulfillmentService.declaresIoss(valuation) ? iossNumberOrNull() : null;
        return new FourPxRequests.CreateOrder(refNo, BUSINESS_TYPE, dutyTypeOf(destination), CARGO_TYPE_OTHER,
                new FourPxRequests.LogisticsService(channel), ioss, null, null, NO, List.of(packageBox), null,
                recipientOf(order), new FourPxRequests.ReturnInfo(NO, NO), howGoodsArrive(order));
    }

    /**
     * {@code duty_type}: quién paga el impuesto en destino.
     *
     * <p>{@code F} es {@code DDP_Platform} —4PX recauda y liquida el IVA con su propio número—, y es el
     * único modo con el que este negocio puede vender impuestos incluidos en la UE sin IOSS propio. Se
     * manda <b>solo donde esté confirmado por escrito</b> que la cuenta lo tiene habilitado; en el resto
     * va {@code U} (DDU), que es lo que de verdad ocurre: el impuesto lo paga el destinatario.
     *
     * <p>Mandar {@code F} donde no está habilitado no falla de forma visible: el envío sale, nadie
     * liquida el IVA y se lo reclaman al comprador en su puerta después de habérselo cobrado aquí.
     */
    String dutyTypeOf(String countryCode) {
        return ddpCountries().contains(normalize(countryCode)) ? "F" : "U";
    }

    private Set<String> ddpCountries() {
        if (ddpCountries == null || ddpCountries.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(ddpCountries.split(",")).map(FourPxFulfillmentService::normalize).filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }

    /** EUR dentro de la Unión, USD fuera. Es su regla y provoca rechazos si se mezcla. */
    static String declaredCurrency(String countryCode) {
        return EuropeanUnion.contains(countryCode) ? EU_CURRENCY : NON_EU_CURRENCY;
    }

    /**
     * Las líneas de declaración que viajan en este bulto, con la cantidad que de verdad lleva.
     *
     * <p>Los dos unitarios —exportación e importación— van con el mismo valor, que es lo que recomienda
     * su guía: declararlos distintos abre la puerta a que la aduana de destino liquide sobre una base
     * que no es la que se le cobró al comprador.
     *
     * <p>{@code material} y {@code uses} NO se mandan aunque los tengamos: su guía dice que fuera de los
     * canales DHL y FedEx conviene no mandarlos.
     */
    private List<FourPxRequests.DeclareProduct> declaredLines(Order order, ParcelSplitter.Bin parcel, String currency,
            OrderDeclaredValue.Parcel value) {
        // Las líneas salen del propio bulto, con su valor neto: antes se tomaban las líneas fusionadas de TODO el pedido
        // y se indexaban con el lineIndex del artículo, que deja de coincidir en cuanto dos artículos comparten línea.
        List<FourPxRequests.DeclareProduct> out = new ArrayList<>();
        for (OrderDeclaration.Line l : declaration.parcelLines(order, parcel, value)) {
            int quantity = l.quantity();
            BigDecimal unitAmount = inCurrencyFrom(BigDecimal.valueOf(l.unitAmount()), l.currency(), currency);
            String tariffLine = digitsOnly(l.tariffLine());
            out.add(new FourPxRequests.DeclareProduct(l.localName(), l.nameEn(), quantity, unitAmount, currency,
                    unitAmount, currency, l.brand(), l.brand(), tariffLine, tariffLine, normalize(l.originCountry()),
                    grams(l.unitWeightKg()), l.supplierUrl()));
        }
        return out;
    }

    /** La partida arancelaria solo con dígitos, que es como la exige su validador. */
    static String digitsOnly(String hsCode) {
        if (hsCode == null) {
            return null;
        }
        String cleaned = hsCode.replaceAll("\\D", "");
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static Integer grams(double kg) {
        return kg > 0 ? (int) Math.round(kg * 1000) : null;
    }

    /** Céntimos USD a la moneda de la declaración. */
    private BigDecimal inTargetCurrency(int centsUsd, String currency) {
        return inCurrencyFrom(BigDecimal.valueOf(centsUsd, 2), NON_EU_CURRENCY, currency);
    }

    /**
     * Convierte un importe a la moneda de la declaración pasando por USD, que es la divisa canónica de la
     * plataforma. Si falta la tasa de cambio se devuelve el importe tal cual: es mejor declarar con la
     * cifra del pedido que no declarar nada, y la incoherencia de moneda la denuncia 4PX al validar.
     */
    private BigDecimal inCurrencyFrom(BigDecimal amount, String from, String until) {
        if (amount == null) {
            return null;
        }
        String source = from == null || from.isBlank() ? NON_EU_CURRENCY : from.toUpperCase(Locale.ROOT);
        if (source.equals(until)) {
            return amount.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal usd = source.equals(NON_EU_CURRENCY) ? amount : currencyRateService.toUsd(amount, source);
        if (usd == null) {
            log.warn("4PX: sin tasa de cambio de {} a USD; se declara el importe sin convertir", source);
            return amount.setScale(2, RoundingMode.HALF_UP);
        }
        if (NON_EU_CURRENCY.equals(until)) {
            return usd.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal destination = currencyRateService.usdTo(usd, until);
        return (destination != null ? destination : usd).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Destinatario a partir del snapshot de dirección del pedido.
     *
     * <p>Ojo con sus nombres: {@code street} es la PRIMERA línea de la dirección y {@code district} la
     * segunda. Leerlos como «calle» y «barrio» —que es lo que parecen— manda la dirección incompleta.
     * Con número de casa, {@code street} lleva «calle número» (la etiqueta se imprime de ahí) y
     * {@code house_number} el número solo.
     */
    private FourPxRequests.Party recipientOf(Order order) {
        String[] name = YunExpressFulfillmentService.splitName(order.getShippingFullName());
        return new FourPxRequests.Party(name[0], name[1], null, order.getShippingPhone(), order.getShippingEmail(),
                order.getShippingPostalCode(), normalize(order.getShippingCountry()), order.getShippingState(),
                order.getShippingCity(), order.getShippingLine2(),
                StreetAddress.withNumber(order.getShippingLine1(), order.getShippingHouseNumber()),
                order.getShippingHouseNumber() == null || order.getShippingHouseNumber().isBlank()
                        ? null
                        : order.getShippingHouseNumber().trim());
    }

    /**
     * Cómo le va a llegar la mercancía a su almacén: por mensajería china, con su guía interna.
     *
     * <p>Con varias compras se manda la primera que tenga guía y se deja constancia en el registro: su
     * modelo admite <b>un</b> paquete entrante por envío, y un pedido repartido entre dos proveedores
     * llega en dos. Eso no lo resuelve el código, lo resuelve el almacén consolidando, y por eso queda
     * escrito en vez de elegirse en silencio.
     */
    private FourPxRequests.DeliverType howGoodsArrive(Order order) {
        List<SupplierPurchaseEntity> withWaybill = purchases.findByOrderId(order.getId()).stream()
                .filter(c -> c.getDomesticTracking() != null && !c.getDomesticTracking().isBlank())
                .sorted(Comparator.comparing(SupplierPurchaseEntity::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        if (withWaybill.isEmpty()) {
            // No debería llegarse aquí: readyToShip() lo impide. Si pasa, se avisa en vez de mandar el
            // bloque a medias, porque el alta se aceptaría igual.
            log.warn("4PX: el pedido {} se está dando de alta sin guía interna de la compra; su almacén no sabrá"
                    + " qué paquete entrante es", order.getOrderNumber());
            return new FourPxRequests.DeliverType(DELIVER_TYPE_COURIER_TO_WAREHOUSE, null);
        }
        if (withWaybill.size() > 1) {
            log.info("4PX: el pedido {} llega al almacén en {} paquetes del proveedor; se anuncia el primero ({})",
                    order.getOrderNumber(), withWaybill.size(), withWaybill.getFirst().getDomesticTracking());
        }
        SupplierPurchaseEntity purchase = withWaybill.getFirst();
        return new FourPxRequests.DeliverType(DELIVER_TYPE_COURIER_TO_WAREHOUSE,
                new FourPxRequests.ExpressTo4px(purchase.getDomesticCarrier(), purchase.getDomesticTracking()));
    }

    // ── Etiqueta, consulta, anulación y peso ─────────────────────────────────────────────────────

    /**
     * Etiqueta del envío, pidiendo la declaración fusionada en el mismo PDF.
     *
     * <p>{@code is_print_merge} solo fusiona lo que además se pida pieza a pieza: pedir la fusión sin
     * pedir la declaración devuelve la etiqueta sola y sin avisar de nada.
     *
     * <p>Devuelve la URL de descarga del PDF, que es lo que dan: {@code data.label_url_info}, donde
     * conviven hasta tres enlaces —etiqueta, declaración y albarán—. Con la fusión pedida, el que vale es
     * el de la etiqueta.
     *
     * <p><b>El tamaño NO se pide aquí</b>: se elige al crear el envío, en {@code label_config_info}.
     * Mandarlo en esta llamada es un campo que su servidor descarta en silencio.
     */
    public String labelFor(String refNo) {
        FourPxResponse reply = call(ApiMethod.LABEL, new FourPxRequests.GetLabel(refNo, "PDF", YES, YES, YES));
        if (!reply.hasData()) {
            throw new IllegalStateException("4PX no devolvió etiqueta para " + refNo + ": " + reply.errorDetail());
        }
        return labelOf(reply.data());
    }

    /**
     * El enlace de la etiqueta dentro de su respuesta. Prueba los tres de {@code label_url_info} en el
     * orden en que sirven —la fusionada primero— y, si no hay ninguno, acepta un {@code data} que sea
     * directamente la URL, que es lo que devuelve su interfaz de etiquetas por lote.
     */
    static String labelOf(JsonNode data) {
        JsonNode links = data.path("label_url_info");
        for (String field : new String[]{"logistics_label", "custom_label", "package_label"}) {
            String url = links.path(field).asText("");
            if (!url.isBlank()) {
                return url;
            }
        }
        String direct = data.isTextual() ? data.asText("") : "";
        return direct.isBlank() ? null : direct;
    }

    /**
     * Anula el envío. 4PX exige motivo, así que no es opcional.
     *
     * <p>Solo se puede antes de que el paquete salga de su almacén; después responde {@code DS000014} y
     * hay que gestionarlo como devolución.
     */
    public boolean cancelShipment(String refNo, String reason) {
        try {
            call(ApiMethod.CANCEL, new FourPxRequests.CancelOrder(refNo, reason));
            return true;
        } catch (FulfillmentFailure e) {
            log.warn("4PX: no se pudo anular {} -> {}", refNo, e.getMessage());
            return false;
        }
    }

    /**
     * Corrige el peso preavisado de un bulto sin cancelar y volver a crear. <b>Solo producción.</b>
     *
     * <p>Sirve solo mientras el paquete está preavisado y aún no ha llegado a su almacén: es la ventana
     * en la que se puede arreglar un peso de catálogo equivocado sin perder la guía.
     */
    public boolean updateWeight(String refNo, int grams) {
        try {
            call(ApiMethod.CORRECT_WEIGHT, new FourPxRequests.UpdateWeight(refNo, Math.max(1, grams)));
            return true;
        } catch (FulfillmentFailure e) {
            log.warn("4PX: no se pudo corregir el peso de {} -> {}", refNo, e.getMessage());
            return false;
        }
    }

    /**
     * Lo que 4PX sabe del envío una vez lo tiene: su estado, los <b>pesos verificados</b> en almacén —que
     * son los que facturan— y si el destino resultó ser zona remota.
     *
     * <p>Devuelve {@link Optional#empty()} cuando no existe, que es lo que significa su respuesta con la
     * lista vacía.
     */
    public Optional<ShipmentState> statusOf(String refNo) {
        JsonNode shipment = existingShipment(refNo);
        if (shipment == null) {
            return Optional.empty();
        }
        JsonNode info = shipment.path("consignment_info");
        JsonNode weights = shipment.path("parcel_confirm_info");
        return Optional.of(new ShipmentState(info.path("consignment_status").asText(""),
                info.path("4px_tracking_no").asText(""), info.path("logistics_channel_no").asText(""),
                YES.equalsIgnoreCase(info.path("oda_result_sign").asText("")),
                YES.equalsIgnoreCase(info.path("is_hold_sign").asText("")), info.path("get_no_exmsg").asText(""),
                weights.path("confirm_parcel_weight").asInt(0)));
    }

    /**
     * El envío tal como lo ve 4PX.
     *
     * @param estado {@code D} borrador, {@code P} preavisado, {@code V} entregado al proveedor,
     *     {@code H} en almacén, {@code C} salido, {@code F} completado, {@code R} devuelto, {@code X}
     *     cerrado
     * @param zonaRemota recargo por zona remota, que no se conoce hasta que ellos lo comprueban
     * @param retenido su propia marca de retención
     * @param errorAlTomarNumero por qué no consiguieron número de última milla, cuando no lo hay
     * @param pesoVerificadoGramos el peso que midieron en almacén, que es por el que facturan
     */
    public record ShipmentState(String status, String itsNumber, String lastMileNumber, boolean remoteZone,
            boolean held, String errorTakingNumber, int verifiedWeightGrams) {
    }

    /**
     * Los canales que la cuenta tiene <b>realmente abiertos</b>, con su nombre.
     *
     * <p>Es la única fuente fiable del código de canal: su catálogo público es comercial y no dice qué
     * puede usar esta cuenta. Sirve también para el panel de salud del transportista.
     */
    public List<SupportedCountry> logisticsProducts() {
        FourPxResponse reply = call(ApiMethod.CANALES,
                new FourPxRequests.LogisticsProducts(TRANSPORT_MODE_LIANYOUTONG));
        List<SupportedCountry> out = new ArrayList<>();
        for (JsonNode channel : reply.data()) {
            out.add(new SupportedCountry(channel.path("logistics_product_code").asText(""),
                    channel.path("logistics_product_name_en").asText("")));
        }
        return out;
    }

    // ── Seguimiento ──────────────────────────────────────────────────────────────────────────────

    /**
     * Seguimiento del envío. <b>Por sondeo</b>, porque 4PX no empuja hitos: lo que parece un webhook en su
     * documentación va en el sentido contrario.
     *
     * <p><b>Cuando no se sabe nada, se dice que no se sabe</b> ({@link TrackingSnapshot#withoutReply()}): un
     * freno de ritmo, el transportista apagado, un error de red, un {@code DS000006} o el
     * {@code AT014002} de «aún no hay trayectoria» no son un estado del paquete. Antes devolvían
     * FORWARDED y el sondeo lo escribía en el bulto.
     *
     * <p>Las <b>incidencias de aduana quedan fuera de la línea temporal</b> y salen en
     * {@link TrackingSnapshot#incidents()}. No es un descarte de
     * información: «la aduana china ha retenido tu pedido por infracción de marca» no es un hito para el
     * comprador, es un producto que hay que retirar del catálogo.
     */
    @Override
    public TrackingSnapshot track(String trackingNumber, Instant forwardedAt, String countryCode) {
        if (!isActive() || isThrottled(trackingNumber)) {
            return TrackingSnapshot.withoutReply();
        }
        return query(trackingNumber, countryCode);
    }

    /** Lo mismo sin el freno de 30 minutos, para el botón del panel: un administrador no espera. */
    @Override
    public TrackingSnapshot trackUnthrottled(String trackingNumber, Instant forwardedAt, String countryCode) {
        if (!isActive()) {
            return TrackingSnapshot.withoutReply();
        }
        return query(trackingNumber, countryCode);
    }

    private TrackingSnapshot query(String trackingNumber, String countryCode) {
        JsonNode milestones;
        try {
            milestones = call(ApiMethod.TRACK, new FourPxRequests.GetTracking(trackingNumber)).data()
                    .path("trackingList");
        } catch (RuntimeException e) {
            return withoutDataBecause(trackingNumber, e);
        }
        return aSnapshot(milestones, countryCode);
    }

    /**
     * Qué se hace con un fallo del seguimiento. «Sin trayectoria todavía» es lo normal en un envío recién
     * creado y va a {@code debug}; el límite de ritmo aparta la guía una hora; cualquier otra cosa es un
     * aviso, porque a {@code debug} el seguimiento de una guía rota se quedaba congelado sin que nadie lo
     * viera.
     */
    private TrackingSnapshot withoutDataBecause(String trackingNumber, RuntimeException e) {
        String message = e.getMessage();
        if (FourPxErrorCode.NO_TRAJECTORY.appearsIn(message)) {
            log.debug("4PX: la guía {} aún no tiene trayectoria", trackingNumber);
        } else if (FourPxErrorCode.TOO_MANY_CALLS.appearsIn(message)) {
            throttledByLimit.put(trackingNumber, Instant.now().plus(RATE_LIMIT_BACKOFF));
            log.warn("4PX: límite de ritmo en el seguimiento de {}; se deja esa guía una hora", trackingNumber);
        } else {
            log.warn("4PX: sin trazabilidad para {} -> {}", trackingNumber, message);
        }
        return TrackingSnapshot.withoutReply();
    }

    /** ¿Hay que saltarse esta guía ahora? Por un {@code DS000006} reciente o por el freno normal. */
    private boolean isThrottled(String trackingNumber) {
        Instant until = trackingNumber == null ? null : throttledByLimit.get(trackingNumber);
        if (until != null) {
            if (Instant.now().isBefore(until)) {
                return true;
            }
            throttledByLimit.remove(trackingNumber);
        }
        return polledJustNow(trackingNumber);
    }

    @Override
    public String trackingUrl(String trackingNumber) {
        return trackingNumber == null || trackingNumber.isBlank()
                ? null
                : "https://track.4px.com/#/result/0/" + trackingNumber.trim();
    }

    /**
     * Completa el número de última milla cuando al crear la guía llegó vacío (lo toman de forma
     * asíncrona). Se consulta a lo sumo cada {@code track-min-interval-minutes}, por guía.
     */
    @Override
    public Optional<String> definitiveTrackingNumber(String refNo, boolean unthrottled) {
        if (!isActive() || refNo == null || refNo.isBlank()) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        Instant previous = lastNumberQuery.get(refNo);
        if (!unthrottled && trackMinIntervalMinutes > 0 && previous != null
                && previous.isAfter(now.minus(Duration.ofMinutes(trackMinIntervalMinutes)))) {
            return Optional.empty();
        }
        if (lastNumberQuery.size() >= MAX_REMEMBERED_WAYBILLS) {
            lastNumberQuery.clear();
        }
        lastNumberQuery.put(refNo, now);
        try {
            return statusOf(refNo).map(ShipmentState::lastMileNumber).filter(n -> !n.isBlank());
        } catch (RuntimeException e) {
            log.warn("4PX: no se pudo completar el número de última milla de {} -> {}", refNo, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> shippingLabel(String refNo) {
        return isActive() ? Optional.ofNullable(labelFor(refNo)) : Optional.empty();
    }

    @Override
    public boolean cancelAtCarrier(String refNo, String reason) {
        return isActive() && cancelShipment(refNo, reason);
    }

    /**
     * ¿Se ha preguntado por esta guía hace demasiado poco?
     *
     * <p>Anota el momento cuando contesta que no, así que llamarlo <b>consume</b> el turno: es a
     * propósito, porque el que pregunta es quien va a llamar. Un intervalo de cero o negativo desactiva
     * el freno, que es lo que hace falta para poder probar el sondeo sin esperar media hora.
     */
    private boolean polledJustNow(String trackingNumber) {
        if (trackMinIntervalMinutes <= 0 || trackingNumber == null || trackingNumber.isBlank()) {
            return false;
        }
        Instant now = Instant.now();
        Instant limit = now.minus(Duration.ofMinutes(trackMinIntervalMinutes));
        Instant previous = lastPoll.get(trackingNumber);
        if (previous != null && previous.isAfter(limit)) {
            return true;
        }
        if (lastPoll.size() >= MAX_REMEMBERED_WAYBILLS) {
            // Las guías entregadas dejan de sondearse y su entrada se queda ahí. Se limpian las que ya
            // están fuera de la ventana: son exactamente las que no frenan nada.
            lastPoll.entrySet().removeIf(e -> e.getValue().isBefore(limit));
        }
        lastPoll.put(trackingNumber, now);
        return false;
    }

    /**
     * Convierte su {@code trackingList} en la línea temporal del pedido, la fase del bulto y sus incidencias.
     *
     * <p>El estado resultante es el del <b>último hito conocido</b>, no el más avanzado: si un paquete se
     * devuelve después de un intento de entrega, el pedido no puede quedarse en «entregado». (Quien lo
     * aplica al bulto solo lo deja avanzar.)
     *
     * <p><b>Un código que no tiene la forma {@code FPX_<tramo>_<código>} se guarda como hito pero NO
     * mueve nada</b>: va con estado FORWARDED, sin fase, y no cuenta para el estado actual. Antes contaba
     * como tránsito y adelantaba el pedido por un código que quizá ni es de seguimiento (su propia ficha
     * de ejemplo devuelve {@code "AA"}). Se avisa una sola vez por código.
     *
     * <p>La <b>fase</b> es la del último hito, incidencias incluidas: una incidencia posterior a todo
     * hito clasificado deja el bulto en {@code INCIDENCIA}, y si el viaje sigue después, la fase sigue.
     * Una devolución añade además una incidencia, porque el administrador tiene que decidir qué hacer.
     */
    TrackingSnapshot aSnapshot(JsonNode trackingList, String countryCode) {
        List<TrackingStep> steps = new ArrayList<>();
        List<TrackingIncident> incidents = new ArrayList<>();
        for (JsonNode milestone : trackingList) {
            String codeText = milestone.path("businessLinkCode").asText("");
            Instant when = momentOf(milestone);
            if (FourPxCustomsIssue.isIncident(codeText)) {
                log.warn("4PX: incidencia de aduana {} — {}", codeText, FourPxCustomsIssue.explain(codeText));
                FourPxCustomsIssue knownOne = FourPxCustomsIssue.of(codeText);
                incidents.add(new TrackingIncident(codeText, FourPxCustomsIssue.explain(codeText),
                        knownOne != null && knownOne.ourFault(), milestone.path("trackingContent").asText(""), when));
                continue;
            }
            FourPxTrackSegment tier = FourPxTrackSegment.from(codeText);
            if (tier == null && !codeText.isBlank() && notifiedUnknownCodes.add(codeText)) {
                log.warn("4PX: código de trayectoria '{}' con una forma que no reconocemos — se guarda el hito y no"
                        + " se mueve el estado", codeText);
            }
            String text = milestone.path("trackingContent").asText("");
            if (text.isBlank()) {
                text = tier != null ? tier.description() : codeText;
            }
            if (tier == FourPxTrackSegment.RETURN) {
                incidents.add(new TrackingIncident(codeText,
                        FulfillmentMessage.PARCEL_RETURNED_TO_ORIGIN.of(LocaleHolder.get()), false,
                        milestone.path("trackingContent").asText(""), when));
            }
            OrderStatus status = tier != null ? tier.status() : OrderStatus.FORWARDED;
            steps.add(new TrackingStep(status, text, locationOf(milestone, countryCode), when,
                    tier != null ? tier.phase() : null, codeText));
        }
        steps.sort(Comparator.comparing(TrackingStep::occurredAt));
        return new TrackingSnapshot(currentStatus(steps), steps, false, currentPhase(steps, incidents),
                List.copyOf(incidents));
    }

    /** El estado del último hito que SABEMOS leer; los de forma desconocida no cuentan. */
    private static OrderStatus currentStatus(List<TrackingStep> steps) {
        for (int i = steps.size() - 1; i >= 0; i--) {
            if (steps.get(i).phase() != null) {
                return steps.get(i).status();
            }
        }
        return OrderStatus.FORWARDED;
    }

    /**
     * La fase del último hito o incidencia por fecha; los hitos sin fase no la mueven. A igualdad de
     * instante gana el hito: una devolución trae su propia incidencia con la misma hora y la fase que vale
     * es {@code DEVUELTO}.
     */
    private static ShipmentPhase currentPhase(List<TrackingStep> steps, List<TrackingIncident> incidents) {
        ShipmentPhase phase = null;
        Instant from = Instant.MIN;
        for (TrackingIncident incident : incidents) {
            if (!incident.occurredAt().isBefore(from)) {
                phase = ShipmentPhase.INCIDENCIA;
                from = incident.occurredAt();
            }
        }
        for (TrackingStep step : steps) {
            if (step.phase() != null && !step.occurredAt().isBefore(from)) {
                phase = step.phase();
                from = step.occurredAt();
            }
        }
        return phase;
    }

    private static String locationOf(JsonNode milestone, String countryCode) {
        for (String field : new String[]{"occurLocation", "city", "country"}) {
            String value = milestone.path(field).asText("");
            if (!value.isBlank()) {
                return value;
            }
        }
        return countryCode != null ? countryCode : "";
    }

    /** Formato de fecha de sus hitos, que llega SIN huso: el huso va en su propio campo. */
    private static final DateTimeFormatter MILESTONE_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * Momento del hito, combinando {@code occurDatetime} con {@code timeZone}.
     *
     * <p><b>Son dos campos y hay que usar los dos.</b> La fecha llega como hora local del punto de
     * escaneo («2015-06-30 11:25:52») y el huso va aparte («UTC-05:00»). Tomar la fecha por UTC desplaza
     * cada hito hasta medio día y, con escaneos en husos distintos, <b>reordena la línea temporal</b>:
     * el pedido pasaría a «entregado» antes de «en reparto». Sin huso se asume UTC, que es lo único
     * razonable, y se deja constancia.
     */
    static Instant momentOf(JsonNode milestone) {
        String date = milestone.path("occurDatetime").asText("");
        if (date.isBlank()) {
            return Instant.now();
        }
        try {
            LocalDateTime local = LocalDateTime.parse(date.trim(), MILESTONE_DATE);
            return local.toInstant(timeZoneOf(milestone.path("timeZone").asText("")));
        } catch (DateTimeParseException e) {
            log.debug("4PX: fecha de trazabilidad no parseable '{}'", date);
            return Instant.now();
        }
    }

    /** El huso del hito: su campo viene como {@code UTC-05:00}, y vacío significa UTC. */
    static ZoneOffset timeZoneOf(String timeZone) {
        if (timeZone == null || timeZone.isBlank()) {
            return ZoneOffset.UTC;
        }
        String text = timeZone.trim().toUpperCase(Locale.ROOT).replace("UTC", "").replace("GMT", "");
        if (text.isBlank()) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneOffset.of(text);
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }

    // ── Impuestos ────────────────────────────────────────────────────────────────────────────────

    /**
     * Modo de despacho fiscal del destino.
     *
     * <p><b>DDP solo donde 4PX tenga habilitado {@code duty_type=F}</b>, porque es el único modo en el
     * que ellos liquidan el IVA. En el resto DDU, aunque la regla del país diga DDP para el otro
     * transportista: la regla describe lo que se puede ofrecer con IOSS propio o con el prepago de
     * YunExpress, y por este canal ninguna de las dos cosas existe todavía. Decir DDP aquí cobraría el
     * impuesto en el checkout para que se lo reclamaran otra vez al comprador en destino.
     */
    @Override
    public TaxMode taxModeFor(String countryCode) {
        return ddpCountries().contains(normalize(countryCode)) ? TaxMode.DDP : TaxMode.DDU;
    }

    /** Número IOSS del comercio, si lo hay. Hoy no hay propio: es la negociación que sigue abierta. */
    @Value("${nexadrop.fourpx.ioss-number:}")
    private String iossNumber;

    private String iossNumberOrNull() {
        return iossNumber != null && !iossNumber.isBlank() ? iossNumber.trim() : null;
    }

    private ShipmentDeclaration parcelDeclaration(Order order, ParcelSplitter.Bin parcel,
            OrderDeclaredValue.Parcel value) {
        String currency = declaredCurrency(order.getShippingCountry());
        List<DeclaredLine> lines = new ArrayList<>();
        for (OrderDeclaration.Line l : declaration.parcelLines(order, parcel, value)) {
            int quantity = l.quantity();
            // Marca y origen SÍ se archivan aquí, al contrario que con YunExpress: a 4PX se le transmiten
            // de verdad, y esta copia es «lo que se transmitió». Material y uso van a nulo por lo mismo:
            // en este canal no se mandan.
            lines.add(new DeclaredLine(l.nameEn(), l.localName(), digitsOnly(l.tariffLine()), l.brand(),
                    normalize(l.originCountry()), quantity,
                    inCurrencyFrom(BigDecimal.valueOf(l.unitAmount()), l.currency(), currency), currency,
                    BigDecimal.valueOf(l.unitWeightKg()), null, null, l.sku(), l.supplierUrl(), null, null, null));
        }
        FourPxRequests.Party a = recipientOf(order);
        DeclaredReceiver recipient = new DeclaredReceiver(a.firstName(), a.lastName(), a.country(), a.state(), a.city(),
                addressLines(a), a.postCode(), a.phone(), a.email());
        return new ShipmentDeclaration(recipient, lines);
    }

    /** Las líneas de dirección en el orden en que se mandaron: {@code street} primero, {@code district} después. */
    private static List<String> addressLines(FourPxRequests.Party a) {
        List<String> lines = new ArrayList<>();
        if (a.street() != null && !a.street().isBlank()) {
            lines.add(a.street().trim());
        }
        if (a.district() != null && !a.district().isBlank()) {
            lines.add(a.district().trim());
        }
        return lines;
    }

    /** Milímetros a centímetros con dos decimales, que es la unidad y la precisión que pide su API. */
    private static BigDecimal cm(int millimetres) {
        return BigDecimal.valueOf(millimetres).divide(BigDecimal.valueOf(10), 2, RoundingMode.HALF_UP);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }
}
