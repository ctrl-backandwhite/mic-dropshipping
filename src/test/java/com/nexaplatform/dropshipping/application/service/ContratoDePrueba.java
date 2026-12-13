package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierChannelRuleEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierChannelRuleRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierDestinationTermsRepository;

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
final class ContratoDePrueba {

    private ContratoDePrueba() {
    }

    /** Las doce líneas de la v186, sin condiciones de destino (no hay topes de valor). */
    static CarrierContractService conLasLineasContratadas() {
        return conLasLineasContratadasYLibres();
    }

    /**
     * Las doce líneas de la v186 y, además, mercancía general sin batería para CUALQUIER otro canal de los
     * transportistas indicados.
     *
     * <p>Para las pruebas que inventan canales de relleno («cara», «y1», un código numérico de un
     * transportista de mentira) y no van de qué admite cada línea: desde que un canal sin regla no se
     * admite, sin esto no ofrecerían nada. Las doce reales siguen mandando con su regla verdadera.
     */
    static CarrierContractService conLasLineasContratadasYLibres(String... transportistasLibres) {
        return conLasLineasContratadasYLibres(mock(CarrierDestinationTermsRepository.class), transportistasLibres);
    }

    /** Las doce líneas reales con las condiciones de destino que la prueba monte en {@code condiciones}. */
    static CarrierContractService conLasLineasContratadasYCondiciones(CarrierDestinationTermsRepository condiciones) {
        return conLasLineasContratadasYLibres(condiciones);
    }

    private static CarrierContractService conLasLineasContratadasYLibres(CarrierDestinationTermsRepository condiciones,
            String... transportistasLibres) {
        Map<String, CarrierChannelRuleEntity> filas = new HashMap<>();
        pon(filas, "YUNEXPRESS", "FZZXR", "61,62,6401,6402,6404,640520,65", false);
        pon(filas, "YUNEXPRESS", "THPHR", null, false);
        pon(filas, "YUNEXPRESS", "THZXR", null, true);
        pon(filas, "YUNEXPRESS", "ZBZXRPH", null, false);
        pon(filas, "YUNEXPRESS", "DHZXRPH", null, false);
        pon(filas, "FOURPX", "S1427", "61,62,65,6302", false);
        pon(filas, "FOURPX", "S5234", "61,62,65,6302", false);
        pon(filas, "FOURPX", "S5537", "61,62,65,6302", false);
        pon(filas, "FOURPX", "QC", null, false);
        pon(filas, "FOURPX", "O5", null, false);
        pon(filas, "FOURPX", "S5058", null, false);
        pon(filas, "FOURPX", "S5554", null, false);

        CarrierChannelRuleRepository reglas = mock(CarrierChannelRuleRepository.class);
        java.util.Set<String> libres = new java.util.HashSet<>();
        for (String libre : transportistasLibres) {
            libres.add(libre.toUpperCase(Locale.ROOT));
        }
        lenient().when(reglas.findByCarrierIgnoreCaseAndChannelCodeIgnoreCase(any(), any())).thenAnswer(llamada -> {
            String carrier = llamada.getArgument(0);
            String canal = llamada.getArgument(1);
            CarrierChannelRuleEntity fila = filas.get(clave(carrier, canal));
            if (fila == null && libres.contains(carrier.toUpperCase(Locale.ROOT))) {
                fila = CarrierChannelRuleEntity.builder().carrier(carrier).channelCode(canal).admiteBateria(false)
                        .active(true).build();
            }
            return Optional.ofNullable(fila);
        });
        return new CarrierContractService(reglas, condiciones, mock(CurrencyRateService.class));
    }

    private static void pon(Map<String, CarrierChannelRuleEntity> filas, String carrier, String canal, String capitulos,
            boolean bateria) {
        filas.put(clave(carrier, canal), CarrierChannelRuleEntity.builder().carrier(carrier).channelCode(canal)
                .capitulosAdmitidos(capitulos).admiteBateria(bateria).active(true).build());
    }

    private static String clave(String carrier, String canal) {
        return (carrier + "|" + canal).toUpperCase(Locale.ROOT);
    }
}
