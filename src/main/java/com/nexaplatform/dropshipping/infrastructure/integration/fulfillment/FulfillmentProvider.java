package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import com.nexaplatform.dropshipping.domain.enums.TaxMode;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Puerto del proveedor de fulfillment/logística (cobertura, cotización, crear envío, tracking).
 *
 * <p>Abstrae al transportista para poder conmutar de proveedor sin tocar los consumidores
 * ({@code FulfillmentService}, {@code OrderUseCaseImpl}, {@code ShippingQuoteService},
 * {@code ShippingQuoteController}). La implementación activa hoy es {@link YunExpressFulfillmentService}
 * (única del tipo).
 */
public interface FulfillmentProvider {

    /** Destino soportado: ISO-2 + nombre (para el banner de cobertura). */
    record SupportedCountry(String countryCode, String countryName) {
    }

    /**
     * Resultado de crear el envío de UN bulto: transportista, nº de seguimiento, referencia (guía) y ETA
     * máx en días. {@code sequenceNo} indica qué bulto del pedido es (1..N) y {@code weightGrams} /
     * {@code declaredValueCents} lo que finalmente viajó en él, que es lo que se enseña al cliente.
     */
    /**
     * Unidades de una línea del pedido que van dentro de un bulto.
     *
     * <p>Una misma línea puede repartirse entre bultos cuando el peso no cabe en una sola guía, así que
     * no basta con saber qué líneas van: hace falta cuántas de cada una.
     */
    record ParcelContent(int lineIndex, int quantity) {
    }

    /**
     * Destinatario tal como se transmitió al transportista, con el nombre ya partido en dos campos —que
     * es como lo pide la API— y las líneas de dirección en el mismo orden en que se mandaron.
     *
     * <p>Se archiva por separado del pedido a propósito: la dirección del pedido puede corregirse
     * después, y entonces ya no diría a dónde se mandó realmente el paquete.
     */
    record DeclaredReceiver(String firstName, String lastName, String countryCode, String province, String city,
            List<String> addressLines, String postalCode, String phone, String email) {
    }

    /**
     * Una línea de la declaración aduanera tal como se transmitió: qué es (en inglés y en chino), bajo
     * qué partida arancelaria, de qué marca, de dónde viene, cuánto y por cuánto.
     *
     * <p>{@code brand} y {@code originCountry} existen porque <b>4PX los exige</b> —la marca en los dos
     * sentidos, y {@code none} si no hay— y YunExpress no. El origen, además, ya se calculaba antes para
     * agrupar las líneas de declaración y se tiraba sin transmitirlo: ahora viaja. Un transportista que
     * no los pida simplemente no los manda, pero quedan archivados en la copia de lo declarado, que es
     * lo que hay que poder mirar si la aduana retiene el paquete.
     */
    record DeclaredLine(String nameEn, String nameLocal, String hsCode, String brand, String originCountry,
            int quantity, BigDecimal unitPrice, String currency, BigDecimal unitWeightKg, String material,
            String purpose, String sku, String salesUrl, String mpid, String nspid, String spid) {
    }

    /**
     * Lo que se le declaró al transportista para UN bulto: a quién iba y qué llevaba.
     *
     * <p>Es una copia de lo transmitido, no una consulta al pedido: si aduana rechaza el envío, lo que
     * hay que poder comprobar es lo que salió de aquí ese día.
     */
    record ShipmentDeclaration(DeclaredReceiver receiver, List<DeclaredLine> lines) {
    }

