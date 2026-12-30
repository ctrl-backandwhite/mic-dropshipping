package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.SupportedCountry;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.LimitSource;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierChannelLimitEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierChannelLimitRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierRateRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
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
class CarrierCoexistenceTest {

    private static final String YUN = "YUNEXPRESS";
    private static final String FOURPX = "FOURPX";
    /** A propósito el MISMO código en los dos transportistas: es el caso que antes se pisaba. */
    private static final String SHARED_CHANNEL = "QC";

    // ── Tarifa ───────────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("el mismo código de canal en dos transportistas cotiza distinto, cada uno lo suyo")
    void theSameChannelInTwoCarriersDoesNotClash() {
        CarrierRateRepository repo = mock(CarrierRateRepository.class);
        when(repo.findByActiveTrue())
                .thenReturn(List.of(rate(YUN, SHARED_CHANNEL, 18, 74), rate(FOURPX, SHARED_CHANNEL, 18, 69)));
        CarrierRateService service = new CarrierRateService(repo);

        // Medio kilo: 18 de registro + la mitad del precio por kilo.
        assertThat(service.freightRmb(YUN, SHARED_CHANNEL, "ES", 500)).contains(new BigDecimal("55.00"));
        assertThat(service.freightRmb(FOURPX, SHARED_CHANNEL, "ES", 500)).contains(new BigDecimal("52.50"));
    }

    @Test
    @DisplayName("los canales de un transportista no aparecen en la lista del otro")
    void channelsAreNotMixed() {
        CarrierRateRepository repo = mock(CarrierRateRepository.class);
        when(repo.findByActiveTrue())
                .thenReturn(List.of(rate(YUN, "FZZXR", 18, 69), rate(FOURPX, SHARED_CHANNEL, 18, 69)));
        CarrierRateService service = new CarrierRateService(repo);

        assertThat(service.channelsOf(YUN, "ES")).containsExactly("FZZXR");
        assertThat(service.channelsOf(FOURPX, "ES")).containsExactly(SHARED_CHANNEL);
    }

    @Test
    @DisplayName("preguntar por un transportista que no tiene tarifa medida devuelve vacío, no la del otro")
    void withoutOwnRateTheNeighborsIsNotBorrowed() {
        CarrierRateRepository repo = mock(CarrierRateRepository.class);
        when(repo.findByActiveTrue()).thenReturn(List.of(rate(YUN, SHARED_CHANNEL, 18, 74)));
        CarrierRateService service = new CarrierRateService(repo);

        assertThat(service.freightRmb(FOURPX, SHARED_CHANNEL, "ES", 500))
                .as("devolver aquí la tarifa de YunExpress sería cobrar un porte y pagar otro").isEmpty();
    }

    // ── Límites por canal ────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("el límite de bulto se resuelve por transportista, canal y país")
    void theParcelLimitBelongsToOneCarrier() {
        CarrierChannelLimitRepository repo = mock(CarrierChannelLimitRepository.class);
        lenient().when(repo.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(eq(YUN),
                eq(SHARED_CHANNEL), eq("ES"))).thenReturn(Optional.of(limit(YUN, 30_000)));
        lenient().when(repo.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(eq(FOURPX),
                eq(SHARED_CHANNEL), eq("ES"))).thenReturn(Optional.of(limit(FOURPX, 2_000)));
        CarrierChannelLimitService service = new CarrierChannelLimitService(repo,
                org.mockito.Mockito.mock(CarrierShippingZoneRepository.class));

        ChannelLimit fromYun = service.resolve(YUN, SHARED_CHANNEL, "ES");
        ChannelLimit fromFourPx = service.resolve(FOURPX, SHARED_CHANNEL, "ES");

        assertThat(fromYun.maxWeightGrams()).isEqualTo(30_000);
        assertThat(fromYun.source()).isEqualTo(LimitSource.EXACT);
        // Y aquí está el dinero: de ese tope depende en cuántos bultos se parte el pedido, y cada bulto
        // son 3 EUR de arancel en la UE. Coger el tope del otro transportista parte de más o de menos.
        assertThat(fromFourPx.maxWeightGrams()).isEqualTo(2_000);
    }

