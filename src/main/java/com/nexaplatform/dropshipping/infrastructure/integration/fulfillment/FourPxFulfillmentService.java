package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexaplatform.dropshipping.application.service.CanalDelEnvio;
import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService;
import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nexaplatform.dropshipping.application.service.CarrierRateService;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService.CustomsValuation;
import com.nexaplatform.dropshipping.application.service.DeclaracionDelPedido;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter;
import com.nexaplatform.dropshipping.application.service.ValorDeclaradoDelPedido;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import com.nexaplatform.dropshipping.domain.enums.TaxMode;
import com.nexaplatform.dropshipping.domain.enums.UnionEuropea;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.domain.model.StreetAddress;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.SupplierPurchaseRepository;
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
    public static final String NOMBRE = "FOURPX";

    /** Nombre con el que viaja de cara al cliente. Se enseña: el comprador sabe con quién va su paquete. */
    private static final String CARRIER_NAME = "4PX";

    /** {@code business_type} del envío directo global, que es el servicio que usamos. */
    private static final String BUSINESS_TYPE = "BDS";

    /** {@code cargo_type} «otros», que es el valor por defecto de su API para mercancía general. */
    private static final String CARGO_TYPE_OTROS = "5";

    /** La mercancía llega a su almacén por mensajería china. En dropshipping desde 1688 es siempre este. */
    private static final String DELIVER_TYPE_MENSAJERIA_AL_ALMACEN = "2";

    /** {@code transport_mode} de 联邮通, la familia de líneas del canal cotizado. */
    private static final String TRANSPORT_MODE_LIANYOUTONG = "5";

    private static final String SI = "Y";
    private static final String NO = "N";

    /** Moneda en la que 4PX devuelve sus importes de tarifa ({@code lump_sum_fee}). */
    private static final String MONEDA_DE_SU_TARIFA = "CNY";

    /** Moneda obligatoria para declarar dentro de la Unión Europea. */
    private static final String MONEDA_UE = "EUR";

    /** Moneda obligatoria para declarar fuera de la Unión Europea. */
    private static final String MONEDA_FUERA_DE_LA_UE = "USD";

    private final CarrierShippingZoneRepository zoneRepository;
    private final FourPxClient client;
    private final CustomsValuationService customsValuation;
    /** La declaración aduanera, compartida con el otro transportista: los dos declaran lo mismo. */
    private final DeclaracionDelPedido declaracion;
    /** Su tarifa llega en RMB; la plataforma cotiza en céntimos USD. */
    private final CurrencyRateService currencyRateService;
    private final CarrierChannelLimitService channelLimits;
    private final CarrierRateService carrierRateService;
    /**
     * Las compras al proveedor chino. De aquí salen las dos cosas que 4PX necesita y YunExpress no: si
     * la mercancía va ya camino de su almacén y con qué guía interna la va a reconocer.
     */
    private final SupplierPurchaseRepository compras;
    /**
     * Revalida el canal del pedido contra el contrato justo antes de emitir cada guía. Es lo que impide
     * que un pedido salga por un canal que ya no admite su mercancía —o por uno elegido a ciegas.
     */
    private final CanalDelEnvio canalDelEnvio;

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
    private final Map<String, Instant> ultimoSondeo = new ConcurrentHashMap<>();

    /**
     * Guías a las que 4PX respondió {@code DS000006} (límite de ritmo) y hasta cuándo se las deja en paz.
     * Aparte del freno normal porque ese se puede apagar con intervalo 0 —para probar— y el límite de ritmo
     * de un servidor ajeno no se negocia.
     */
    private final Map<String, Instant> frenadasPorLimite = new ConcurrentHashMap<>();

    /** Cuánto se deja una guía en paz tras un {@code DS000006}. */
    private static final Duration ESPERA_TRAS_LIMITE_DE_RITMO = Duration.ofHours(1);

    /** Códigos de trayectoria con una forma que no reconocemos que ya se han avisado (una vez por código). */
    private final Set<String> codigosDesconocidosAvisados = ConcurrentHashMap.newKeySet();

    /** Guías cuyo número de última milla se ha consultado hace poco, para no repetir la consulta cada minuto. */
    private final Map<String, Instant> ultimaConsultaDeNumero = new ConcurrentHashMap<>();

    /** Tope del registro de sondeos, para que no crezca sin fin con las guías ya entregadas. */
    private static final int MAX_GUIAS_RECORDADAS = 10_000;

    /**
     * Las operaciones del router con su versión. En un enum porque la versión es parte del contrato de
     * cada operación —no una sola para toda la API— y porque entra en la firma: equivocarla no da un
     * error que lo diga, da un rechazo genérico.
     */
    private enum Metodo {

        /** Crear el envío directo. El núcleo. */
        CREAR("ds.xms.order.create", "1.1.0"),

        /** Consultar el envío: estado, pesos verificados y el número que llegó vacío. */
        CONSULTAR("ds.xms.order.get", "1.1.0"),

        /** Anular el envío. Solo antes de que entre en su almacén. */
        ANULAR("ds.xms.order.cancel", "1.0.0"),

        /** Pedir la etiqueta. */
        ETIQUETA("ds.xms.label.get", "1.1.0"),

        /** Los canales realmente abiertos de la cuenta. */
        CANALES("ds.xms.logistics_product.getlist", "1.0.0"),

        /** Corregir el peso preavisado sin cancelar y volver a crear. <b>Solo producción.</b> */
        CORREGIR_PESO("ds.xms.order.updateweight", "1.0.0"),

        /** Trayectoria del envío. <b>Solo producción.</b> */
        SEGUIMIENTO("tr.order.tracking.get", "1.0.0"),

        /** Cotización. <b>Solo producción.</b> */
        COTIZAR("ds.xms.estimated_cost.get", "1.0.0");

        private final String nombre;
        private final String version;

        Metodo(String nombre, String version) {
            this.nombre = nombre;
            this.version = version;
        }
    }

    private FourPxResponse llama(Metodo metodo, Object payload) {
        return client.call(metodo.nombre, metodo.version, payload);
    }

    /** ¿Encendido y con credenciales? Si no, el transportista no existe para el resto de la plataforma. */
    private boolean isActive() {
        return enabled && client.hasCredentials();
    }

    // ── Cobertura ────────────────────────────────────────────────────────────────────────────────

    @Override
    public String nombre() {
        return NOMBRE;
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
        return zoneRepository.findByCarrierIgnoreCaseAndEnabledTrueOrderByCountryNameAsc(NOMBRE).stream()
                .map(z -> new SupportedCountry(z.getCountryCode(), z.getCountryName())).toList();
    }

    private Optional<CarrierShippingZoneEntity> zone(String countryCode) {
        if (!isActive() || countryCode == null || countryCode.isBlank()) {
            return Optional.empty();
        }
        return zoneRepository.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(NOMBRE, countryCode.trim())
                .filter(CarrierShippingZoneEntity::isEnabled);
    }

    // ── Cotización ───────────────────────────────────────────────────────────────────────────────

    @Override
    public ShippingQuote quote(String countryCode, ParcelSpec parcel) {
        Optional<CarrierShippingZoneEntity> z = zone(countryCode);
        if (z.isEmpty()) {
            return ShippingQuote.unsupported(countryCode);
        }
        CarrierShippingZoneEntity zona = z.get();
        List<ShippingOption> opciones = opcionesDeLaTarifaGuardada(zona.getCountryCode(), parcel);
        if (opciones.isEmpty()) {
            opciones = opcionesCotizadasEnVivo(zona.getCountryCode(), parcel);
        }
        if (!opciones.isEmpty()) {
            // Sin elección explícita se cobra la primera, que es la más barata.
            ShippingOption masBarata = opciones.getFirst();
            return new ShippingQuote(true, zona.getCountryCode(), masBarata.amountUsdCents(), CARRIER_NAME,
                    CARRIER_NAME, masBarata.etaMinDays(), masBarata.etaMaxDays(), zona.getZone(), opciones);
        }
        // Último recurso: la tarifa de reserva de la cobertura. Así el checkout nunca se queda sin
        // respuesta, que es lo que dejaría la venta sin cerrar.
        int facturables = chargeableWeightGrams(parcel, defaultChannel(), zona.getCountryCode());
        double kg = Math.max(0.1, facturables / 1000.0);
        int importe = zona.getBaseCents() + (int) Math.round(zona.getPerKgCents() * kg);
        return new ShippingQuote(true, zona.getCountryCode(), importe, CARRIER_NAME, CARRIER_NAME, zona.getEtaMinDays(),
                zona.getEtaMaxDays(), zona.getZone());
    }

    /**
     * Las opciones calculadas con la <b>tarifa guardada</b>, que es la vía normal.
     *
     * <p>Y aquí lo es más que con el otro transportista: la cotización de 4PX <b>no existe en su entorno
     * de pruebas</b>, así que sin tarifa medida no hay precio que enseñar hasta que se apunte a
     * producción. El peso facturable se calcula por canal, con el divisor de cada uno.
     */
    private List<ShippingOption> opcionesDeLaTarifaGuardada(String countryCode, ParcelSpec parcel) {
        if (carrierRateService == null) {
            return List.of();
        }
        Set<String> contratados = contractedChannels();
        List<ShippingOption> out = new ArrayList<>();
        // UNA opción por canal, no una por fila: cada canal guarda varios tramos y recorrerlos todos
        // ofrecería el mismo canal repetido en el checkout.
        for (String canal : carrierRateService.canalesDe(NOMBRE, countryCode)) {
            if (!contratados.isEmpty() && !contratados.contains(canal)) {
                continue;
            }
            int facturables = chargeableWeightGrams(parcel, canal, countryCode);
            CarrierRateEntity tarifa = carrierRateService.tarifaPara(NOMBRE, canal, countryCode, facturables)
                    .orElse(null);
            BigDecimal rmb = carrierRateService.fleteRmb(NOMBRE, canal, countryCode, facturables).orElse(null);
            if (tarifa == null || rmb == null) {
                continue;
            }
            Integer cents = aCentimosUsd(rmb, MONEDA_DE_SU_TARIFA, countryCode);
            if (cents == null) {
                continue;
            }
            out.add(new ShippingOption(canal, tarifa.getNombreCanal(), cents, tarifa.getDiasMin(),
                    tarifa.getDiasMax()));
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
    private List<ShippingOption> opcionesCotizadasEnVivo(String countryCode, ParcelSpec parcel) {
        int facturables = chargeableWeightGrams(parcel, defaultChannel(), countryCode);
        List<String> canales = new ArrayList<>(contractedChannels());
        FourPxRequests.EstimatedCost peticion = new FourPxRequests.EstimatedCost(countryCode, Math.max(1, facturables),
                parcel.hasDimensions() ? cm(parcel.lengthMm()) : null,
                parcel.hasDimensions() ? cm(parcel.widthMm()) : null,
                parcel.hasDimensions() ? cm(parcel.heightMm()) : null, "P", null, canales.isEmpty() ? null : canales);
        try {
            FourPxResponse respuesta = client.call(Metodo.COTIZAR.nombre, Metodo.COTIZAR.version, peticion,
                    Duration.ofSeconds(quoteTimeoutSeconds));
            return opcionesDe(respuesta, countryCode);
        } catch (RuntimeException e) {
            log.debug("4PX: sin cotización en vivo para {} ({} g) -> {}", countryCode, facturables, e.getMessage());
            return List.of();
        }
    }

    /**
     * Las opciones que salen de una respuesta de cotización.
     *
     * <p>Su {@code data} llega como <b>cadena con un array JSON dentro</b> en esta interfaz; de
     * normalizarlo se encarga {@link FourPxResponse}, así que aquí ya es una lista.
     */
    List<ShippingOption> opcionesDe(FourPxResponse respuesta, String countryCode) {
        List<ShippingOption> out = new ArrayList<>();
        for (JsonNode fila : respuesta.data()) {
            String canal = fila.path("logistics_product_code").asText("");
            String importe = fila.path("lump_sum_fee").asText("");
            if (canal.isBlank() || importe.isBlank()) {
                continue;
            }
            Integer cents = aCentimosUsd(new BigDecimal(importe), MONEDA_DE_SU_TARIFA, countryCode);
            if (cents == null) {
                continue;
            }
            int[] plazo = plazoDe(fila.path("estimated_time").asText(""));
            out.add(new ShippingOption(canal, fila.path("remarks").asText(""), cents, plazo[0], plazo[1]));
        }
        out.sort(Comparator.comparingInt(ShippingOption::amountUsdCents));
        return out;
    }

    /**
     * El plazo que declara el canal ({@code "3 - 7"}, {@code "7"}, vacío) como [mínimo, máximo] en días.
     * Cero cuando no lo informa, que es como la plataforma dice «no lo sé» y no «llega hoy».
     */
    static int[] plazoDe(String estimatedTime) {
        if (estimatedTime == null || estimatedTime.isBlank()) {
            return new int[]{0, 0};
        }
        String[] partes = estimatedTime.split("-");
        try {
            int min = Integer.parseInt(partes[0].trim());
            int max = partes.length > 1 ? Integer.parseInt(partes[1].trim()) : min;
            return new int[]{min, max};
        } catch (NumberFormatException e) {
            return new int[]{0, 0};
        }
    }

    /** De la divisa del transportista a céntimos USD, o {@code null} si falta la tasa de cambio. */
    private Integer aCentimosUsd(BigDecimal importe, String divisa, String countryCode) {
        BigDecimal usd = currencyRateService.toUsd(importe, divisa);
        if (usd == null) {
            log.warn("4PX: no se pudo convertir {} {} a USD para {}", importe, divisa, countryCode);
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
    public Map<String, Sondeo> sondeaTarifaRmb(String countryCode, int gramos) {
        if (!isActive()) {
            return Map.of();
        }
        FourPxRequests.EstimatedCost peticion = new FourPxRequests.EstimatedCost(countryCode, Math.max(1, gramos), null,
                null, null, "P", null, canalesContratadosONull());
        Map<String, Sondeo> out = new LinkedHashMap<>();
        try {
            for (JsonNode fila : llama(Metodo.COTIZAR, peticion).data()) {
                String canal = fila.path("logistics_product_code").asText("");
                String importe = fila.path("lump_sum_fee").asText("");
                if (canal.isBlank() || importe.isBlank()) {
                    continue;
                }
                int[] plazo = plazoDe(fila.path("estimated_time").asText(""));
                out.put(canal,
                        new Sondeo(new BigDecimal(importe), fila.path("remarks").asText(""), plazo[0], plazo[1]));
            }
        } catch (RuntimeException e) {
            log.debug("4PX: no se pudo sondear la tarifa de {} a {} g -> {}", countryCode, gramos, e.getMessage());
        }
        return out;
    }

    private List<String> canalesContratadosONull() {
        Set<String> contratados = contractedChannels();
        return contratados.isEmpty() ? null : new ArrayList<>(contratados);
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
    public int pesoFacturable(ParcelSpec parcel, String canal, String countryCode) {
        return chargeableWeightGrams(parcel, canal, countryCode);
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
        ChannelLimit limite = limitsFor(channelCode, countryCode);
        int real = Math.max(1, parcel.weightGrams());
        int facturable = Math.max(real, limite.minBillableGrams());
        if (!limite.aplicaVolumetrico() || !parcel.hasDimensions()) {
            return facturable;
        }
        int volumetrico = (int) Math.round(parcel.volumeCm3() / limite.volumetricDivisor() * 1000.0);
        return Math.max(facturable, volumetrico);
    }

    private ChannelLimit limitsFor(String channelCode, String countryCode) {
        if (channelLimits != null) {
            return channelLimits.resolve(NOMBRE, channelCode, countryCode);
        }
        return new ChannelLimit(channelCode, countryCode, maxParcelWeightGrams, 0, 0, 0, 0, 0, false,
                CarrierChannelLimitService.Origen.GLOBAL);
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
        List<SupplierPurchaseEntity> delPedido = compras.findByOrderId(order.getId());
        if (delPedido.isEmpty()) {
            // Pedidos anteriores a que existieran las compras registradas: su mercancía se gestionó fuera
            // del sistema, y bloquearlos ahora congelaría envíos que ya estaban en marcha.
            return true;
        }
        return delPedido.stream().allMatch(c -> c.getDomesticTracking() != null && !c.getDomesticTracking().isBlank());
    }

    /**
     * Crea TODAS las guías del pedido: una por bulto.
     *
     * <p>Si un bulto falla a mitad se lanza {@link EnvioParcialException} con las guías ya emitidas
     * dentro: están pagadas y tienen que quedar persistidas y a la vista de quien las anule. Perderlas
     * aquí significaría que nadie sabe que existen.
     */
    @Override
    public List<FulfillmentResult> createShipments(Order order) {
        if (!isActive()) {
            throw new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT,
                    "4PX no está operativo (enabled=" + enabled + ", credenciales=" + client.hasCredentials()
                            + "). El pedido queda pendiente en vez de despacharse por otro transportista.");
        }
        // Lo PRIMERO, antes de repartir y antes de llamar a nadie: el pedido lleva transportista y canal,
        // y una declaración incompleta no sale. Son cosas del PEDIDO y no de cada bulto, así que se
        // comprueban aquí: dentro del bucle, el fallo saldría envuelto en un «envío parcial» de cero
        // bultos, que no es lo que ha pasado y confunde a quien lo mire en la bandeja de incidencias.
        canalDelEnvio.exigeCanal(order, NOMBRE);
        requireCompleteCustoms(order);
        String canal = canalDe(order);
        List<ParcelSplitter.Bin> bultos = splitOrder(order);
        // TODOS los bultos se revalidan antes de emitir NINGUNA guía: si el segundo no es admisible y el
        // primero ya se emitió, esa guía está pagada y hay que anularla a mano.
        for (ParcelSplitter.Bin bulto : bultos) {
            canalDelEnvio.exige(order, NOMBRE, bulto);
        }
        if (bultos.size() > 1) {
            log.info("4PX: pedido {} repartido en {} bultos por los límites del canal", order.getOrderNumber(),
                    bultos.size());
        }
        // Lo que se declara de cada bulto: la mercancía NETA de descuento (lo que paga el comprador sin su impuesto), por
        // bulto y por línea, igual que YunExpress. Las unidades del reparto ya son netas (unidadesDe).
        List<ValorDeclaradoDelPedido.Bulto> valores = declaracion.valorDeclarado(order, bultos, null, false);
        List<FulfillmentResult> resultados = new ArrayList<>();
        for (int i = 0; i < bultos.size(); i++) {
            try {
                resultados.add(creaGuiaDeBulto(order, bultos.get(i), i + 1, canal, valores.get(i)));
            } catch (RuntimeException e) {
                log.error("4PX: el bulto {} del pedido {} falló con {} guía(s) ya emitida(s): {}", i + 1,
                        order.getOrderNumber(), resultados.size(), e.getMessage());
                throw new EnvioParcialException(resultados, e);
            }
        }
        return resultados;
    }

    /**
     * Corta el envío si a la declaración le falta cualquiera de los datos obligatorios.
     *
     * <p>PERMANENTE porque reintentarlo no va a hacer aparecer una partida arancelaria: el pedido cae de
     * inmediato en la bandeja del panel en vez de gastar tres intentos en silencio, y el botón de
     * relanzar vuelve a intentarlo cuando el producto esté corregido.
     */
    void requireCompleteCustoms(Order order) {
        List<String> huecos = declaracion.huecosAduaneros(declaracion.lineasDe(order));
        if (huecos.isEmpty()) {
            return;
        }
        throw new FulfillmentFailure(FulfillmentFailure.Kind.PERMANENT,
                "El pedido " + order.getOrderNumber() + " no se puede declarar en aduana porque faltan datos"
                        + " obligatorios del catálogo: " + String.join("; ", huecos)
                        + ". Corrige el producto y relanza el envío.");
    }

    /** El reparto del pedido en bultos, para las pruebas. */
    List<ParcelSplitter.Bin> splitOrderBins(Order order) {
        return splitOrder(order);
    }

    private List<ParcelSplitter.Bin> splitOrder(Order order) {
        ChannelLimit limite = limitsFor(canalDe(order), order.getShippingCountry());
        return ParcelSplitter.split(declaracion.unidadesDe(order),
                new ParcelSplitter.Limits(limite.maxWeightGrams(), maxParcelValueCents, maxParcelUnits)
                        .conDivisor(limite.divisorDeReparto()));
    }

    /**
     * Canal por el que se emite la guía: el que <b>eligió el cliente</b> y quedó anotado en el pedido, y
     * ninguno más. Entre el pedido y el despacho la tarifa cambia, así que recalcular «el más barato»
     * ahora significaría cobrar una forma de envío y usar otra, con otro plazo.
     *
     * <p>Un pedido sin canal NO cae en el {@code product-code} de configuración: no mira qué lleva el
     * pedido. Se corta con un fallo PERMANENTE; {@link CanalDelEnvio} ya lo habría parado antes y este es
     * el cinturón por si alguien llega aquí sin pasar por él.
     */
    private String canalDe(Order order) {
        String elegido = order.getShippingChannelCode();
        if (elegido == null || elegido.isBlank()) {
            throw FulfillmentFailure.canalNoAdmisible(order.getOrderNumber(),
                    "El pedido no anota por qué canal se cobró el envío");
        }
        return elegido.trim();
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
    private FulfillmentResult creaGuiaDeBulto(Order order, ParcelSplitter.Bin bulto, int sequenceNo, String canal,
            ValorDeclaradoDelPedido.Bulto valor) {
        String refNo = order.getOrderNumber() + "-" + sequenceNo;
        int etaMax = zone(order.getShippingCountry()).map(CarrierShippingZoneEntity::getEtaMaxDays).orElse(20);
        JsonNode yaCreado = envioExistente(refNo);
        if (yaCreado != null) {
            log.info("4PX: el bulto {} del pedido {} ya existía con ref {}; se reutiliza en vez de duplicarlo",
                    sequenceNo, order.getOrderNumber(), refNo);
            return resultadoDe(yaCreado.path("consignment_info"), order, bulto, sequenceNo, etaMax, canal,
                    declaracionDelBulto(order, bulto, valor), valor);
        }
        ShipmentDeclaration declarada = declaracionDelBulto(order, bulto, valor);
        FourPxRequests.CreateOrder peticion = cuerpoDelAlta(order, bulto, refNo, canal, valor);
        FourPxResponse respuesta = llama(Metodo.CREAR, peticion);
        if (!respuesta.hasData()) {
            throw new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT,
                    "4PX aceptó el alta del bulto " + sequenceNo + " del pedido " + order.getOrderNumber()
                            + " pero no devolvió ningún número. Hay que consultarlo antes de volver a crearlo.");
        }
        return resultadoDe(respuesta.data(), order, bulto, sequenceNo, etaMax, canal, declarada, valor);
    }

    /**
     * El envío que ya existe con ese {@code ref_no}, o {@code null} si no hay ninguno.
     *
     * <p>Un fallo de la consulta <b>no</b> se traga: si no se puede comprobar si el envío existe, crear a
     * ciegas es justamente lo que duplica la guía. Se propaga como transitorio y se reintenta.
     */
    private JsonNode envioExistente(String refNo) {
        FourPxResponse respuesta = llama(Metodo.CONSULTAR, new FourPxRequests.GetOrder(refNo));
        if (!respuesta.hasData()) {
            return null;
        }
        JsonNode data = respuesta.data();
        return data.isArray() ? data.get(0) : data;
    }

    /** El resultado del puerto a partir de los números que devuelve 4PX, en el alta o en la consulta. */
    private FulfillmentResult resultadoDe(JsonNode numeros, Order order, ParcelSplitter.Bin bulto, int sequenceNo,
            int etaMax, String canal, ShipmentDeclaration declarada, ValorDeclaradoDelPedido.Bulto valor) {
        String suNumero = numeros.path("4px_tracking_no").asText("");
        String guia = numeros.path("ds_consignment_no").asText("");
        if (suNumero.isBlank() && guia.isBlank()) {
            throw new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT, "4PX no devolvió número para el bulto "
                    + sequenceNo + " del pedido " + order.getOrderNumber() + ": " + numeros);
        }
        // El número del proveedor final —el del seguimiento de última milla— PUEDE VENIR VACÍO: lo toman
        // de forma asíncrona. Se enseña el de 4PX, que ya sirve para seguir el envío desde el preaviso, y
        // la consulta posterior lo completa. Sin este respaldo el pedido se quedaría sin número.
        String ultimaMilla = numeros.path("logistics_channel_no").asText("");
        String seguimiento = !ultimaMilla.isBlank() ? ultimaMilla : (!suNumero.isBlank() ? suNumero : guia);
        return new FulfillmentResult(CARRIER_NAME, seguimiento, !guia.isBlank() ? guia : suNumero, etaMax, sequenceNo,
                bulto.spec().weightGrams(), (int) valor.valorCents(), canal, contenidoDe(bulto), declarada);
    }

    /** Qué líneas del pedido —y cuántas unidades de cada una— viajan en este bulto. */
    private static List<ParcelContent> contenidoDe(ParcelSplitter.Bin bulto) {
        Map<Integer, Integer> porLinea = new LinkedHashMap<>();
        for (ParcelSplitter.Unit unidad : bulto.units()) {
            porLinea.merge(unidad.lineIndex(), 1, Integer::sum);
        }
        List<ParcelContent> out = new ArrayList<>();
        porLinea.forEach((linea, cantidad) -> out.add(new ParcelContent(linea, cantidad)));
        return out;
    }

    /**
     * Cuerpo del alta de un bulto.
     *
     * <p>La moneda la decide el <b>destino</b> y no el pedido: EUR dentro de la Unión Europea y USD
     * fuera, y todas las monedas del mensaje coherentes entre sí («货币类型保持一致»). Mandar la moneda del
     * pedido haría que un comprador que paga en pesos declarase en pesos, y eso lo rechazan.
     */
    FourPxRequests.CreateOrder cuerpoDelAlta(Order order, ParcelSplitter.Bin bulto, String refNo, String canal) {
        return cuerpoDelAlta(order, bulto, refNo, canal,
                declaracion.valorDeclarado(order, List.of(bulto), null, false).getFirst());
    }

    /** El alta con el valor declarado del bulto ya repartido ({@link DeclaracionDelPedido#valorDeclarado}). */
    FourPxRequests.CreateOrder cuerpoDelAlta(Order order, ParcelSplitter.Bin bulto, String refNo, String canal,
            ValorDeclaradoDelPedido.Bulto valor) {
        String destino = order.getShippingCountry();
        String moneda = monedaDeclarada(destino);
        CustomsValuation valoracion = customsValuation.valuate(destino,
                Math.max(0, order.getSubtotalCents() - order.getDiscountCents()), order.getTaxCents(),
                declaracion.bultosArancelarios(order, NOMBRE, canal));
        List<FourPxRequests.DeclareProduct> declaradas = lineasDeclaradas(order, bulto, moneda, valor);
        FourPxRequests.Parcel paquete = new FourPxRequests.Parcel(Math.max(1, bulto.spec().weightGrams()),
                bulto.spec().hasDimensions() ? cm(bulto.spec().lengthMm()) : null,
                bulto.spec().hasDimensions() ? cm(bulto.spec().widthMm()) : null,
                bulto.spec().hasDimensions() ? cm(bulto.spec().heightMm()) : null,
                enMoneda((int) valor.valorCents(), moneda), moneda, bulto.spec().withBattery() ? SI : NO, declaradas);
        // El IOSS solo viaja a la UE, en DDP y bajo la franquicia: la misma regla que YunExpress.
        String ioss = YunExpressFulfillmentService.declaraIoss(valoracion) ? iossNumberOrNull() : null;
        return new FourPxRequests.CreateOrder(refNo, BUSINESS_TYPE, dutyTypeDe(destino), CARGO_TYPE_OTROS,
                new FourPxRequests.LogisticsService(canal), ioss, null, null, NO, List.of(paquete), null,
                destinatarioDe(order), new FourPxRequests.ReturnInfo(NO, NO), comoLlegaLaMercancia(order));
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
    String dutyTypeDe(String countryCode) {
        return paisesConDdp().contains(normaliza(countryCode)) ? "F" : "U";
    }

    private Set<String> paisesConDdp() {
        if (ddpCountries == null || ddpCountries.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(ddpCountries.split(",")).map(FourPxFulfillmentService::normaliza).filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }

    /** EUR dentro de la Unión, USD fuera. Es su regla y provoca rechazos si se mezcla. */
    static String monedaDeclarada(String countryCode) {
        return UnionEuropea.contiene(countryCode) ? MONEDA_UE : MONEDA_FUERA_DE_LA_UE;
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
    private List<FourPxRequests.DeclareProduct> lineasDeclaradas(Order order, ParcelSplitter.Bin bulto, String moneda,
            ValorDeclaradoDelPedido.Bulto valor) {
        // Las líneas salen del propio bulto, con su valor neto: antes se tomaban las líneas fusionadas de TODO el pedido
        // y se indexaban con el lineIndex del artículo, que deja de coincidir en cuanto dos artículos comparten línea.
        List<FourPxRequests.DeclareProduct> out = new ArrayList<>();
        for (DeclaracionDelPedido.Linea l : declaracion.lineasDeBulto(order, bulto, valor)) {
            int cantidad = l.cantidad();
            BigDecimal unitario = enMonedaDesde(BigDecimal.valueOf(l.unitario()), l.moneda(), moneda);
            String partida = soloDigitos(l.partida());
            out.add(new FourPxRequests.DeclareProduct(l.nombreLocal(), l.nombreEn(), cantidad, unitario, moneda,
                    unitario, moneda, l.marca(), l.marca(), partida, partida, normaliza(l.origen()),
                    gramos(l.pesoUnitarioKg()), l.urlVenta()));
        }
        return out;
    }

    /** La partida arancelaria solo con dígitos, que es como la exige su validador. */
    static String soloDigitos(String hsCode) {
        if (hsCode == null) {
            return null;
        }
        String limpio = hsCode.replaceAll("\\D", "");
        return limpio.isEmpty() ? null : limpio;
    }

    private static Integer gramos(double kg) {
        return kg > 0 ? (int) Math.round(kg * 1000) : null;
    }

    /** Céntimos USD a la moneda de la declaración. */
    private BigDecimal enMoneda(int centsUsd, String moneda) {
        return enMonedaDesde(BigDecimal.valueOf(centsUsd, 2), MONEDA_FUERA_DE_LA_UE, moneda);
    }

    /**
     * Convierte un importe a la moneda de la declaración pasando por USD, que es la divisa canónica de la
     * plataforma. Si falta la tasa de cambio se devuelve el importe tal cual: es mejor declarar con la
     * cifra del pedido que no declarar nada, y la incoherencia de moneda la denuncia 4PX al validar.
     */
    private BigDecimal enMonedaDesde(BigDecimal importe, String desde, String hasta) {
        if (importe == null) {
            return null;
        }
        String origen = desde == null || desde.isBlank() ? MONEDA_FUERA_DE_LA_UE : desde.toUpperCase(Locale.ROOT);
        if (origen.equals(hasta)) {
            return importe.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal usd = origen.equals(MONEDA_FUERA_DE_LA_UE) ? importe : currencyRateService.toUsd(importe, origen);
        if (usd == null) {
            log.warn("4PX: sin tasa de cambio de {} a USD; se declara el importe sin convertir", origen);
            return importe.setScale(2, RoundingMode.HALF_UP);
        }
        if (MONEDA_FUERA_DE_LA_UE.equals(hasta)) {
            return usd.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal destino = currencyRateService.usdTo(usd, hasta);
        return (destino != null ? destino : usd).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Destinatario a partir del snapshot de dirección del pedido.
     *
     * <p>Ojo con sus nombres: {@code street} es la PRIMERA línea de la dirección y {@code district} la
     * segunda. Leerlos como «calle» y «barrio» —que es lo que parecen— manda la dirección incompleta.
     * Con número de casa, {@code street} lleva «calle número» (la etiqueta se imprime de ahí) y
     * {@code house_number} el número solo.
     */
    private FourPxRequests.Party destinatarioDe(Order order) {
        String[] nombre = YunExpressFulfillmentService.splitName(order.getShippingFullName());
        return new FourPxRequests.Party(nombre[0], nombre[1], null, order.getShippingPhone(), order.getShippingEmail(),
                order.getShippingPostalCode(), normaliza(order.getShippingCountry()), order.getShippingState(),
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
    private FourPxRequests.DeliverType comoLlegaLaMercancia(Order order) {
        List<SupplierPurchaseEntity> conGuia = compras.findByOrderId(order.getId()).stream()
                .filter(c -> c.getDomesticTracking() != null && !c.getDomesticTracking().isBlank())
                .sorted(Comparator.comparing(SupplierPurchaseEntity::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        if (conGuia.isEmpty()) {
            // No debería llegarse aquí: readyToShip() lo impide. Si pasa, se avisa en vez de mandar el
            // bloque a medias, porque el alta se aceptaría igual.
            log.warn("4PX: el pedido {} se está dando de alta sin guía interna de la compra; su almacén no sabrá"
                    + " qué paquete entrante es", order.getOrderNumber());
            return new FourPxRequests.DeliverType(DELIVER_TYPE_MENSAJERIA_AL_ALMACEN, null);
        }
        if (conGuia.size() > 1) {
            log.info("4PX: el pedido {} llega al almacén en {} paquetes del proveedor; se anuncia el primero ({})",
                    order.getOrderNumber(), conGuia.size(), conGuia.getFirst().getDomesticTracking());
        }
        SupplierPurchaseEntity compra = conGuia.getFirst();
        return new FourPxRequests.DeliverType(DELIVER_TYPE_MENSAJERIA_AL_ALMACEN,
                new FourPxRequests.ExpressTo4px(compra.getDomesticCarrier(), compra.getDomesticTracking()));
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
        FourPxResponse respuesta = llama(Metodo.ETIQUETA, new FourPxRequests.GetLabel(refNo, "PDF", SI, SI, SI));
        if (!respuesta.hasData()) {
            throw new IllegalStateException("4PX no devolvió etiqueta para " + refNo + ": " + respuesta.errorDetail());
        }
        return etiquetaDe(respuesta.data());
    }

    /**
     * El enlace de la etiqueta dentro de su respuesta. Prueba los tres de {@code label_url_info} en el
     * orden en que sirven —la fusionada primero— y, si no hay ninguno, acepta un {@code data} que sea
     * directamente la URL, que es lo que devuelve su interfaz de etiquetas por lote.
     */
    static String etiquetaDe(JsonNode data) {
        JsonNode enlaces = data.path("label_url_info");
        for (String campo : new String[]{"logistics_label", "custom_label", "package_label"}) {
            String url = enlaces.path(campo).asText("");
            if (!url.isBlank()) {
                return url;
            }
        }
        String directa = data.isTextual() ? data.asText("") : "";
        return directa.isBlank() ? null : directa;
    }

    /**
     * Anula el envío. 4PX exige motivo, así que no es opcional.
     *
     * <p>Solo se puede antes de que el paquete salga de su almacén; después responde {@code DS000014} y
     * hay que gestionarlo como devolución.
     */
    public boolean cancelShipment(String refNo, String motivo) {
        try {
            llama(Metodo.ANULAR, new FourPxRequests.CancelOrder(refNo, motivo));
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
    public boolean actualizaPeso(String refNo, int gramos) {
        try {
            llama(Metodo.CORREGIR_PESO, new FourPxRequests.UpdateWeight(refNo, Math.max(1, gramos)));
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
    public Optional<EstadoDelEnvio> estadoDe(String refNo) {
        JsonNode envio = envioExistente(refNo);
        if (envio == null) {
            return Optional.empty();
        }
        JsonNode info = envio.path("consignment_info");
        JsonNode pesos = envio.path("parcel_confirm_info");
        return Optional.of(new EstadoDelEnvio(info.path("consignment_status").asText(""),
                info.path("4px_tracking_no").asText(""), info.path("logistics_channel_no").asText(""),
                SI.equalsIgnoreCase(info.path("oda_result_sign").asText("")),
                SI.equalsIgnoreCase(info.path("is_hold_sign").asText("")), info.path("get_no_exmsg").asText(""),
                pesos.path("confirm_parcel_weight").asInt(0)));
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
    public record EstadoDelEnvio(String estado, String suNumero, String numeroDeUltimaMilla, boolean zonaRemota,
            boolean retenido, String errorAlTomarNumero, int pesoVerificadoGramos) {
    }

    /**
     * Los canales que la cuenta tiene <b>realmente abiertos</b>, con su nombre.
     *
     * <p>Es la única fuente fiable del código de canal: su catálogo público es comercial y no dice qué
     * puede usar esta cuenta. Sirve también para el panel de salud del transportista.
     */
    public List<SupportedCountry> logisticsProducts() {
        FourPxResponse respuesta = llama(Metodo.CANALES,
                new FourPxRequests.LogisticsProducts(TRANSPORT_MODE_LIANYOUTONG));
        List<SupportedCountry> out = new ArrayList<>();
        for (JsonNode canal : respuesta.data()) {
            out.add(new SupportedCountry(canal.path("logistics_product_code").asText(""),
                    canal.path("logistics_product_name_en").asText("")));
        }
        return out;
    }

    // ── Seguimiento ──────────────────────────────────────────────────────────────────────────────

    /**
     * Seguimiento del envío. <b>Por sondeo</b>, porque 4PX no empuja hitos: lo que parece un webhook en su
     * documentación va en el sentido contrario.
     *
     * <p><b>Cuando no se sabe nada, se dice que no se sabe</b> ({@link TrackingSnapshot#sinRespuesta()}): un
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
        if (!isActive() || frenada(trackingNumber)) {
            return TrackingSnapshot.sinRespuesta();
        }
        return consulta(trackingNumber, countryCode);
    }

    /** Lo mismo sin el freno de 30 minutos, para el botón del panel: un administrador no espera. */
    @Override
    public TrackingSnapshot trackSinFreno(String trackingNumber, Instant forwardedAt, String countryCode) {
        if (!isActive()) {
            return TrackingSnapshot.sinRespuesta();
        }
        return consulta(trackingNumber, countryCode);
    }

    private TrackingSnapshot consulta(String trackingNumber, String countryCode) {
        JsonNode hitos;
        try {
            hitos = llama(Metodo.SEGUIMIENTO, new FourPxRequests.GetTracking(trackingNumber)).data()
                    .path("trackingList");
        } catch (RuntimeException e) {
            return sinDatosPor(trackingNumber, e);
        }
        return aSnapshot(hitos, countryCode);
    }

    /**
     * Qué se hace con un fallo del seguimiento. «Sin trayectoria todavía» es lo normal en un envío recién
     * creado y va a {@code debug}; el límite de ritmo aparta la guía una hora; cualquier otra cosa es un
     * aviso, porque a {@code debug} el seguimiento de una guía rota se quedaba congelado sin que nadie lo
     * viera.
     */
    private TrackingSnapshot sinDatosPor(String trackingNumber, RuntimeException e) {
        String mensaje = e.getMessage();
        if (FourPxErrorCode.SIN_TRAYECTORIA.aparecenEn(mensaje)) {
            log.debug("4PX: la guía {} aún no tiene trayectoria", trackingNumber);
        } else if (FourPxErrorCode.DEMASIADAS_LLAMADAS.aparecenEn(mensaje)) {
            frenadasPorLimite.put(trackingNumber, Instant.now().plus(ESPERA_TRAS_LIMITE_DE_RITMO));
            log.warn("4PX: límite de ritmo en el seguimiento de {}; se deja esa guía una hora", trackingNumber);
        } else {
            log.warn("4PX: sin trazabilidad para {} -> {}", trackingNumber, mensaje);
        }
        return TrackingSnapshot.sinRespuesta();
    }

    /** ¿Hay que saltarse esta guía ahora? Por un {@code DS000006} reciente o por el freno normal. */
    private boolean frenada(String trackingNumber) {
        Instant hasta = trackingNumber == null ? null : frenadasPorLimite.get(trackingNumber);
        if (hasta != null) {
            if (Instant.now().isBefore(hasta)) {
                return true;
            }
            frenadasPorLimite.remove(trackingNumber);
        }
        return sondeadoHaceNada(trackingNumber);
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
    public Optional<String> numeroDeSeguimientoDefinitivo(String refNo, boolean sinFreno) {
        if (!isActive() || refNo == null || refNo.isBlank()) {
            return Optional.empty();
        }
        Instant ahora = Instant.now();
        Instant anterior = ultimaConsultaDeNumero.get(refNo);
        if (!sinFreno && trackMinIntervalMinutes > 0 && anterior != null
                && anterior.isAfter(ahora.minus(Duration.ofMinutes(trackMinIntervalMinutes)))) {
            return Optional.empty();
        }
        if (ultimaConsultaDeNumero.size() >= MAX_GUIAS_RECORDADAS) {
            ultimaConsultaDeNumero.clear();
        }
        ultimaConsultaDeNumero.put(refNo, ahora);
        try {
            return estadoDe(refNo).map(EstadoDelEnvio::numeroDeUltimaMilla).filter(n -> !n.isBlank());
        } catch (RuntimeException e) {
            log.warn("4PX: no se pudo completar el número de última milla de {} -> {}", refNo, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> etiquetaDelEnvio(String refNo) {
        return isActive() ? Optional.ofNullable(labelFor(refNo)) : Optional.empty();
    }

    @Override
    public boolean anulaElEnvio(String refNo, String motivo) {
        return isActive() && cancelShipment(refNo, motivo);
    }

    /**
     * ¿Se ha preguntado por esta guía hace demasiado poco?
     *
     * <p>Anota el momento cuando contesta que no, así que llamarlo <b>consume</b> el turno: es a
     * propósito, porque el que pregunta es quien va a llamar. Un intervalo de cero o negativo desactiva
     * el freno, que es lo que hace falta para poder probar el sondeo sin esperar media hora.
     */
    private boolean sondeadoHaceNada(String trackingNumber) {
        if (trackMinIntervalMinutes <= 0 || trackingNumber == null || trackingNumber.isBlank()) {
            return false;
        }
        Instant ahora = Instant.now();
        Instant limite = ahora.minus(Duration.ofMinutes(trackMinIntervalMinutes));
        Instant anterior = ultimoSondeo.get(trackingNumber);
        if (anterior != null && anterior.isAfter(limite)) {
            return true;
        }
        if (ultimoSondeo.size() >= MAX_GUIAS_RECORDADAS) {
            // Las guías entregadas dejan de sondearse y su entrada se queda ahí. Se limpian las que ya
            // están fuera de la ventana: son exactamente las que no frenan nada.
            ultimoSondeo.entrySet().removeIf(e -> e.getValue().isBefore(limite));
        }
        ultimoSondeo.put(trackingNumber, ahora);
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
        List<TrackingStep> pasos = new ArrayList<>();
        List<TrackingIncident> incidencias = new ArrayList<>();
        for (JsonNode hito : trackingList) {
            String codigo = hito.path("businessLinkCode").asText("");
            Instant cuando = momentoDe(hito);
            if (FourPxCustomsIssue.esIncidencia(codigo)) {
                log.warn("4PX: incidencia de aduana {} — {}", codigo, FourPxCustomsIssue.explica(codigo));
                FourPxCustomsIssue conocida = FourPxCustomsIssue.of(codigo);
                incidencias.add(new TrackingIncident(codigo, FourPxCustomsIssue.explica(codigo),
                        conocida != null && conocida.culpaNuestra(), hito.path("trackingContent").asText(""), cuando));
                continue;
            }
            FourPxTrackSegment tramo = FourPxTrackSegment.from(codigo);
            if (tramo == null && !codigo.isBlank() && codigosDesconocidosAvisados.add(codigo)) {
                log.warn("4PX: código de trayectoria '{}' con una forma que no reconocemos — se guarda el hito y no"
                        + " se mueve el estado", codigo);
            }
            String texto = hito.path("trackingContent").asText("");
            if (texto.isBlank()) {
                texto = tramo != null ? tramo.descripcion() : codigo;
            }
            if (tramo == FourPxTrackSegment.DEVOLUCION) {
                incidencias.add(new TrackingIncident(codigo,
                        "4PX devuelve el paquete al origen. No se reembolsa"
                                + " solo: hay que decidir con el comprador si se reenvía o se devuelve el dinero.",
                        false, hito.path("trackingContent").asText(""), cuando));
            }
            OrderStatus estado = tramo != null ? tramo.status() : OrderStatus.FORWARDED;
            pasos.add(new TrackingStep(estado, texto, ubicacionDe(hito, countryCode), cuando,
                    tramo != null ? tramo.phase() : null, codigo));
        }
        pasos.sort(Comparator.comparing(TrackingStep::occurredAt));
        return new TrackingSnapshot(estadoActual(pasos), pasos, false, faseActual(pasos, incidencias),
                List.copyOf(incidencias));
    }

    /** El estado del último hito que SABEMOS leer; los de forma desconocida no cuentan. */
    private static OrderStatus estadoActual(List<TrackingStep> pasos) {
        for (int i = pasos.size() - 1; i >= 0; i--) {
            if (pasos.get(i).phase() != null) {
                return pasos.get(i).status();
            }
        }
        return OrderStatus.FORWARDED;
    }

    /**
     * La fase del último hito o incidencia por fecha; los hitos sin fase no la mueven. A igualdad de
     * instante gana el hito: una devolución trae su propia incidencia con la misma hora y la fase que vale
     * es {@code DEVUELTO}.
     */
    private static ShipmentPhase faseActual(List<TrackingStep> pasos, List<TrackingIncident> incidencias) {
        ShipmentPhase fase = null;
        Instant desde = Instant.MIN;
        for (TrackingIncident incidencia : incidencias) {
            if (!incidencia.occurredAt().isBefore(desde)) {
                fase = ShipmentPhase.INCIDENCIA;
                desde = incidencia.occurredAt();
            }
        }
        for (TrackingStep paso : pasos) {
            if (paso.phase() != null && !paso.occurredAt().isBefore(desde)) {
                fase = paso.phase();
                desde = paso.occurredAt();
            }
        }
        return fase;
    }

    private static String ubicacionDe(JsonNode hito, String countryCode) {
        for (String campo : new String[]{"occurLocation", "city", "country"}) {
            String valor = hito.path(campo).asText("");
            if (!valor.isBlank()) {
                return valor;
            }
        }
        return countryCode != null ? countryCode : "";
    }

    /** Formato de fecha de sus hitos, que llega SIN huso: el huso va en su propio campo. */
    private static final DateTimeFormatter FECHA_DEL_HITO = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * Momento del hito, combinando {@code occurDatetime} con {@code timeZone}.
     *
     * <p><b>Son dos campos y hay que usar los dos.</b> La fecha llega como hora local del punto de
     * escaneo («2015-06-30 11:25:52») y el huso va aparte («UTC-05:00»). Tomar la fecha por UTC desplaza
     * cada hito hasta medio día y, con escaneos en husos distintos, <b>reordena la línea temporal</b>:
     * el pedido pasaría a «entregado» antes de «en reparto». Sin huso se asume UTC, que es lo único
     * razonable, y se deja constancia.
     */
    static Instant momentoDe(JsonNode hito) {
        String fecha = hito.path("occurDatetime").asText("");
        if (fecha.isBlank()) {
            return Instant.now();
        }
        try {
            LocalDateTime local = LocalDateTime.parse(fecha.trim(), FECHA_DEL_HITO);
            return local.toInstant(husoDe(hito.path("timeZone").asText("")));
        } catch (DateTimeParseException e) {
            log.debug("4PX: fecha de trazabilidad no parseable '{}'", fecha);
            return Instant.now();
        }
    }

    /** El huso del hito: su campo viene como {@code UTC-05:00}, y vacío significa UTC. */
    static ZoneOffset husoDe(String timeZone) {
        if (timeZone == null || timeZone.isBlank()) {
            return ZoneOffset.UTC;
        }
        String texto = timeZone.trim().toUpperCase(Locale.ROOT).replace("UTC", "").replace("GMT", "");
        if (texto.isBlank()) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneOffset.of(texto);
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
        return paisesConDdp().contains(normaliza(countryCode)) ? TaxMode.DDP : TaxMode.DDU;
    }

    /** Número IOSS del comercio, si lo hay. Hoy no hay propio: es la negociación que sigue abierta. */
    @Value("${nexadrop.fourpx.ioss-number:}")
    private String iossNumber;

    private String iossNumberOrNull() {
        return iossNumber != null && !iossNumber.isBlank() ? iossNumber.trim() : null;
    }

    private ShipmentDeclaration declaracionDelBulto(Order order, ParcelSplitter.Bin bulto,
            ValorDeclaradoDelPedido.Bulto valor) {
        String moneda = monedaDeclarada(order.getShippingCountry());
        List<DeclaredLine> lineas = new ArrayList<>();
        for (DeclaracionDelPedido.Linea l : declaracion.lineasDeBulto(order, bulto, valor)) {
            int cantidad = l.cantidad();
            // Marca y origen SÍ se archivan aquí, al contrario que con YunExpress: a 4PX se le transmiten
            // de verdad, y esta copia es «lo que se transmitió». Material y uso van a nulo por lo mismo:
            // en este canal no se mandan.
            lineas.add(new DeclaredLine(l.nombreEn(), l.nombreLocal(), soloDigitos(l.partida()), l.marca(),
                    normaliza(l.origen()), cantidad,
                    enMonedaDesde(BigDecimal.valueOf(l.unitario()), l.moneda(), moneda), moneda,
                    BigDecimal.valueOf(l.pesoUnitarioKg()), null, null, l.sku(), l.urlVenta(), null, null, null));
        }
        FourPxRequests.Party a = destinatarioDe(order);
        DeclaredReceiver destinatario = new DeclaredReceiver(a.firstName(), a.lastName(), a.country(), a.state(),
                a.city(), lineasDeDireccion(a), a.postCode(), a.phone(), a.email());
        return new ShipmentDeclaration(destinatario, lineas);
    }

    /** Las líneas de dirección en el orden en que se mandaron: {@code street} primero, {@code district} después. */
    private static List<String> lineasDeDireccion(FourPxRequests.Party a) {
        List<String> lineas = new ArrayList<>();
        if (a.street() != null && !a.street().isBlank()) {
            lineas.add(a.street().trim());
        }
        if (a.district() != null && !a.district().isBlank()) {
            lineas.add(a.district().trim());
        }
        return lineas;
    }

    /** Milímetros a centímetros con dos decimales, que es la unidad y la precisión que pide su API. */
    private static BigDecimal cm(int milimetros) {
        return BigDecimal.valueOf(milimetros).divide(BigDecimal.valueOf(10), 2, RoundingMode.HALF_UP);
    }

    private static String normaliza(String valor) {
        return valor == null ? "" : valor.trim().toUpperCase(Locale.ROOT);
    }
}
