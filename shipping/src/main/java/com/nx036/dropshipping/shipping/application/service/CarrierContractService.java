package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import com.nx036.dropshipping.shipping.domain.enums.ShippingMessage;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierChannelRuleEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierDestinationTermsEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierChannelRuleRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierDestinationTermsRepository;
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
    private static final String ANY_CHANNEL = "*";
    private static final String USD = "USD";

    /**
     * Canales sin regla de los que ya se avisó. Un aviso por cotización inundaría el registro (se cotiza
     * en cada pantalla del checkout) y taparía el resto; uno solo basta para que alguien siembre la fila.
     * Es memoria por réplica: cada una avisa una vez, que es suficiente.
     */
    private final Set<String> channelsAlreadyNotified = ConcurrentHashMap.newKeySet();

    private final CarrierChannelRuleRepository rules;
    private final CarrierDestinationTermsRepository conditions;
    private final CurrencyRateService currencies;

    /**
     * Qué admite una línea.
     *
     * @param prefijosAdmitidos prefijos de partida arancelaria; vacío = mercancía general
     * @param admiteBateria     falso en las líneas 普货
     * @param conocida          falso cuando el contrato no dice nada de esta línea: ni fila, ni fila activa
     */
    public record ChannelRule(List<String> allowedPrefixes, boolean acceptsBattery, boolean knownOne) {

        /**
         * Lo que vale para un canal del que no hay regla activa: NO admisible.
         *
         * <p>Antes era «cualquier mercancía, con batería». Un canal nuevo que nadie sembró se ofrecía para
         * todo, y el transportista lo rechazaba en su almacén con el pedido ya cobrado. Lo que no se sabe
         * no pasa: la ausencia de regla es un fallo de datos y se trata como tal.
         */
        public static final ChannelRule UNKNOWN = new ChannelRule(List.of(), false, false);

        public boolean isGeneralGoods() {
            return allowedPrefixes.isEmpty();
        }

        /** El tipo de línea que se le enseña al comprador y al panel, derivado de esta misma regla. */
        public LineType kind() {
            if (!knownOne) {
                return LineType.DESCONOCIDA;
            }
            if (!isGeneralGoods()) {
                return LineType.ROPA;
            }
            return acceptsBattery ? LineType.CON_BATERIA : LineType.GENERAL;
        }
    }

    /**
     * La regla de mercancía de un canal. Un canal sin fila —o con la fila desactivada— es
     * {@link ReglaDeCanal#UNKNOWN}: no admisible, con un aviso en el registro una vez por canal.
     */
    @Transactional(readOnly = true)
    public ChannelRule ruleOf(String carrier, String channel) {
        if (isBlankValue(carrier) || isBlankValue(channel)) {
            return ChannelRule.UNKNOWN;
        }
        String codeText = channel.trim();
        Optional<CarrierChannelRuleEntity> rule = activeRule(carrier.trim(), codeText);
        int dash = codeText.indexOf('-');
        if (rule.isEmpty() && dash > 0) {
            // Las variantes de una línea (`FZZXR-AMZ`) son la misma línea con otro nombre comercial y
            // admiten lo mismo. Sin esto, una variante nueva nacería sin restricción hasta que alguien se
            // acordara de sembrarla.
            rule = activeRule(carrier.trim(), codeText.substring(0, dash));
        }
        if (rule.isEmpty()) {
            warnOnce(carrier.trim(), codeText);
            return ChannelRule.UNKNOWN;
        }
        CarrierChannelRuleEntity fila = rule.get();
        return new ChannelRule(prefixesOf(fila.getAllowedChapters()), fila.isAllowsBattery(), true);
    }

    private void warnOnce(String carrier, String channel) {
        if (channelsAlreadyNotified.add((carrier + "|" + channel).toUpperCase(Locale.ROOT))) {
            log.warn("El canal {} de {} no tiene regla activa en carrier_channel_rule: no se ofrece ni se emite"
                    + " hasta que se siembre su fila", channel, carrier);
        }
    }

    private Optional<CarrierChannelRuleEntity> activeRule(String carrier, String channel) {
        return rules.findByCarrierIgnoreCaseAndChannelCodeIgnoreCase(carrier, channel)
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
    public Optional<String> rejectionByValue(String carrier, String channel, String country, int valorUsdCents) {
        if (isBlankValue(carrier) || isBlankValue(country)) {
            return Optional.empty();
        }
        if (!isBlankValue(channel) && channel.contains(ShippingOption.MIXED_SEPARATOR)) {
            // Opción mixta (`THPHR+THZXR`): manda el límite de CUALQUIERA de sus dos líneas, que cada una lleva
            // su guía y su contrato.
            for (String part : channel.split(java.util.regex.Pattern.quote(ShippingOption.MIXED_SEPARATOR))) {
                Optional<String> rejection = rejectionByValue(carrier, part, country, valorUsdCents);
                if (rejection.isPresent()) {
                    return rejection;
                }
            }
            return Optional.empty();
        }
        Optional<CarrierDestinationTermsEntity> condition = conditionOf(carrier.trim(), channel, country.trim());
        if (condition.isEmpty()) {
            return Optional.empty();
        }
        CarrierDestinationTermsEntity c = condition.get();
        int max = aCentimosUsd(c.getMaxValue(), c.getValueCurrency());
        if (max > 0 && (c.isStrictLimit() ? valorUsdCents >= max : valorUsdCents > max)) {
            return Optional.of(label(c.getMaxValue(), c.getValueCurrency()));
        }
        int minimum = aCentimosUsd(c.getMinValue(), c.getValueCurrency());
        if (minimum > 0 && valorUsdCents < minimum) {
            return Optional.of(
                    ShippingMessage.MINIMUM_VALUE.of(LocaleHolder.get(), label(c.getMinValue(), c.getValueCurrency())));
        }
        return Optional.empty();
    }

    /**
     * Las opciones de la cotización que NO admiten ese valor declarado.
     *
     * <p>Devuelve las que hay que retirar, y no la cotización ya filtrada, a propósito: retirarlas es
     * decisión de quien cotiza ({@link ShippingOptionResolver#without}), que además tiene que cuidar el caso
     * en que no quedaría ninguna.
     */
    @Transactional(readOnly = true)
    public List<ShippingOption> thatRejectValue(ShippingQuote quote, String country, int valorUsdCents) {
        if (quote == null || quote.options() == null || quote.options().isEmpty()) {
            return List.of();
        }
        List<ShippingOption> rejected = new ArrayList<>();
        for (ShippingOption option : quote.options()) {
            if (rejectionByValue(option.carrier(), option.code(), country, valorUsdCents).isPresent()) {
                rejected.add(option);
            }
        }
        return rejected;
    }

    private Optional<CarrierDestinationTermsEntity> conditionOf(String carrier, String channel, String country) {
        if (!isBlankValue(channel)) {
            Optional<CarrierDestinationTermsEntity> ofChannel = conditions
                    .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(carrier, channel.trim(),
                            country)
                    .filter(CarrierDestinationTermsEntity::isActive);
            if (ofChannel.isPresent()) {
                return ofChannel;
            }
        }
        return conditions
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(carrier, ANY_CHANNEL, country)
                .filter(CarrierDestinationTermsEntity::isActive);
    }

    private static List<String> prefixesOf(String text) {
        if (isBlankValue(text)) {
            return List.of();
        }
        // Solo cifras: en el catálogo conviven `6302`, `63.02` y `63 02`, y un prefijo con un punto no
        // casaría con ninguna partida normalizada.
        return Arrays.stream(text.split(",")).map(p -> p.replaceAll("[^0-9]", "")).filter(p -> !p.isEmpty()).toList();
    }

    /**
     * El importe del contrato en céntimos de dólar, que es la unidad en la que viaja el valor del pedido.
     *
     * <p>Una divisa que no tengamos cotizada NO se interpreta como dólares: eso convertiría «40.000 THB»
     * en un tope de 40.000 USD y dejaría pasar cualquier cosa. Se devuelve cero —«sin tope evaluable»— y
     * se avisa, porque lo contrario sería inventarse un cambio.
     */
    private int aCentimosUsd(BigDecimal amount, String currency) {
        if (amount == null || amount.signum() <= 0) {
            return 0;
        }
        if (isBlankValue(currency) || USD.equalsIgnoreCase(currency.trim())) {
            return aCentimos(amount);
        }
        if (currencies.find(currency.trim()).isEmpty()) {
            log.warn("Tope de valor del transportista en una divisa sin cotización ({}): no se puede evaluar",
                    currency);
            return 0;
        }
        return aCentimos(currencies.toUsd(amount, currency.trim()));
    }

    private static int aCentimos(BigDecimal amount) {
        return amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /** «50 EUR», «3000 NOK»: el importe como lo escribe el contrato, en SU divisa y sin ceros de más. */
    private static String label(BigDecimal amount, String currency) {
        String number = amount.stripTrailingZeros().toPlainString();
        return isBlankValue(currency) ? number + " " + USD : number + " " + currency.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean isBlankValue(String text) {
        return text == null || text.isBlank();
    }
}
