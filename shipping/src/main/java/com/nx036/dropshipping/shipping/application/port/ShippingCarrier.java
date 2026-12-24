package com.nx036.dropshipping.shipping.application.port;

import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Lo que hace falta saber de un transportista para cotizar: a dónde llega, cuánto cobra y quién paga los impuestos. */
public interface ShippingCarrier {

    /** Destino soportado: ISO-2 + nombre (para el banner de cobertura). */
    record SupportedCountry(String countryCode, String countryName) {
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
    default String name() {
        return "DESCONOCIDO";
    }

    /**
     * ¿Sabe emitir un pedido DIVIDIDO, con una línea distinta por clase de bultos (general y con batería)?
     * Solo entonces el enrutador le ofrece al comprador la combinación de dos de sus líneas: ofrecerla a quien
     * emite con un solo canal por pedido sería cobrar por una línea y enviar por otra.
     */
    default boolean allowsSplitShipment() {
        return false;
    }

    /**
     * Lo que hace falta saber de un canal para poder ofrecerlo sin volver a preguntar: cuánto cobra en
     * RMB, cómo se llama y cuánto tarda.
     */
    record Poll(BigDecimal amountRmb, String name, int diasMin, int diasMax) {
    }

    /** ¿El proveedor envía a este país? */
    boolean isSupported(String countryCode);

    /** Países cubiertos (habilitados), ordenados por nombre. */
    List<SupportedCountry> supportedCountries();

    /** Cotiza el envío de un bulto a un destino; {@link ShippingQuote#unsupported} si no cubre. */
    ShippingQuote quote(String countryCode, ParcelSpec parcel);

    /** Lo que ese canal FACTURA por el bulto, en gramos: el peso real o el volumétrico, según su contrato. */
    default int billableWeight(ParcelSpec parcel, String channel, String countryCode) {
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
     * @see com.nx036.dropshipping.shipping.application.service.CarrierRateSyncService
     */
    default Map<String, Poll> probeRateRmb(String countryCode, int grams) {
        return Map.of();
    }

    /**
     * Modo de despacho fiscal del destino: {@link TaxMode#DDP} (el impuesto se cobra en el checkout y lo
     * liquida el transportista, sin cargo sorpresa para el comprador) o {@link TaxMode#DDU} (lo paga el
     * destinatario en destino).
     */
    TaxMode taxModeFor(String countryCode);
}