    record FulfillmentResult(String carrier, String trackingNumber, String fulfillmentRef, int etaMaxDays,
            int sequenceNo, int weightGrams, int declaredValueCents, String productCode, List<ParcelContent> contents,
            ShipmentDeclaration declaration) {

        /** Bulto único de un pedido que no hizo falta repartir. */
        public FulfillmentResult(String carrier, String trackingNumber, String fulfillmentRef, int etaMaxDays) {
            this(carrier, trackingNumber, fulfillmentRef, etaMaxDays, 1, 0, 0, null, List.of(), null);
        }

        /** Bulto del que no se conoce el reparto: el seguimiento no podrá enseñar su contenido. */
        public FulfillmentResult(String carrier, String trackingNumber, String fulfillmentRef, int etaMaxDays,
                int sequenceNo, int weightGrams, int declaredValueCents, String productCode) {
            this(carrier, trackingNumber, fulfillmentRef, etaMaxDays, sequenceNo, weightGrams, declaredValueCents,
                    productCode, List.of(), null);
        }
    }

    /**
     * Un paso de la línea temporal de tracking.
     *
     * @param phase fase del envío que declara el hito, o {@code null} si el transportista no lo clasifica
     * @param code código del hito en el transportista, para guardar el que no conocemos
     */
    record TrackingStep(OrderStatus status, String description, String location, Instant occurredAt,
            ShipmentPhase phase, String code) {

        public TrackingStep(OrderStatus status, String description, String location, Instant occurredAt) {
            this(status, description, location, occurredAt, null, null);
        }
    }

    /**
     * Un problema del envío que sale del seguimiento y que tiene que ver un administrador.
     *
     * @param ourFault si el defecto es de nuestros datos (marca ajena, partida incompleta…) y no del viaje
     */
    record TrackingIncident(String code, String cause, boolean ourFault, String carrierText, Instant occurredAt) {
    }

    /**
     * Instantánea de tracking: estado actual del envío + pasos ocurridos hasta ahora.
     *
     * <p><b>{@code sinDatos} no es un estado, es la ausencia de respuesta.</b> Un freno de ritmo, un
     * transportista apagado, un error de red o un «sin trayectoria» no dicen que el paquete esté en
     * {@code FORWARDED}: dicen que no se ha podido saber. Antes se devolvía FORWARDED y el sondeo lo
     * escribía en el bulto, que retrocedía —y con él el aviso de entrega podía repetirse—. Quien reciba una
     * instantánea sin datos NO toca nada.
     *
     * @param phase fase del bulto según el último hito (o la última incidencia), {@code null} si no se sabe
     */
    record TrackingSnapshot(OrderStatus currentStatus, List<TrackingStep> steps, boolean sinDatos, ShipmentPhase phase,
            List<TrackingIncident> incidents) {

        /** Instantánea con datos y sin fase ni incidencias (lo que devolvían los transportistas antes). */
        public TrackingSnapshot(OrderStatus currentStatus, List<TrackingStep> steps) {
            this(currentStatus, steps, false, null, List.of());
        }

        /** «No sé nada»: el sondeo no toca el bulto. */
        public static TrackingSnapshot sinRespuesta() {
            return new TrackingSnapshot(OrderStatus.FORWARDED, List.of(), true, null, List.of());
        }
    }

    /**
     * Bulto a cotizar. Es lo que el transportista necesita para tarificar: peso real, dimensiones del
     * paquete —de las que sale el peso VOLUMÉTRICO— y si lleva batería, que en YunExpress es el
     * {@code PackageType} (0 = 普货 carga general, 1 = 带电 con batería) y cambia de canal y de tarifa.
     *
     * <p>Las dimensiones van en milímetros para no perder precisión con las medidas de catálogo; el
     * proveedor las convierte a la unidad de su API (YunExpress las quiere en cm enteros).
     */
    record ParcelSpec(int weightGrams, int lengthMm, int widthMm, int heightMm, boolean withBattery) {

        /** Bulto del que solo se conoce el peso (sin dimensiones ni batería declarada). */
        public static ParcelSpec ofWeight(int weightGrams) {
            return new ParcelSpec(weightGrams, 0, 0, 0, false);
        }

        /** ¿Tenemos las tres medidas para calcular volumen? */
        public boolean hasDimensions() {
            return lengthMm > 0 && widthMm > 0 && heightMm > 0;
        }

