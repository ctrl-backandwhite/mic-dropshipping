package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.TipoDeLinea;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierChannelRuleEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierDestinationTermsEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierChannelRuleRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierDestinationTermsRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lo que el CONTRATO de cada transportista fija para cada línea: qué mercancía admite y hasta qué valor
 * declarado acepta en cada país.
 *
 * <p><b>Por qué existe.</b> Con un solo transportista estas reglas vivían repartidas y a medias: la
 * mercancía en un enum con un único caso —la línea de ropa de YunExpress— y el tope de valor en la regla
 * del PAÍS, como si fuese una ley del destino. Al entrar 4PX ninguna de las dos le alcanzó, y su 报价表
 * dice cosas muy concretas: tres de sus siete canales son líneas de ropa, ninguno acepta batería, y en
 * casi todos los países el valor declarado tiene un tope más bajo que la franquicia (Serbia, 50 EUR).
 * Nada de eso da un error al cotizar: el transportista rechaza el bulto cuando ya está cobrado.
 *
 * <p>Aquí solo se LEE el contrato. Quién lo aplica: {@link CarrierEligibilityService} la mercancía, al
 * cotizar; {@link CheckoutTotalsService} el valor, en la vista previa y en el cobro.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CarrierContractService {

    /** El canal que en {@code carrier_destination_terms} significa «todos los de ese transportista». */
    private static final String CUALQUIER_CANAL = "*";
    private static final String USD = "USD";

    /**
     * Canales sin regla de los que ya se avisó. Un aviso por cotización inundaría el registro (se cotiza
     * en cada pantalla del checkout) y taparía el resto; uno solo basta para que alguien siembre la fila.
     * Es memoria por réplica: cada una avisa una vez, que es suficiente.
     */
    private final Set<String> canalesYaAvisados = ConcurrentHashMap.newKeySet();

    private final CarrierChannelRuleRepository reglas;
    private final CarrierDestinationTermsRepository condiciones;
    private final CurrencyRateService divisas;

    /**
     * Qué admite una línea.
     *
     * @param prefijosAdmitidos prefijos de partida arancelaria; vacío = mercancía general
     * @param admiteBateria     falso en las líneas 普货
     * @param conocida          falso cuando el contrato no dice nada de esta línea: ni fila, ni fila activa
     */
    public record ReglaDeCanal(List<String> prefijosAdmitidos, boolean admiteBateria, boolean conocida) {

        /**
         * Lo que vale para un canal del que no hay regla activa: NO admisible.
         *
         * <p>Antes era «cualquier mercancía, con batería». Un canal nuevo que nadie sembró se ofrecía para
         * todo, y el transportista lo rechazaba en su almacén con el pedido ya cobrado. Lo que no se sabe
         * no pasa: la ausencia de regla es un fallo de datos y se trata como tal.
         */
        public static final ReglaDeCanal DESCONOCIDA = new ReglaDeCanal(List.of(), false, false);

        public boolean esMercanciaGeneral() {
            return prefijosAdmitidos.isEmpty();
        }

        /** El tipo de línea que se le enseña al comprador y al panel, derivado de esta misma regla. */
        public TipoDeLinea tipo() {
            if (!conocida) {
                return TipoDeLinea.DESCONOCIDA;
            }
            if (!esMercanciaGeneral()) {
                return TipoDeLinea.ROPA;
            }
            return admiteBateria ? TipoDeLinea.CON_BATERIA : TipoDeLinea.GENERAL;
        }
    }

    /**
     * La regla de mercancía de un canal. Un canal sin fila —o con la fila desactivada— es
     * {@link ReglaDeCanal#DESCONOCIDA}: no admisible, con un aviso en el registro una vez por canal.
     */
    @Transactional(readOnly = true)
    public ReglaDeCanal reglaDe(String carrier, String canal) {
        if (estaVacio(carrier) || estaVacio(canal)) {
            return ReglaDeCanal.DESCONOCIDA;
        }
        String codigo = canal.trim();
        Optional<CarrierChannelRuleEntity> regla = reglaActiva(carrier.trim(), codigo);
        int guion = codigo.indexOf('-');
        if (regla.isEmpty() && guion > 0) {
            // Las variantes de una línea (`FZZXR-AMZ`) son la misma línea con otro nombre comercial y
            // admiten lo mismo. Sin esto, una variante nueva nacería sin restricción hasta que alguien se
            // acordara de sembrarla.
            regla = reglaActiva(carrier.trim(), codigo.substring(0, guion));
        }
        if (regla.isEmpty()) {
            avisaUnaVez(carrier.trim(), codigo);
            return ReglaDeCanal.DESCONOCIDA;
        }
        CarrierChannelRuleEntity fila = regla.get();
        return new ReglaDeCanal(prefijosDe(fila.getCapitulosAdmitidos()), fila.isAdmiteBateria(), true);
    }

    private void avisaUnaVez(String carrier, String canal) {
        if (canalesYaAvisados.add((carrier + "|" + canal).toUpperCase(Locale.ROOT))) {
            log.warn("El canal {} de {} no tiene regla activa en carrier_channel_rule: no se ofrece ni se emite"
                    + " hasta que se siembre su fila", canal, carrier);
        }
    }

    private Optional<CarrierChannelRuleEntity> reglaActiva(String carrier, String canal) {
        return reglas.findByCarrierIgnoreCaseAndChannelCodeIgnoreCase(carrier, canal)
                .filter(CarrierChannelRuleEntity::isActive);
    }

    /**
     * Si el transportista NO acepta ese valor declarado por ese canal a ese país, el límite que lo
     * impide, ya escrito para enseñárselo al comprador («50 EUR»). Vacío si lo acepta.
     *
     * <p>Se busca primero la condición del canal concreto y, si no la hay, la general del transportista
     * en ese país. Sin ninguna de las dos no hay tope que aplicar: lo que el contrato no limita, pasa.
     */
    @Transactional(readOnly = true)
    public Optional<String> rechazoPorValor(String carrier, String canal, String pais, int valorUsdCents) {
        if (estaVacio(carrier) || estaVacio(pais)) {
            return Optional.empty();
        }
        if (!estaVacio(canal) && canal.contains(ShippingOption.SEPARADOR_MIXTA)) {
            // Opción mixta (`THPHR+THZXR`): manda el límite de CUALQUIERA de sus dos líneas, que cada una lleva
            // su guía y su contrato.
            for (String parte : canal.split(java.util.regex.Pattern.quote(ShippingOption.SEPARADOR_MIXTA))) {
                Optional<String> rechazo = rechazoPorValor(carrier, parte, pais, valorUsdCents);
                if (rechazo.isPresent()) {
                    return rechazo;
                }
            }
            return Optional.empty();
        }
        Optional<CarrierDestinationTermsEntity> condicion = condicionDe(carrier.trim(), canal, pais.trim());
        if (condicion.isEmpty()) {
            return Optional.empty();
        }
        CarrierDestinationTermsEntity c = condicion.get();
        int maximo = aCentimosUsd(c.getValorMaximo(), c.getDivisaValor());
        if (maximo > 0 && (c.isTopeEstricto() ? valorUsdCents >= maximo : valorUsdCents > maximo)) {
            return Optional.of(etiqueta(c.getValorMaximo(), c.getDivisaValor()));
        }
        int minimo = aCentimosUsd(c.getValorMinimo(), c.getDivisaValor());
        if (minimo > 0 && valorUsdCents < minimo) {
            return Optional.of("mín. " + etiqueta(c.getValorMinimo(), c.getDivisaValor()));
        }
        return Optional.empty();
    }

    /**
     * Las opciones de la cotización que NO admiten ese valor declarado.
     *
     * <p>Devuelve las que hay que retirar, y no la cotización ya filtrada, a propósito: retirarlas es
     * decisión de quien cotiza ({@link ShippingOptionResolver#sin}), que además tiene que cuidar el caso
     * en que no quedaría ninguna.
     */
    @Transactional(readOnly = true)
    public List<ShippingOption> queNoAdmitenElValor(ShippingQuote quote, String pais, int valorUsdCents) {
        if (quote == null || quote.options() == null || quote.options().isEmpty()) {
            return List.of();
        }
        List<ShippingOption> rechazadas = new ArrayList<>();
        for (ShippingOption opcion : quote.options()) {
            if (rechazoPorValor(opcion.carrier(), opcion.code(), pais, valorUsdCents).isPresent()) {
                rechazadas.add(opcion);
            }
        }
        return rechazadas;
    }

    private Optional<CarrierDestinationTermsEntity> condicionDe(String carrier, String canal, String pais) {
        if (!estaVacio(canal)) {
            Optional<CarrierDestinationTermsEntity> delCanal = condiciones
                    .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(carrier, canal.trim(),
                            pais)
                    .filter(CarrierDestinationTermsEntity::isActive);
            if (delCanal.isPresent()) {
                return delCanal;
            }
        }
        return condiciones
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(carrier, CUALQUIER_CANAL, pais)
                .filter(CarrierDestinationTermsEntity::isActive);
    }

    private static List<String> prefijosDe(String texto) {
        if (estaVacio(texto)) {
            return List.of();
        }
        // Solo cifras: en el catálogo conviven `6302`, `63.02` y `63 02`, y un prefijo con un punto no
        // casaría con ninguna partida normalizada.
        return Arrays.stream(texto.split(",")).map(p -> p.replaceAll("[^0-9]", "")).filter(p -> !p.isEmpty()).toList();
    }

    /**
     * El importe del contrato en céntimos de dólar, que es la unidad en la que viaja el valor del pedido.
     *
     * <p>Una divisa que no tengamos cotizada NO se interpreta como dólares: eso convertiría «40.000 THB»
     * en un tope de 40.000 USD y dejaría pasar cualquier cosa. Se devuelve cero —«sin tope evaluable»— y
     * se avisa, porque lo contrario sería inventarse un cambio.
     */
    private int aCentimosUsd(BigDecimal importe, String divisa) {
        if (importe == null || importe.signum() <= 0) {
            return 0;
        }
        if (estaVacio(divisa) || USD.equalsIgnoreCase(divisa.trim())) {
            return aCentimos(importe);
        }
        if (divisas.find(divisa.trim()).isEmpty()) {
            log.warn("Tope de valor del transportista en una divisa sin cotización ({}): no se puede evaluar", divisa);
            return 0;
        }
        return aCentimos(divisas.toUsd(importe, divisa.trim()));
    }

    private static int aCentimos(BigDecimal importe) {
        return importe.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /** «50 EUR», «3000 NOK»: el importe como lo escribe el contrato, en SU divisa y sin ceros de más. */
    private static String etiqueta(BigDecimal importe, String divisa) {
        String numero = importe.stripTrailingZeros().toPlainString();
        return estaVacio(divisa) ? numero + " " + USD : numero + " " + divisa.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean estaVacio(String texto) {
        return texto == null || texto.isBlank();
    }
}
