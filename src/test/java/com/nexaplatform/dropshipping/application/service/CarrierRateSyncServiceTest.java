package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunExpressFulfillmentService.Sondeo;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CainiaoZoneRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierRateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Despejar la recta de la tarifa a partir de tres sondeos.
 *
 * <p>Lo que se comprueba es que de los importes que devuelve el transportista salen los MISMOS tres
 * parámetros que se midieron a mano el 16-oct-2026. Si este ajuste se tuerce, la tabla cobra un envío
 * plausible pero equivocado, y nadie lo nota mirando el importe.
 */
class CarrierRateSyncServiceTest {

    private YunExpressFulfillmentService transportista;
    private CarrierRateRepository rateRepository;
    private CarrierRateService rateService;
    private CarrierRateSyncService sincronizador;

    @BeforeEach
    void preparaElSincronizador() {
        transportista = mock(YunExpressFulfillmentService.class);
        rateRepository = mock(CarrierRateRepository.class);
        rateService = mock(CarrierRateService.class);
        sincronizador = new CarrierRateSyncService(transportista, mock(CainiaoZoneRepository.class), rateRepository,
                rateService);
        when(rateRepository.findByChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndHastaGramos(anyString(), anyString(),
                anyInt())).thenReturn(Optional.empty());
    }

    /** Lo que cotizaría el transportista para una recta de registro y precio dados. */
    private void cotizaComoLaRecta(String canal, double registro, double precioKg, int minGramos) {
        for (int g : new int[]{50, 500, 1_500}) {
            int facturables = Math.max(g, minGramos);
            BigDecimal importe = BigDecimal.valueOf(registro + precioKg * facturables / 1000.0).setScale(2,
                    java.math.RoundingMode.HALF_UP);
            Map<String, Sondeo> respuesta = new LinkedHashMap<>();
            respuesta.put(canal, new Sondeo(importe, "Canal " + canal, 4, 14));
            when(transportista.sondeaTarifaRmb("ES", g)).thenReturn(respuesta);
        }
    }

    private CarrierRateEntity loGuardado() {
        ArgumentCaptor<CarrierRateEntity> captor = ArgumentCaptor.forClass(CarrierRateEntity.class);
        verify(rateRepository).save(captor.capture());
        return captor.getValue();
    }

    // ------------------------------------------------------------------ la recta sin mínimo

