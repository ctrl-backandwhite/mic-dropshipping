package com.nx036.dropshipping.shipping.application.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.currency.infrastructure.persistence.entity.CurrencyRateEntity;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierChannelRuleEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierDestinationTermsEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierChannelRuleRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierDestinationTermsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * El valor declarado que cada transportista acepta en cada país.
 *
 * <p>Es un dato del CONTRATO de cada uno. Medido el 11-nov-2026: Serbia admite 50 EUR por 4PX
 * («不接受超过50欧的包裹») y el checkout cotizó y habría cobrado un pedido de 116 USD. El único tope que
 * el sistema conocía vivía en la regla del país y era el de otra línea.
 */
class CarrierContractServiceTest {

    private final CarrierChannelRuleRepository rules = mock(CarrierChannelRuleRepository.class);
    private final CarrierDestinationTermsRepository conditions = mock(CarrierDestinationTermsRepository.class);
    private final CurrencyRateService currencies = mock(CurrencyRateService.class);
    private final CarrierContractService contract = new CarrierContractService(rules, conditions, currencies);

    @BeforeEach
    void oneEuroIsOneDollarTen() {
        lenient().when(currencies.find("EUR")).thenReturn(Optional.of(new CurrencyRateEntity()));
        lenient().when(currencies.toUsd(any(BigDecimal.class), anyString()))
                .thenAnswer(l -> ((BigDecimal) l.getArgument(0)).multiply(new BigDecimal("1.10")));
    }

    private void condition(String channel, String country, String minimum, String max, String currency,
            boolean strict) {
        lenient()
                .when(conditions.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase("FOURPX",
                        channel, country))
                .thenReturn(Optional.of(CarrierDestinationTermsEntity.builder().carrier("FOURPX").channelCode(channel)
                        .countryCode(country).minValue(minimum == null ? null : new BigDecimal(minimum))
                        .maxValue(max == null ? null : new BigDecimal(max)).valueCurrency(currency).strictLimit(strict)
                        .active(true).build()));
    }

    @Test
    @DisplayName("Serbia por 4PX: 50 EUR entran, 50,01 no, y el límite se enseña en SU divisa")
    void theCapAppliesInTheContractCurrency() {
        condition("*", "RS", null, "50.00", "EUR", false);

        // 50 EUR = 55,00 USD al cambio de la prueba.
        assertThat(contract.rejectionByValue("FOURPX", "QC", "RS", 55_00)).as("el tope exacto se admite").isEmpty();
        assertThat(contract.rejectionByValue("FOURPX", "QC", "RS", 55_01)).contains("50 EUR");
    }

    @Test
    @DisplayName("un tope «menos de X» rechaza también el importe exacto")
    void theStrictCapRejectsTheExactAmount() {
        // Noruega: «不接受申报价值等于或超过3000NOK». No es un matiz: 3000 exactos se rechazan.
        condition("*", "NO", null, "100.00", "USD", true);

        assertThat(contract.rejectionByValue("FOURPX", "QC", "NO", 99_99)).isEmpty();
        assertThat(contract.rejectionByValue("FOURPX", "QC", "NO", 100_00)).contains("100 USD");
    }

    @Test
    @DisplayName("por debajo del mínimo tampoco se acepta")
    void theMinimumAlsoCounts() {
        // Sudáfrica: «申报价格>5USD/票».
        condition("*", "ZA", "5.00", null, "USD", false);

        assertThat(contract.rejectionByValue("FOURPX", "QC", "ZA", 4_99)).contains("mín. 5 USD");
        assertThat(contract.rejectionByValue("FOURPX", "QC", "ZA", 5_00)).isEmpty();
        assertThat(contract.rejectionByValue("FOURPX", "QC", "ZA", 900_00)).as("sin máximo no hay tope").isEmpty();
    }

    @Test
    @DisplayName("la condición del canal concreto manda sobre la general del transportista")
    void theSpecificChannelOverridesTheWildcard() {
        condition("*", "US", null, "248.00", "USD", false);
        condition("S5554", "US", null, "100.00", "USD", false);

        assertThat(contract.rejectionByValue("FOURPX", "S5554", "US", 150_00)).contains("100 USD");
        assertThat(contract.rejectionByValue("FOURPX", "QC", "US", 150_00)).isEmpty();
    }

    @Test
    @DisplayName("lo que el contrato no limita, pasa")
    void withoutConditionThereIsNoCap() {
        assertThat(contract.rejectionByValue("FOURPX", "QC", "UA", 5_000_00)).isEmpty();
        assertThat(contract.rejectionByValue("YUNEXPRESS", "THPHR", "RS", 5_000_00))
                .as("el tope de 4PX no es el de YunExpress").isEmpty();
        assertThat(contract.rejectionByValue(null, "QC", "RS", 5_000_00)).isEmpty();
    }

    @Test
    @DisplayName("una divisa sin cotización NO se lee como dólares")
    void anUnknownCurrencyIsNotTreatedAsDollars() {
        // Leer «40.000 THB» como 40.000 USD dejaría pasar cualquier importe sin que nada lo delate.
        condition("*", "TH", null, "40000.00", "THB", false);
        lenient().when(currencies.find("THB")).thenReturn(Optional.empty());

        assertThat(contract.rejectionByValue("FOURPX", "QC", "TH", 50_000_00))
                .as("sin cambio no se puede evaluar: no se inventa un tope").isEmpty();
    }