    @Test
    @DisplayName("sin canal elegido el transportista no interviene: se cae a la configuración global")
    void withoutChannelTheCarrierDoesNotIntervene() {
        CarrierChannelLimitRepository repo = mock(CarrierChannelLimitRepository.class);
        CarrierChannelLimitService service = new CarrierChannelLimitService(repo,
                org.mockito.Mockito.mock(CarrierShippingZoneRepository.class));

        ChannelLimit withoutChannel = service.resolve(FOURPX, null, "ES");

        assertThat(withoutChannel.source()).isEqualTo(LimitSource.GLOBAL);
    }

    // ── Cobertura ────────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("un destino que SOLO cubre el segundo transportista sí se puede enviar")
    void oneReachingIsEnough() {
        FulfillmentRouter router = router(coverage(YUN, "ES"), coverage(FOURPX, "KE"));

        assertThat(router.anyReaches("KE"))
                .as("Kenia la cubre solo 4PX; preguntando al primario se perdía la venta en silencio").isTrue();
        assertThat(router.anyReaches("ES")).isTrue();
        assertThat(router.anyReaches("CU")).isFalse();
    }

    @Test
    @DisplayName("los países cubiertos son la UNIÓN, sin repetir y ordenados por nombre")
    void coverageIsTheUnion() {
        ShippingCarrier yun = mock(ShippingCarrier.class);
        ShippingCarrier fourpx = mock(ShippingCarrier.class);
        lenient().when(yun.supportedCountries())
                .thenReturn(List.of(new SupportedCountry("ES", "España"), new SupportedCountry("TR", "Turquía")));
        lenient().when(fourpx.supportedCountries())
                .thenReturn(List.of(new SupportedCountry("ES", "España"), new SupportedCountry("KE", "Kenia")));

        List<SupportedCountry> countries = new FulfillmentRouter(List.of(yun, fourpx),
                new CarrierEligibilityService(TestContract.withTheContractedLines()), 5).coveredCountries();

        assertThat(countries).extracting(SupportedCountry::countryCode).containsExactly("ES", "KE", "TR");
    }

    // ── Arnés ────────────────────────────────────────────────────────────────────────────────────

    private static CarrierRateEntity rate(String carrier, String channel, double record, double pricePerKg) {
        CarrierRateEntity t = CarrierRateEntity.builder().carrier(carrier).channelCode(channel).countryCode("ES")
                .upToGrams(2_000).registrationRmb(BigDecimal.valueOf(record))
                .pricePerKgRmb(BigDecimal.valueOf(pricePerKg)).minGrams(0).deviationRmb(BigDecimal.ZERO).minDays(6)
                .maxDays(12).channelName(channel).active(true).build();
        t.setMeasuredAt(Instant.now());
        return t;
    }

    private static CarrierChannelLimitEntity limit(String carrier, int maxGrams) {
        CarrierChannelLimitEntity e = CarrierChannelLimitEntity.builder().carrier(carrier).channelCode(SHARED_CHANNEL)
                .countryCode("ES").maxWeightGrams(maxGrams).volumetricDivisor(8_000).minBillableGrams(0)
                .singleParcelOnly(false).active(true).build();
        return e;
    }

    /** Un transportista que solo cubre ese país y que cotiza cualquier cosa. */
    private static ShippingCarrier coverage(String name, String country) {
        ShippingCarrier t = mock(ShippingCarrier.class);
        lenient().when(t.name()).thenReturn(name);
        lenient().when(t.isSupported(eq(country))).thenReturn(true);
        lenient().when(t.supportedCountries()).thenReturn(List.of(new SupportedCountry(country, country)));
        lenient().when(t.quote(eq(country), any(ShippingCarrier.ParcelSpec.class)))
                .thenReturn(ShippingQuote.unsupported(country));
        return t;
    }

    private static FulfillmentRouter router(ShippingCarrier... ts) {
        return new FulfillmentRouter(List.of(ts), new CarrierEligibilityService(TestContract.withTheContractedLines()),
                5);
    }
}