        /** Volumen del bulto en cm³ (0 si falta alguna medida). */
        public double volumeCm3() {
            return hasDimensions() ? (lengthMm / 10.0) * (widthMm / 10.0) * (heightMm / 10.0) : 0.0;
        }
    }

    /**
     * Cómo se llama este transportista dentro de la plataforma: {@code YUNEXPRESS}.
     *
     * <p>Hace falta desde que hay más de uno (18-ago-2026). Es lo que se guarda en el pedido al cobrar y
     * lo que decide, al despachar, a quién se le pide la guía: los códigos de línea de dos
     * transportistas no se parecen en nada y no se pueden distinguir mirándolos.
     *
     * <p>Tiene valor por defecto para no obligar a tocar las implementaciones antiguas, pero quien tenga
     * que aparecer en un pedido debe devolver el suyo.
     */
    default String nombre() {
        return "DESCONOCIDO";
    }

    /**
     * ¿Sabe emitir un pedido DIVIDIDO, con una línea distinta por clase de bultos (general y con batería)?
     * Solo entonces el enrutador le ofrece al comprador la combinación de dos de sus líneas: ofrecerla a quien
     * emite con un solo canal por pedido sería cobrar por una línea y enviar por otra.
     */
    default boolean admiteEnvioDividido() {
        return false;
    }

    /**
     * Lo que hace falta saber de un canal para poder ofrecerlo sin volver a preguntar: cuánto cobra en
     * RMB, cómo se llama y cuánto tarda.
     */
    record Sondeo(BigDecimal importeRmb, String nombre, int diasMin, int diasMax) {
    }

    /** ¿El proveedor envía a este país? */
    boolean isSupported(String countryCode);

    /** Países cubiertos (habilitados), ordenados por nombre. */
    List<SupportedCountry> supportedCountries();

    /** Cotiza el envío de un bulto a un destino; {@link ShippingQuote#unsupported} si no cubre. */
    ShippingQuote quote(String countryCode, ParcelSpec parcel);

    /** Lo que ese canal FACTURA por el bulto, en gramos: el peso real o el volumétrico, según su contrato. */
    default int pesoFacturable(ParcelSpec parcel, String canal, String countryCode) {
        return parcel.weightGrams();
    }

    /**
     * Cotización solo por peso, sin dimensiones ni batería. Se factura por el peso real, así que el
     * importe puede quedarse corto frente al repeso del transportista en un bulto voluminoso: usar la
     * sobrecarga con {@link ParcelSpec} siempre que se conozcan las medidas.
     */
    default ShippingQuote quote(String countryCode, int totalWeightGrams) {
        return quote(countryCode, ParcelSpec.ofWeight(totalWeightGrams));
    }

    /**
     * Crea TODOS los envíos que necesita el pedido: uno por bulto.
     *
     * <p>Un pedido no siempre cabe en un paquete —cada canal impone peso y valor máximos—, así que se
     * reparte y cada bulto viaja con su propia guía.
     *
     * <p>Aquí había además un {@code createShipment(Order)} de un solo envío, y era una trampa: devolvía
     * el resultado con el constructor de cuatro argumentos, así que peso, valor declarado y canal se
     * quedaban a cero. Un proveedor que sólo implementara ese método guardaba envíos sin los datos que se
     * le enseñan al cliente y que la aduana necesita. Ahora el contrato es uno solo, y quien no sepa
     * repartir devuelve una lista de un elemento —con sus datos completos.
     */
    List<FulfillmentResult> createShipments(Order order);

    /**
     * Igual, pero SIN volver a emitir los bultos que ya tienen guía: es el reintento tras un fallo a mitad.
     * Un transportista que ya sea idempotente por sí mismo (4PX consulta su referencia antes de crear) puede
     * quedarse con la versión de siempre.
     *
     * @param yaEmitidos números de bulto (empezando en 1) que ya tienen guía guardada
     */
    default List<FulfillmentResult> createShipments(Order order, java.util.Set<Integer> yaEmitidos) {
        return createShipments(order);
    }