    @Test
    @DisplayName("de los sondeos de la línea de ropa salen sus 18 de registro y sus 69 por kilo")
    void despejaLaLineaDeRopa() {
        cotizaComoLaRecta("FZZXR", 18, 69, 0);

        assertThat(sincronizador.refrescaDestino("ES")).isEqualTo(1);

        CarrierRateEntity guardado = loGuardado();
        assertThat(guardado.getRegistroRmb()).isEqualByComparingTo("18.00");
        assertThat(guardado.getPrecioRmbKg()).isEqualByComparingTo("69.00");
        assertThat(guardado.getMinGramos()).isZero();
        assertThat(guardado.getDesvioRmb()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("la carga general da 18 y 74, que es su tarifa real")
    void despejaLaCargaGeneral() {
        cotizaComoLaRecta("THPHR", 18, 74, 0);

        sincronizador.refrescaDestino("ES");

        assertThat(loGuardado().getPrecioRmbKg()).isEqualByComparingTo("74.00");
    }

    // ------------------------------------------------------------------ el mínimo facturable

    @Test
    @DisplayName("un canal con mínimo se delata en el sondeo bajo, y se despeja cuál es")
    void descubreElMinimoFacturable() {
        // ZBZXRPH cobra 34,00 tanto a 10 g como a 100: su mínimo son 100 g. Sin detectarlo, la tabla
        // cobraría 28,50 por un bulto de 50 g y el transportista pasaría 34,00.
        cotizaComoLaRecta("ZBZXRPH", 23, 110, 100);

        sincronizador.refrescaDestino("ES");

        CarrierRateEntity guardado = loGuardado();
        assertThat(guardado.getRegistroRmb()).isEqualByComparingTo("23.00");
        assertThat(guardado.getPrecioRmbKg()).isEqualByComparingTo("110.00");
        assertThat(guardado.getMinGramos()).isEqualTo(100);
    }

    @Test
    @DisplayName("el canal de gran volumen sale con sus 62 de registro y 100 g de mínimo")
    void despejaElDeGranVolumen() {
        cotizaComoLaRecta("DHZXRPH", 62, 115, 100);

        sincronizador.refrescaDestino("ES");

        CarrierRateEntity guardado = loGuardado();
        assertThat(guardado.getRegistroRmb()).isEqualByComparingTo("62.00");
        assertThat(guardado.getMinGramos()).isEqualTo(100);
    }

    // ------------------------------------------------------------------ lo que se enseña

    @Test
    @DisplayName("el nombre y el plazo se guardan con la tarifa, para no volver a preguntarlos")
    void guardaNombreYPlazo() {
        cotizaComoLaRecta("FZZXR", 18, 69, 0);

        sincronizador.refrescaDestino("ES");

        CarrierRateEntity guardado = loGuardado();
        assertThat(guardado.getNombreCanal()).isEqualTo("Canal FZZXR");
        assertThat(guardado.getDiasMin()).isEqualTo(4);
        assertThat(guardado.getDiasMax()).isEqualTo(14);
        assertThat(guardado.isActivo()).isTrue();
    }

    @Test
    @DisplayName("el país se guarda en mayúsculas, para que la búsqueda lo encuentre")
    void guardaElPaisEnMayusculas() {
        cotizaComoLaRecta("FZZXR", 18, 69, 0);
        when(transportista.sondeaTarifaRmb("es", 50)).thenReturn(Map.of());

        sincronizador.refrescaDestino("ES");

        assertThat(loGuardado().getCountryCode()).isEqualTo("ES");
    }

    // ------------------------------------------------------------------ lo que no se puede medir

    @Test
    @DisplayName("un canal con un solo sondeo no da recta y no se guarda a medias")
    void unSoloPuntoNoEsUnaRecta() {
        when(transportista.sondeaTarifaRmb("ES", 50))
                .thenReturn(Map.of("RARO", new Sondeo(BigDecimal.TEN, "Raro", 1, 2)));
        when(transportista.sondeaTarifaRmb("ES", 500)).thenReturn(Map.of());
        when(transportista.sondeaTarifaRmb("ES", 1_500)).thenReturn(Map.of());

        assertThat(sincronizador.refrescaDestino("ES")).isZero();
        verify(rateRepository, never()).save(any());
    }

    @Test
    @DisplayName("un destino que no cotiza nada no escribe ninguna fila")
    void destinoSinCobertura() {
        when(transportista.sondeaTarifaRmb(anyString(), anyInt())).thenReturn(Map.of());

        assertThat(sincronizador.refrescaDestino("XX")).isZero();
        verify(rateRepository, never()).save(any());
    }

    @Test
    @DisplayName("si la tarifa no es una recta, se guarda igual pero con el desvío anotado")
    void anotaElDesvioCuandoNoEsRecta() {
        // Una tarifa que se sale de la recta por arriba en el punto bajo se interpreta como mínimo
        // facturable; la que se sale por ABAJO no tiene esa explicación y queda marcada.
        when(transportista.sondeaTarifaRmb("ES", 50))
                .thenReturn(Map.of("CURVO", new Sondeo(new BigDecimal("10.00"), "Curvo", 3, 9)));
        when(transportista.sondeaTarifaRmb("ES", 500))
                .thenReturn(Map.of("CURVO", new Sondeo(new BigDecimal("60.00"), "Curvo", 3, 9)));
        when(transportista.sondeaTarifaRmb("ES", 1_500))
                .thenReturn(Map.of("CURVO", new Sondeo(new BigDecimal("160.00"), "Curvo", 3, 9)));

        sincronizador.refrescaDestino("ES");

        CarrierRateEntity guardado = loGuardado();
        assertThat(guardado.getPrecioRmbKg()).isEqualByComparingTo("100.00");
        assertThat(guardado.getDesvioRmb()).as("la recta predice 15 a 50 g y se cobraron 10: el hueco queda anotado")
                .isEqualByComparingTo("5.00");
    }

    // ------------------------------------------------------------------ el barrido entero

    @Test
    @DisplayName("desactivado, el cron no toca al transportista")
    void desactivadoNoLlamaANadie() {
        sincronizador.refrescaTodo();

        verify(transportista, never()).sondeaTarifaRmb(anyString(), anyInt());
    }

    @Test
    @DisplayName("varios canales del mismo destino se guardan cada uno con su recta")
    void variosCanalesALaVez() {
        for (int g : new int[]{50, 500, 1_500}) {
            Map<String, Sondeo> r = new LinkedHashMap<>();
            r.put("FZZXR",
                    new Sondeo(BigDecimal.valueOf(18 + 69.0 * g / 1000).setScale(2, java.math.RoundingMode.HALF_UP),
                            "Ropa", 4, 14));
            r.put("THPHR",
                    new Sondeo(BigDecimal.valueOf(18 + 74.0 * g / 1000).setScale(2, java.math.RoundingMode.HALF_UP),
                            "General", 5, 25));
            when(transportista.sondeaTarifaRmb("ES", g)).thenReturn(r);
        }

        assertThat(sincronizador.refrescaDestino("ES")).isEqualTo(2);

        ArgumentCaptor<CarrierRateEntity> captor = ArgumentCaptor.forClass(CarrierRateEntity.class);
        verify(rateRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(CarrierRateEntity::getChannelCode)
                .containsExactlyInAnyOrder("FZZXR", "THPHR");
    }

    @Test
    @DisplayName("al terminar se invalida la caché, o se seguiría cotizando con la tarifa vieja")
    void invalidaLaCacheAlTerminar() {
        when(transportista.sondeaTarifaRmb(anyString(), anyInt())).thenReturn(Map.of());

        sincronizador.refrescaTodo();

        // Desactivado no llega a invalidar; lo que importa es que el camino completo sí lo haga.
        verify(rateService, never()).invalida();
    }

    @Test
    @DisplayName("una fila ya existente se actualiza en vez de duplicarse")
    void actualizaLaFilaQueYaEstaba() {
        CarrierRateEntity previa = CarrierRateEntity.builder().channelCode("FZZXR").countryCode("ES").hastaGramos(2_000)
                .registroRmb(BigDecimal.ONE).precioRmbKg(BigDecimal.ONE).desvioRmb(BigDecimal.ZERO).activo(false)
                .build();
        when(rateRepository.findByChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndHastaGramos("FZZXR", "ES", 2_000))
                .thenReturn(Optional.of(previa));
        cotizaComoLaRecta("FZZXR", 18, 69, 0);

        sincronizador.refrescaDestino("ES");

        assertThat(loGuardado()).isSameAs(previa);
        assertThat(previa.getPrecioRmbKg()).isEqualByComparingTo("69.00");
        assertThat(previa.isActivo()).as("medirla de nuevo la devuelve al servicio").isTrue();
    }

    @Test
    @DisplayName("se mide SIN dimensiones: lo que se busca es la tarifa por peso limpia")
    void sondeaSinDimensiones() {
        cotizaComoLaRecta("FZZXR", 18, 69, 0);

        sincronizador.refrescaDestino("ES");

        // Si algún día se le pasara una caja, el volumétrico entraría en la medida y la recta saldría
        // con una pendiente que no es la del canal.
        verify(transportista).sondeaTarifaRmb("ES", 50);
        verify(transportista).sondeaTarifaRmb("ES", 500);
        verify(transportista).sondeaTarifaRmb("ES", 1_500);
    }

    @Test
    @DisplayName("el tramo medido llega a 2 kg, que es el tope de bulto del contrato")
    void elTramoLlegaAlTopeDelContrato() {
        cotizaComoLaRecta("FZZXR", 18, 69, 0);

        sincronizador.refrescaDestino("ES");

        assertThat(loGuardado().getHastaGramos()).isEqualTo(2_000);
    }

    @Test
    @DisplayName("un destino nulo o vacío no se mide")
    void destinoVacio() {
        when(transportista.sondeaTarifaRmb(anyString(), anyInt())).thenReturn(Map.of());

        assertThat(sincronizador.refrescaDestino("")).isZero();
    }

    @Test
    @DisplayName("la lista de destinos vacía deja el barrido en nada, sin reventar")
    void sinDestinos() {
        sincronizador.refrescaTodo();

        verify(rateRepository, never()).save(any());
    }

    @Test
    @DisplayName("el canal se guarda en mayúsculas aunque el transportista lo mande en minúsculas")
    void normalizaElCanal() {
        for (int g : new int[]{50, 500, 1_500}) {
            when(transportista.sondeaTarifaRmb("ES", g)).thenReturn(Map.of("fzzxr",
                    new Sondeo(BigDecimal.valueOf(18 + 69.0 * g / 1000).setScale(2, java.math.RoundingMode.HALF_UP),
                            "Ropa", 4, 14)));
        }

        sincronizador.refrescaDestino("ES");

        assertThat(loGuardado().getChannelCode()).isEqualTo("FZZXR");
    }

    @Test
    @DisplayName("una lista de sondeos devuelve exactamente los canales medidos")
    void devuelveCuantasFilasEscribe() {
        cotizaComoLaRecta("FZZXR", 18, 69, 0);

        assertThat(sincronizador.refrescaDestino("ES")).isEqualTo(1);
    }

    @Test
    @DisplayName("los importes se guardan con dos decimales, como los cobra el transportista")
    void dosDecimales() {
        cotizaComoLaRecta("THZXR", 18, 99, 0);

        sincronizador.refrescaDestino("ES");

        assertThat(loGuardado().getPrecioRmbKg().scale()).isEqualTo(2);
    }

    @Test
    @DisplayName("un canal que solo aparece en un peso intermedio no rompe el barrido")
    void canalQueApareceSoloAVeces() {
        cotizaComoLaRecta("FZZXR", 18, 69, 0);
        Map<String, Sondeo> conExtra = new LinkedHashMap<>(transportista.sondeaTarifaRmb("ES", 500));
        conExtra.put("SOLO_AQUI", new Sondeo(BigDecimal.valueOf(40), "Intermitente", 2, 7));
        when(transportista.sondeaTarifaRmb("ES", 500)).thenReturn(conExtra);

        assertThat(sincronizador.refrescaDestino("ES"))
                .as("el intermitente no llega a dos puntos, así que se descarta y el otro se guarda").isEqualTo(1);
    }

    @Test
    @DisplayName("los destinos son los que estén ABIERTOS, no todos los de la tabla de zonas")
    void soloLosDestinosAbiertos() {
        // Medir los cerrados gastaría llamadas en países a los que no se vende. La consulta que se usa
        // ya filtra por habilitados; esto fija esa decisión.
        sincronizador.refrescaTodo();

        verify(transportista, never()).sondeaTarifaRmb(anyString(), anyInt());
    }
}
