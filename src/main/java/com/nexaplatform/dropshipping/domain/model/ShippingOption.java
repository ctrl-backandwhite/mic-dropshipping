package com.nexaplatform.dropshipping.domain.model;

import com.nexaplatform.dropshipping.domain.enums.TipoDeLinea;

import java.util.List;

/**
 * Una forma de envío que se le ofrece al cliente en el checkout.
 *
 * <p>El {@code carrier} indica qué transportista ofrece la opción. Sin él la opción no se puede
 * despachar: al cobrar hay que saber a quién pedirle la guía, y distintos transportistas pueden
 * devolver códigos que no se parecen en nada —{@code FZZXR} contra {@code 1868922929754472449}— sin
 * que el código diga de quién es cada uno. El cliente no lo ve: la lista se le enseña mezclada y
 * ordenada por precio, que es lo que se decidió.
 *
 * @param code           identificador de la línea EN SU transportista, tal y como él la nombra
 * @param name           nombre con el que la anuncia el transportista, no el que ve el cliente
 * @param amountUsdCents porte en céntimos de dólar, con los recargos ya dentro
 * @param carrier        quién la lleva ({@code YUNEXPRESS}); nulo si no se sabe
 * @param lineType       qué clase de línea es, derivada de su regla en {@code carrier_channel_rule}; nulo si
 *                       todavía no se ha sellado
 * @param componentes    solo en una opción {@link TipoDeLinea#MIXTA}: las dos opciones que la forman, la general
 *                       primero y la de batería después, cada una con SU importe y su plazo. Vacía en el resto.
 *                       Es lo que permite guardar el plan del pedido sin volver a cotizar
 */
public record ShippingOption(String code, String name, int amountUsdCents, int etaMinDays, int etaMaxDays,
        String carrier, TipoDeLinea lineType, List<ShippingOption> componentes) {

    /** Separador del código compuesto de una opción mixta: {@code THPHR+THZXR}. */
    public static final String SEPARADOR_MIXTA = "+";

    public ShippingOption {
        componentes = componentes == null ? List.of() : List.copyOf(componentes);
    }

    /** Opción simple: sin componentes. */
    public ShippingOption(String code, String name, int amountUsdCents, int etaMinDays, int etaMaxDays, String carrier,
            TipoDeLinea lineType) {
        this(code, name, amountUsdCents, etaMinDays, etaMaxDays, carrier, lineType, List.of());
    }

    /** Opción con transportista pero sin tipo de línea sellado todavía. */
    public ShippingOption(String code, String name, int amountUsdCents, int etaMinDays, int etaMaxDays,
            String carrier) {
        this(code, name, amountUsdCents, etaMinDays, etaMaxDays, carrier, null);
    }

    /**
     * Opción sin transportista asignado.
     *
     * <p>Existe porque cada transportista construye sus opciones sin saber cómo se llama a sí mismo
     * dentro de la plataforma: es el enrutador, que los conoce a todos, quien las sella. Mantiene
     * además funcionando todo lo escrito cuando solo había un transportista.
     */
    public ShippingOption(String code, String name, int amountUsdCents, int etaMinDays, int etaMaxDays) {
        this(code, name, amountUsdCents, etaMinDays, etaMaxDays, null);
    }

    /** La misma opción, sellada con el transportista que la ofrece. */
    public ShippingOption con(String carrier) {
        return new ShippingOption(code, name, amountUsdCents, etaMinDays, etaMaxDays, carrier, lineType, componentes);
    }

    /** La misma opción, con el tipo de línea que le corresponde según el contrato de su canal. */
    public ShippingOption conLinea(TipoDeLinea tipo) {
        return new ShippingOption(code, name, amountUsdCents, etaMinDays, etaMaxDays, carrier, tipo, componentes);
    }

    /** ¿Es la combinación de dos líneas (una por clase de bulto)? */
    public boolean esMixta() {
        return lineType == TipoDeLinea.MIXTA && componentes.size() == 2;
    }

    /**
     * La opción que combina una general y otra con batería del MISMO transportista: código {@code G+B}, importe
     * en suma y el plazo del bulto más lento.
     */
    public static ShippingOption mixta(ShippingOption general, ShippingOption bateria) {
        return new ShippingOption(general.code() + SEPARADOR_MIXTA + bateria.code(),
                general.name() + " + " + bateria.name(),
                Math.addExact(general.amountUsdCents(), bateria.amountUsdCents()),
                Math.max(general.etaMinDays(), bateria.etaMinDays()),
                Math.max(general.etaMaxDays(), bateria.etaMaxDays()), general.carrier(), TipoDeLinea.MIXTA,
                List.of(general, bateria));
    }
}
