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
        Map<String, CarrierChannelRuleEntity> filas = new HashMap<>();
        pon(filas, "YUNEXPRESS", "FZZXR", "61,62,64,65", false);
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
        lenient().when(reglas.findByCarrierIgnoreCaseAndChannelCodeIgnoreCase(any(), any())).thenAnswer(
                llamada -> Optional.ofNullable(filas.get(clave(llamada.getArgument(0), llamada.getArgument(1)))));
        return new CarrierContractService(reglas, mock(CarrierDestinationTermsRepository.class),
                mock(CurrencyRateService.class));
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
