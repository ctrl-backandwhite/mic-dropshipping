package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.infrastructure.persistence.entity.CarrierChannelRuleEntity;
import com.nx036.dropshipping.infrastructure.persistence.repository.CarrierChannelRuleRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.CarrierDestinationTermsRepository;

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
 * Se repiten aquí a propósito. Si la siembra cambia y esto no, las pruebas dejan de describir lo que
 * está contratado, y es mejor que eso se note.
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

    /** Las doce líneas reales con las condiciones de destino que la prueba monte en {@code condiciones}. */
    static CarrierContractService withTheContractedLinesAndConditions(CarrierDestinationTermsRepository conditions) {
        return withTheContractedAndUnrestrictedLines(conditions);
    }

    private static CarrierContractService withTheContractedAndUnrestrictedLines(
            CarrierDestinationTermsRepository conditions, String... unrestrictedCarriers) {
        Map<String, CarrierChannelRuleEntity> rows = new HashMap<>();
        put(rows, "YUNEXPRESS", "FZZXR", "61,62,6401,6402,6404,640520,65", false);
        put(rows, "YUNEXPRESS", "THPHR", null, false);
        put(rows, "YUNEXPRESS", "THZXR", null, true);
        put(rows, "YUNEXPRESS", "ZBZXRPH", null, false);
        put(rows, "YUNEXPRESS", "DHZXRPH", null, false);
        put(rows, "FOURPX", "S1427", "61,62,65,6302", false);
        put(rows, "FOURPX", "S5234", "61,62,65,6302", false);
        put(rows, "FOURPX", "S5537", "61,62,65,6302", false);
        put(rows, "FOURPX", "QC", null, false);
        put(rows, "FOURPX", "O5", null, false);
        put(rows, "FOURPX", "S5058", null, false);
        put(rows, "FOURPX", "S5554", null, false);

        CarrierChannelRuleRepository rules = mock(CarrierChannelRuleRepository.class);
        java.util.Set<String> freeOnes = new java.util.HashSet<>();
        for (String free : unrestrictedCarriers) {
            freeOnes.add(free.toUpperCase(Locale.ROOT));
        }
        lenient().when(rules.findByCarrierIgnoreCaseAndChannelCodeIgnoreCase(any(), any())).thenAnswer(call -> {
            String carrier = call.getArgument(0);
            String canal = call.getArgument(1);
            CarrierChannelRuleEntity fila = rows.get(clave(carrier, canal));
            if (fila == null && freeOnes.contains(carrier.toUpperCase(Locale.ROOT))) {
                fila = CarrierChannelRuleEntity.builder().carrier(carrier).channelCode(canal).allowsBattery(false)
                        .active(true).build();
            }
            return Optional.ofNullable(fila);
        });
        return new CarrierContractService(rules, conditions, mock(CurrencyRateService.class));
    }

    private static void put(Map<String, CarrierChannelRuleEntity> rows, String carrier, String canal, String chapters,
            boolean bateria) {
        rows.put(clave(carrier, canal), CarrierChannelRuleEntity.builder().carrier(carrier).channelCode(canal)
                .allowedChapters(chapters).allowsBattery(bateria).active(true).build());
    }

    private static String clave(String carrier, String canal) {
        return (carrier + "|" + canal).toUpperCase(Locale.ROOT);
    }
}