    @Test
    @DisplayName("una condición desactivada no se aplica")
    void theDisabledConditionDoesNotCount() {
        lenient()
                .when(conditions.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase("FOURPX", "*",
                        "RS"))
                .thenReturn(Optional.of(CarrierDestinationTermsEntity.builder().carrier("FOURPX").channelCode("*")
                        .countryCode("RS").maxValue(new BigDecimal("50")).valueCurrency("EUR").active(false).build()));

        assertThat(contract.rejectionByValue("FOURPX", "QC", "RS", 900_00)).isEmpty();
    }

    @Test
    @DisplayName("de una cotización con dos transportistas se señala solo la opción cuyo contrato no llega")
    void onlyOptionsThatDoNotReachAreFlagged() {
        condition("*", "RS", null, "50.00", "EUR", false);
        ShippingOption fromFourPx = new ShippingOption("QC", "Standard", 400, 15, 17, "FOURPX");
        ShippingOption fromYunExpress = new ShippingOption("THPHR", "Global", 700, 5, 25, "YUNEXPRESS");
        ShippingQuote quote = new ShippingQuote(true, "RS", 400, "4PX", "4PX", 15, 17, "EU",
                List.of(fromFourPx, fromYunExpress));

        assertThat(contract.thatRejectValue(quote, "RS", 116_00)).containsExactly(fromFourPx);
        assertThat(contract.thatRejectValue(quote, "RS", 30_00)).isEmpty();
    }

    // ------------------------------------------------------------------ la regla de mercancía

    private void fila(String carrier, String channel, String chapters, boolean battery, boolean active) {
        lenient().when(rules.findByCarrierIgnoreCaseAndChannelCodeIgnoreCase(carrier, channel))
                .thenReturn(Optional.of(CarrierChannelRuleEntity.builder().carrier(carrier).channelCode(channel)
                        .allowedChapters(chapters).allowsBattery(battery).active(active).build()));
    }

    @Test
    @DisplayName("un canal sin fila en la tabla de reglas NO es «admite todo»: es desconocido")
    void aChannelWithoutRowIsUnknown() {
        // Lo que se rompía: sin fila, la regla era SIN_RESTRICCION —cualquier mercancía, con batería— y un
        // canal nuevo que alguien olvidó sembrar se ofrecía para todo. No daba ningún error: el
        // transportista rechazaba el bulto en su almacén, con el pedido ya cobrado.
        assertThat(contract.ruleOf("FOURPX", "NUEVO").knownOne()).isFalse();
    }

    @Test
    @DisplayName("un canal con la fila desactivada también es desconocido")
    void aChannelWithInactiveRowIsUnknown() {
        fila("FOURPX", "QC", null, false, false);

        assertThat(contract.ruleOf("FOURPX", "QC").knownOne())
                .as("desactivar la fila retira el canal; no lo convierte en uno sin restricciones").isFalse();
    }

    @Test
    @DisplayName("sin transportista o sin canal tampoco se sabe qué admite")
    void withoutCarrierOrChannelItIsUnknown() {
        assertThat(contract.ruleOf(null, "QC").knownOne()).isFalse();
        assertThat(contract.ruleOf("FOURPX", null).knownOne()).isFalse();
        assertThat(contract.ruleOf("FOURPX", "  ").knownOne()).isFalse();
    }

    @Test
    @DisplayName("un canal con fila activa es conocido y trae su regla")
    void aChannelWithActiveRowIsKnown() {
        fila("FOURPX", "S1427", "61,62,65,6302", false, true);

        CarrierContractService.ChannelRule rule = contract.ruleOf("FOURPX", "S1427");

        assertThat(rule.knownOne()).isTrue();
        assertThat(rule.isGeneralGoods()).isFalse();
        assertThat(rule.acceptsBattery()).isFalse();
        assertThat(rule.allowedPrefixes()).containsExactly("61", "62", "65", "6302");
    }

    @Test
    @DisplayName("la variante XXX-YYY hereda la regla de XXX cuando XXX está activa")
    void theVariantInheritsFromItsLine() {
        fila("YUNEXPRESS", "FZZXR", "61,62,64,65", false, true);

        CarrierContractService.ChannelRule rule = contract.ruleOf("YUNEXPRESS", "FZZXR-AMZ");

        assertThat(rule.knownOne()).isTrue();
        assertThat(rule.allowedPrefixes()).containsExactly("61", "62", "64", "65");
    }

    @Test
    @DisplayName("la variante de una línea sin fila o desactivada es desconocida")
    void theVariantOfAnUnknownLineIsUnknown() {
        fila("YUNEXPRESS", "FZZXR", "61,62,64,65", false, false);

        assertThat(contract.ruleOf("YUNEXPRESS", "FZZXR-AMZ").knownOne()).isFalse();
        assertThat(contract.ruleOf("YUNEXPRESS", "OTRA-AMZ").knownOne()).isFalse();
    }

    @Test
    @DisplayName("el aviso de canal sin regla sale UNA vez por canal, no en cada cotización")
    void theNoRuleChannelWarningFiresOncePerChannel() {
        Logger logger = (Logger) LoggerFactory.getLogger(CarrierContractService.class);
        ListAppender<ILoggingEvent> record = new ListAppender<>();
        record.start();
        logger.addAppender(record);
        try {
            contract.ruleOf("FOURPX", "SINFILA");
            contract.ruleOf("FOURPX", "SINFILA");
            contract.ruleOf("fourpx", "sinfila");
            contract.ruleOf("FOURPX", "OTROSIN");

            assertThat(record.list).filteredOn(e -> e.getLevel() == Level.WARN)
                    .as("dos canales distintos, dos avisos; las repeticiones del primero no suman").hasSize(2);
        } finally {
            logger.detachAppender(record);
        }
    }
}