    /**
     * ¿Puede este transportista emitir ya la guía de este pedido?
     *
     * <p>No sustituye a las comprobaciones que hace la plataforma —que el pedido esté liberado y que la
     * mercancía vaya camino del almacén—, sino que añade lo que <b>solo el transportista sabe</b>. Para
     * quien recibe y reexpide basta con que la mercancía esté en camino, y por eso el valor por defecto es
     * que sí; para quien exige tener la mercancía dada de alta en su propio inventario antes de emitir
     * nada, no.
     *
     * <p>Un «no» aquí significa <b>todavía no</b>, no un error: el pedido espera y se reintenta. Lo que
     * evita es emitir una guía —que se paga y arranca el reloj del seguimiento del cliente— sobre
     * mercancía que el transportista no tiene.
     */
    default boolean readyToShip(Order order) {
        return true;
    }

    /**
     * Lo que cotiza cada canal utilizable de este transportista para un peso limpio, en RMB:
     * {@code canal -> importe}.
     *
     * <p>Es lo que el refresco de tarifas usa para MEDIR, y por eso está en el puerto y no en una
     * implementación concreta: mientras estuvo solo en la clase de YunExpress, el refresco tenía que
     * recibir el tipo concreto, y con eso un segundo transportista no podía tener tarifa guardada —ni se
     * podía doblar el servicio en una prueba sin que el refresco dejara de arrancar—.
     *
     * <p>Se pide SIN dimensiones a propósito: lo que se mide es la tarifa por peso, y el volumétrico lo
     * aplica después quien cotiza, con el divisor de cada canal.
     *
     * <p>El valor por defecto es <b>vacío</b>, que significa «no sé medirme». Un transportista que no
     * sepa sondear su tarifa sigue siendo válido: simplemente cotizará en vivo o por la tarifa de
     * reserva de su cobertura, que es lo que pasaba antes de que existiera la tabla.
     *
     * @see com.nexaplatform.dropshipping.application.service.CarrierRateSyncService
     */
    default Map<String, Sondeo> sondeaTarifaRmb(String countryCode, int gramos) {
        return Map.of();
    }

    /** Consulta el tracking del envío (estado actual + pasos). Sin respuesta útil devuelve {@link TrackingSnapshot#sinRespuesta()}. */
    TrackingSnapshot track(String trackingNumber, Instant forwardedAt, String countryCode);

    /** Enlace público de seguimiento de ESTE transportista para una guía; {@code null} si no tiene. */
    default String trackingUrl(String trackingNumber) {
        return null;
    }

    /**
     * El número de seguimiento definitivo del bulto (el de la última milla) cuando al crear la guía llegó
     * vacío y el transportista lo asigna después. Vacío = aún no lo hay, o este transportista no lo hace.
     *
     * @param refNo la referencia con la que se dio de alta el envío
     * @param sinFreno la pide un administrador: se salta el freno de ritmo
     */
    default Optional<String> numeroDeSeguimientoDefinitivo(String refNo, boolean sinFreno) {
        return Optional.empty();
    }

    /** URL de descarga de la etiqueta de la guía; vacío si este transportista no la ofrece. */
    default Optional<String> etiquetaDelEnvio(String refNo) {
        return Optional.empty();
    }

    /** Anula la guía. {@code false} si no se pudo o este transportista no lo soporta. */
    default boolean anulaElEnvio(String refNo, String motivo) {
        return false;
    }

    /** Consulta el seguimiento SIN el freno de ritmo: lo pide un administrador y no puede quedarse sin respuesta. */
    default TrackingSnapshot trackSinFreno(String trackingNumber, Instant forwardedAt, String countryCode) {
        return track(trackingNumber, forwardedAt, countryCode);
    }

    /**
     * Modo de despacho fiscal del destino: {@link TaxMode#DDP} (el impuesto se cobra en el checkout y lo
     * liquida el transportista, sin cargo sorpresa para el comprador) o {@link TaxMode#DDU} (lo paga el
     * destinatario en destino).
     */
    TaxMode taxModeFor(String countryCode);
}
