package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierChannelLimitEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierChannelLimitRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * ¿Cuánto admite por bulto el canal del transportista para ESE destino?
 *
 * <p>Hasta ahora el peso máximo por bulto era un escalar global
 * ({@code nexadrop.yunexpress.max-parcel-weight-grams}) y el divisor del peso volumétrico otro
 * ({@code volumetric-divisor}). Los dos son falsos. La cotización oficial publica el tope
 * <b>por canal y por país</b> (sección 六、重量要求 de cada hoja): la línea de ropa {@code FZZXR} lleva
 * 30 kg a España pero 15 kg a Dinamarca, 10 kg a Japón y 5 kg a Noruega; la de carga general
 * {@code THPHR} baja a 2 kg en una docena de destinos. Y el volumétrico ni siquiera se aplica en todas:
 * la de ropa factura siempre el peso real («所有国家：包裹实际重量不计材积») mientras que la de carga
 * general divide entre <b>8000</b>, no entre los 6000 del aéreo estándar.
 *
 * <p>Cotizar y repartir con un único número tiene precio en las dos direcciones: si el escalar es más
 * alto que el tope real, el transportista rechaza la guía —con el pedido ya cobrado— o repesa en almacén
 * y factura la diferencia contra el margen; si es más bajo, se parten pedidos que cabían y cada bulto de
 * más es una guía de más que se paga entera.
 *
 * <p><b>Orden de resolución</b>, de lo más específico a lo más general:
 * <ol>
 *   <li>fila exacta {@code (canal, país)} — la excepción publicada para ese destino;</li>
 *   <li>fila {@code (canal, *)} — el valor por defecto del canal;</li>
 *   <li><b>configuración global</b> — el escalar de siempre.</li>
 * </ol>
 *
 * <p>Ese tercer escalón se conserva a propósito y no es deuda: el entorno de pruebas cotiza por el canal
 * {@code BPA}, que no existe en producción y por tanto no está sembrado. Sin él, el sandbox dejaría de
 * partir pedidos y sus guías —que no admiten más de 2 kg— empezarían a rechazarse.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CarrierChannelLimitService {

    /** País comodín: el valor por defecto del canal, el que se usa si el destino no es una excepción. */
    public static final String ANY_COUNTRY = "*";

    private final CarrierChannelLimitRepository repository;
    private final CarrierShippingZoneRepository zones;

    /** Divisor con que se reparte en bultos, igual para todas las líneas: el de las de carga general, el más estricto. */
    @Value("${nexadrop.envio.divisor-volumetrico-por-bulto:8000}")
    private int splitDivisor = 8000;

    /**
     * Peso máximo por bulto de la configuración, usado solo cuando el canal no está en la tabla.
     * Ver el javadoc de la clase: es lo que mantiene vivo el reparto en el sandbox.
     */
    @Value("${nexadrop.yunexpress.max-parcel-weight-grams:0}")
    private int maxParcelWeightGramsGlobal;

    /** Divisor volumétrico de la configuración, mismo papel de último recurso. */
    @Value("${nexadrop.yunexpress.volumetric-divisor:6000}")
    private int volumetricDivisorGlobal;

    /**
     * De dónde salió el límite que se ha resuelto. No es adorno: saber si un pedido se partió por la
     * excepción del país, por el valor del canal o por el escalar de reserva es la diferencia entre
     * poder explicar una factura del transportista y no poder.
     */
    public enum LimitSource {
        /** Fila exacta {@code (canal, país)}: la excepción publicada para ese destino. */
        EXACT,
        /** Fila {@code (canal, *)}: el valor por defecto del canal. */
        CHANNEL,
        /** Configuración global: el canal no está en la tabla (caso del {@code BPA} del sandbox). */
        GLOBAL
    }

    /**
     * Los límites ya resueltos para un envío concreto.
     *
     * @param maxWeightGrams     peso máximo por bulto; 0 = sin límite conocido, no se reparte por peso
     * @param volumetricDivisor  divisor del peso volumétrico; <b>0 = el canal no lo aplica</b>
     * @param minBillableGrams   peso mínimo que factura el canal; 0 = sin mínimo
     * @param singleParcelOnly   un bulto por envío: cada bulto va con su propia guía
     * @param origen             de cuál de los tres escalones salió (ver {@link Origen})
     */
    public record ChannelLimit(String channelCode, String countryCode, int maxWeightGrams, int volumetricDivisor,
            int minBillableGrams, int maxLengthMm, int maxWidthMm, int maxHeightMm, boolean singleParcelOnly,
            LimitSource source) {

        /**
         * ¿Este canal factura por peso volumétrico? Un divisor 0 significa que NO, no que se use el
         * valor por defecto: cobrarle al cliente un volumétrico que el transportista no aplica es
         * encarecer el envío por un dato que dice justo lo contrario.
         */
        public boolean appliesVolumetric() {
            return volumetricDivisor > 0;
        }

        /** Los límites con que se reparte un pedido por este canal: su peso máximo y el volumen que admite el destino. */
        public ParcelSplitter.Limits splitLimits(VolumeCap volume, int maxValueCents, int maxUnits) {
            return new ParcelSplitter.Limits(maxWeightGrams, maxValueCents, maxUnits).withVolume(volume.divisor(),
                    volume.maxBillableGrams());
        }
    }

    /**
     * Límite de bulto del canal en ese destino, resuelto con la prioridad descrita en la clase.
     *
     * <p>Con el canal vacío ni se consulta la tabla: hay puntos del flujo —la cotización, antes de que
     * el transportista recomiende nada— donde todavía no se sabe por dónde va a ir el envío.
     */
    @Transactional(readOnly = true)
    public ChannelLimit resolve(String carrier, String channelCode, String countryCode) {
        String requestedCarrier = normalize(carrier);
        String channel = normalize(channelCode);
        String country = normalize(countryCode);
        if (channel.isEmpty()) {
            // Sin canal no hay fila que buscar, y entonces el transportista tampoco pinta nada: se cae a
            // la configuración global. Es el caso de quien pregunta antes del checkout.
            return global(channel, country);
        }
        if (!country.isEmpty()) {
            Optional<CarrierChannelLimitEntity> exact = isActiveEntry(requestedCarrier, channel, country);
            if (exact.isPresent()) {
                return from(exact.get(), LimitSource.EXACT);
            }
        }
        Optional<CarrierChannelLimitEntity> byDefault = isActiveEntry(requestedCarrier, channel, ANY_COUNTRY);
        if (byDefault.isPresent()) {
            return from(byDefault.get(), LimitSource.CHANNEL);
        }
        // Ni excepción ni valor por defecto: el canal no está sembrado. Es el caso del sandbox.
        log.debug("Sin límites sembrados para el canal {} de {} ({}): se usa la configuración global", channel,
                requestedCarrier, country);
        return global(channel, country);
    }

    /**
     * Cuánto puede abultar un bulto a ese destino al REPARTIR el pedido. No depende de la línea a propósito: la cotización
     * reparte antes de saber cuál se elegirá, y si el arancel o la guía contaran con otra medida se cobrarían dos envíos
     * y saldría uno (30-dic-2026).
     *
     * @param divisor          divisor del peso volumétrico (mm³ por gramo); 0 = el volumen no limita
     * @param maxBillableGrams hasta qué peso facturable hay tarifa en ese destino
     */
    public record VolumeCap(int divisor, int maxBillableGrams) {
    }

    /** El tope de volumen por bulto del destino; sin cobertura guardada, el del peso real. */
    @Transactional(readOnly = true)
    public VolumeCap volumeCap(String countryCode) {
        String country = normalize(countryCode);
        Integer billable = country.isEmpty() ? null : zones.smallestMaxBillableGrams(country);
        return new VolumeCap(splitDivisor, billable == null ? 0 : billable);
    }

    /** La fila, si existe y está activa. Desactivarla es volver al escalón siguiente sin perder el dato. */
    private Optional<CarrierChannelLimitEntity> isActiveEntry(String carrier, String channel, String country) {
        return repository
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(carrier, channel, country)
                .filter(CarrierChannelLimitEntity::isActive);
    }

    private static ChannelLimit from(CarrierChannelLimitEntity e, LimitSource source) {
        return new ChannelLimit(e.getChannelCode(), e.getCountryCode(), Math.max(0, e.getMaxWeightGrams()),
                Math.max(0, e.getVolumetricDivisor()), Math.max(0, e.getMinBillableGrams()),
                Math.max(0, e.getMaxLengthMm()), Math.max(0, e.getMaxWidthMm()), Math.max(0, e.getMaxHeightMm()),
                e.isSingleParcelOnly(), source);
    }

    /**
     * El comportamiento anterior a esta tabla: el escalar de configuración. Sin medidas máximas y sin
     * mínimo facturable, porque de esos dos no había dato ninguno y no se inventa.
     */
    private ChannelLimit global(String channel, String country) {
        return new ChannelLimit(channel, country, Math.max(0, maxParcelWeightGramsGlobal),
                Math.max(0, volumetricDivisorGlobal), 0, 0, 0, 0, false, LimitSource.GLOBAL);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    /* ============ Admin ============ */

    /** Todos los límites configurados, ordenados por canal y país (lo que pinta el panel). */
    @Transactional(readOnly = true)
    public List<CarrierChannelLimitEntity> listAll() {
        return repository.findAllByOrderByCarrierAscChannelCodeAscCountryCodeAsc();
    }

    /**
     * Alta o edición del límite de un (canal, país).
     *
     * <p><b>Todos los campos NOT NULL se rellenan aquí aunque el formulario no los mande.</b> No es
     * defensivo por gusto: el ORM nombra todas las columnas en el INSERT, así que el valor por defecto
     * de la BASE nunca llega a aplicarse y una fila nueva viajaría con nulos. Es literalmente el fallo
     * que costó una certificación en {@code CustomsValuationService.upsert} —409 al dar de alta un país,
     * mientras que editar uno existente funcionaba— y no hay motivo para repetirlo.
     */
    @Transactional
    public CarrierChannelLimitEntity upsert(CarrierChannelLimitEntity input) {
        String requestedCarrier = normalize(input.getCarrier());
        String channel = normalize(input.getChannelCode());
        String country = normalize(input.getCountryCode());
        CarrierChannelLimitEntity e = repository
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(requestedCarrier, channel,
                        country)
                .orElseGet(CarrierChannelLimitEntity::new);
        e.setCarrier(requestedCarrier);
        e.setChannelCode(channel);
        e.setCountryCode(country);
        // Negativos a cero: un tope negativo no significa nada y «0 = sin límite» ya es el neutro.
        e.setMaxWeightGrams(Math.max(0, input.getMaxWeightGrams()));
        e.setVolumetricDivisor(Math.max(0, input.getVolumetricDivisor()));
        e.setMinBillableGrams(Math.max(0, input.getMinBillableGrams()));
        e.setMaxLengthMm(Math.max(0, input.getMaxLengthMm()));
        e.setMaxWidthMm(Math.max(0, input.getMaxWidthMm()));
        e.setMaxHeightMm(Math.max(0, input.getMaxHeightMm()));
        e.setSingleParcelOnly(input.isSingleParcelOnly());
        e.setNotes(input.getNotes());
        e.setActive(input.isActive());
        return repository.save(e);
    }

    /**
     * Baja del límite de un (canal, país). Devuelve {@code true} si había algo que borrar.
     *
     * <p>Borrar la excepción de un país NO deja al canal sin tope: la resolución cae a la fila comodín
     * del canal, que es justo lo que se quiere cuando el transportista retira una excepción.
     */
    @Transactional
    public boolean delete(String carrier, String channelCode, String countryCode) {
        Optional<CarrierChannelLimitEntity> found = repository
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(normalize(carrier),
                        normalize(channelCode), normalize(countryCode));
        found.ifPresent(repository::delete);
        return found.isPresent();
    }
}
