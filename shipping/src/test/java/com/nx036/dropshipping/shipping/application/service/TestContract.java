package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierChannelRuleEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierChannelRuleRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierDestinationTermsRepository;
import com.nx036.dropshipping.testsupport.ContractedLine;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * El contrato de las líneas contratadas, tal como lo siembra la migración v186.
 *
 * <p>Las pruebas que montan el enrutador o la elegibilidad necesitan las reglas REALES de cada línea, no
 * un simulacro que diga «todo vale»: con eso pasarían en verde aunque la línea de ropa admitiera tazas.
 * Salen de {@link ContractedLine}.
 */
final class TestContract {

    private TestContract() {
    }

    /** Las doce líneas de la v186, sin condiciones de destino (no hay topes de valor). */
    static CarrierContractService withTheContractedLines() {
        return withTheContractedAndUnrestrictedLines();
    }

    /**
     * Las doce líneas de la v186 y, además, mercancía general sin batería para CUALQUIER otro canal de los
     * transportistas indicados.
     *
     * <p>Para las pruebas que inventan canales de relleno («cara», «y1», un código numérico de un
     * transportista de mentira) y no van de qué admite cada línea: desde que un canal sin regla no se
     * admite, sin esto no ofrecerían nada. Las doce reales siguen mandando con su regla verdadera.
     */
    static CarrierContractService withTheContractedAndUnrestrictedLines(String... unrestrictedCarriers) {
        return withTheContractedAndUnrestrictedLines(mock(CarrierDestinationTermsRepository.class),
                unrestrictedCarriers);
    }

    private static CarrierContractService withTheContractedAndUnrestrictedLines(
            CarrierDestinationTermsRepository conditions, String... unrestrictedCarriers) {
        Map<String, CarrierChannelRuleEntity> rows = new HashMap<>();
        for (ContractedLine line : ContractedLine.ALL) {
            put(rows, line.carrier(), line.channel(), line.chapters(), line.battery());
        }

        CarrierChannelRuleRepository rules = mock(CarrierChannelRuleRepository.class);
        java.util.Set<String> freeOnes = new java.util.HashSet<>();
        for (String free : unrestrictedCarriers) {
            freeOnes.add(free.toUpperCase(Locale.ROOT));
        }
        lenient().when(rules.findByCarrierIgnoreCaseAndChannelCodeIgnoreCase(any(), any())).thenAnswer(call -> {
            String carrier = call.getArgument(0);
            String channel = call.getArgument(1);
            CarrierChannelRuleEntity fila = rows.get(clave(carrier, channel));
            if (fila == null && freeOnes.contains(carrier.toUpperCase(Locale.ROOT))) {
                fila = CarrierChannelRuleEntity.builder().carrier(carrier).channelCode(channel).allowsBattery(false)
                        .active(true).build();
            }
            return Optional.ofNullable(fila);
        });
        return new CarrierContractService(rules, conditions, mock(CurrencyRateService.class));
    }

    private static void put(Map<String, CarrierChannelRuleEntity> rows, String carrier, String channel, String chapters,
            boolean battery) {
        rows.put(clave(carrier, channel), CarrierChannelRuleEntity.builder().carrier(carrier).channelCode(channel)
                .allowedChapters(chapters).allowsBattery(battery).active(true).build());
    }

    private static String clave(String carrier, String channel) {
        return (carrier + "|" + channel).toUpperCase(Locale.ROOT);
    }
}
