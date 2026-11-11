package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService.Origen;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.SupportedCountry;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierChannelLimitEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierChannelLimitRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierRateRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Que dos transportistas convivan sin pisarse.
 *
 * <p>Esto es lo que la migración v183 vino a arreglar, y la razón por la que merece su propia clase es
 * que el fallo que evita <b>no da ningún error</b>: hasta esa migración, la tarifa, los límites por
 * canal y la cobertura se identificaban por (canal, país) o solo por país, sin decir de quién eran.
 * Funcionaba por casualidad —los códigos de canal de YunExpress son largos ({@code THPHR},
 * {@code FZZXR}) y los de 4PX de dos caracteres ({@code A6}, {@code QC})—, pero nada lo impedía, y si
 * coincidieran nadie podría distinguirlos mirando la fila: el checkout cotizaría el canal de uno con
 * la tarifa del otro, se cobraría un porte y se pagaría otro.
 *
 * <p>Las dos últimas pruebas cubren el otro lado del mismo problema: la cobertura era <b>global</b>,
 * así que un destino que solo sirve el segundo transportista no aparecía en el escaparate y el checkout
 * lo rechazaba. Eso no se pisaba: simplemente perdía la venta en silencio.
 */
@DisplayName("Convivencia de transportistas · la tarifa, los límites y la cobertura son de ALGUIEN")
class ConvivenciaDeTransportistasTest {

    private static final String YUN = "YUNEXPRESS";
    private static final String FOURPX = "FOURPX";
    /** A propósito el MISMO código en los dos transportistas: es el caso que antes se pisaba. */
    private static final String CANAL_COMPARTIDO = "QC";

    // ── Tarifa ───────────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("el mismo código de canal en dos transportistas cotiza distinto, cada uno lo suyo")
    void elMismoCanalEnDosTransportistasNoSePisa() {
        CarrierRateRepository repo = mock(CarrierRateRepository.class);
        when(repo.findByActivoTrue())
                .thenReturn(List.of(tarifa(YUN, CANAL_COMPARTIDO, 18, 74), tarifa(FOURPX, CANAL_COMPARTIDO, 18, 69)));
        CarrierRateService servicio = new CarrierRateService(repo);

        // Medio kilo: 18 de registro + la mitad del precio por kilo.
        assertThat(servicio.fleteRmb(YUN, CANAL_COMPARTIDO, "ES", 500)).contains(new BigDecimal("55.00"));
        assertThat(servicio.fleteRmb(FOURPX, CANAL_COMPARTIDO, "ES", 500)).contains(new BigDecimal("52.50"));
    }

    @Test
    @DisplayName("los canales de un transportista no aparecen en la lista del otro")
    void losCanalesNoSeMezclan() {
        CarrierRateRepository repo = mock(CarrierRateRepository.class);
        when(repo.findByActivoTrue())
                .thenReturn(List.of(tarifa(YUN, "FZZXR", 18, 69), tarifa(FOURPX, CANAL_COMPARTIDO, 18, 69)));
        CarrierRateService servicio = new CarrierRateService(repo);

        assertThat(servicio.canalesDe(YUN, "ES")).containsExactly("FZZXR");
        assertThat(servicio.canalesDe(FOURPX, "ES")).containsExactly(CANAL_COMPARTIDO);
    }

    @Test
    @DisplayName("preguntar por un transportista que no tiene tarifa medida devuelve vacío, no la del otro")
    void sinTarifaPropiaNoSePrestaLaDelVecino() {
        CarrierRateRepository repo = mock(CarrierRateRepository.class);
        when(repo.findByActivoTrue()).thenReturn(List.of(tarifa(YUN, CANAL_COMPARTIDO, 18, 74)));
        CarrierRateService servicio = new CarrierRateService(repo);

        assertThat(servicio.fleteRmb(FOURPX, CANAL_COMPARTIDO, "ES", 500))
                .as("devolver aquí la tarifa de YunExpress sería cobrar un porte y pagar otro").isEmpty();
    }

    // ── Límites por canal ────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("el límite de bulto se resuelve por transportista, canal y país")
    void elLimiteDeBultoEsDeUnTransportista() {
        CarrierChannelLimitRepository repo = mock(CarrierChannelLimitRepository.class);
        lenient().when(repo.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(eq(YUN),
                eq(CANAL_COMPARTIDO), eq("ES"))).thenReturn(Optional.of(limite(YUN, 30_000)));
        lenient().when(repo.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(eq(FOURPX),
                eq(CANAL_COMPARTIDO), eq("ES"))).thenReturn(Optional.of(limite(FOURPX, 2_000)));
        CarrierChannelLimitService servicio = new CarrierChannelLimitService(repo);

        ChannelLimit deYun = servicio.resolve(YUN, CANAL_COMPARTIDO, "ES");
        ChannelLimit deFourPx = servicio.resolve(FOURPX, CANAL_COMPARTIDO, "ES");

        assertThat(deYun.maxWeightGrams()).isEqualTo(30_000);
        assertThat(deYun.origen()).isEqualTo(Origen.EXACTA);
        // Y aquí está el dinero: de ese tope depende en cuántos bultos se parte el pedido, y cada bulto
        // son 3 EUR de arancel en la UE. Coger el tope del otro transportista parte de más o de menos.
        assertThat(deFourPx.maxWeightGrams()).isEqualTo(2_000);
    }

    @Test
    @DisplayName("sin canal elegido el transportista no interviene: se cae a la configuración global")
    void sinCanalElTransportistaNoPinta() {
        CarrierChannelLimitRepository repo = mock(CarrierChannelLimitRepository.class);
        CarrierChannelLimitService servicio = new CarrierChannelLimitService(repo);

        ChannelLimit sinCanal = servicio.resolve(FOURPX, null, "ES");

        assertThat(sinCanal.origen()).isEqualTo(Origen.GLOBAL);
    }

    // ── Cobertura ────────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("un destino que SOLO cubre el segundo transportista sí se puede enviar")
    void bastaConQueUnoLlegue() {
        FulfillmentRouter router = router(cobertura(YUN, "ES"), cobertura(FOURPX, "KE"));

        assertThat(router.algunoLlegaA("KE"))
                .as("Kenia la cubre solo 4PX; preguntando al primario se perdía la venta en silencio").isTrue();
        assertThat(router.algunoLlegaA("ES")).isTrue();
        assertThat(router.algunoLlegaA("CU")).isFalse();
    }

    @Test
    @DisplayName("los países cubiertos son la UNIÓN, sin repetir y ordenados por nombre")
    void laCoberturaEsLaUnion() {
        FulfillmentProvider yun = mock(FulfillmentProvider.class);
        FulfillmentProvider fourpx = mock(FulfillmentProvider.class);
        lenient().when(yun.supportedCountries())
                .thenReturn(List.of(new SupportedCountry("ES", "España"), new SupportedCountry("TR", "Turquía")));
        lenient().when(fourpx.supportedCountries())
                .thenReturn(List.of(new SupportedCountry("ES", "España"), new SupportedCountry("KE", "Kenia")));

        List<SupportedCountry> paises = new FulfillmentRouter(List.of(yun, fourpx),
                new CarrierEligibilityService(ContratoDePrueba.conLasLineasContratadas()), 5).paisesCubiertos();

        assertThat(paises).extracting(SupportedCountry::countryCode).containsExactly("ES", "KE", "TR");
    }

    // ── Arnés ────────────────────────────────────────────────────────────────────────────────────

    private static CarrierRateEntity tarifa(String carrier, String canal, double registro, double precioKg) {
        CarrierRateEntity t = CarrierRateEntity.builder().carrier(carrier).channelCode(canal).countryCode("ES")
                .hastaGramos(2_000).registroRmb(BigDecimal.valueOf(registro)).precioRmbKg(BigDecimal.valueOf(precioKg))
                .minGramos(0).desvioRmb(BigDecimal.ZERO).diasMin(6).diasMax(12).nombreCanal(canal).activo(true).build();
        t.setMedidoEn(Instant.now());
        return t;
    }

    private static CarrierChannelLimitEntity limite(String carrier, int maxGramos) {
        CarrierChannelLimitEntity e = CarrierChannelLimitEntity.builder().carrier(carrier).channelCode(CANAL_COMPARTIDO)
                .countryCode("ES").maxWeightGrams(maxGramos).volumetricDivisor(8_000).minBillableGrams(0)
                .singleParcelOnly(false).active(true).build();
        return e;
    }

    /** Un transportista que solo cubre ese país y que cotiza cualquier cosa. */
    private static FulfillmentProvider cobertura(String nombre, String pais) {
        FulfillmentProvider t = mock(FulfillmentProvider.class);
        lenient().when(t.nombre()).thenReturn(nombre);
        lenient().when(t.isSupported(eq(pais))).thenReturn(true);
        lenient().when(t.supportedCountries()).thenReturn(List.of(new SupportedCountry(pais, pais)));
        lenient().when(t.quote(eq(pais), any(FulfillmentProvider.ParcelSpec.class)))
                .thenReturn(ShippingQuote.unsupported(pais));
        return t;
    }

    private static FulfillmentRouter router(FulfillmentProvider... ts) {
        return new FulfillmentRouter(List.of(ts),
                new CarrierEligibilityService(ContratoDePrueba.conLasLineasContratadas()), 5);
    }
}
