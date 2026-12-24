package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierRateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Cuánto cuesta un bulto según la tarifa guardada.
 *
 * <p>Los números de aquí NO son inventados: salen de medir España contra {@code price-trial} el
 * 16-oct-2026 con 21 pesos entre 10 g y 20 kg. Si esta clase deja de reproducirlos, el escaparate
 * cobra un envío que no es el del transportista — que es exactamente lo que pasó cuando el peso
 * facturable se calculaba con un divisor que no era de ningún canal.
 */
class CarrierRateServiceTest {

    /** El nombre con el que YunExpress se identifica como transportista. */
    private static final String YUN_NAME = "YUNEXPRESS";

    private CarrierRateRepository repository;
    private CarrierRateService service;

    /** La tarifa real de España el 16-oct-2026. */
    private static CarrierRateEntity rate(String channel, double record, double pricePerKg, int minGrams) {
        CarrierRateEntity t = CarrierRateEntity.builder().carrier(YUN_NAME).channelCode(channel).countryCode("ES")
                .upToGrams(2_000).registrationRmb(BigDecimal.valueOf(record))
                .pricePerKgRmb(BigDecimal.valueOf(pricePerKg)).minGrams(minGrams).deviationRmb(BigDecimal.ZERO)
                .minDays(4).maxDays(14).channelName(channel).active(true).build();
        t.setMeasuredAt(Instant.now());
        return t;
    }

    @BeforeEach
    void prepareTheSpainRate() {
        repository = mock(CarrierRateRepository.class);
        when(repository.findByActiveTrue()).thenReturn(List.of(rate("FZZXR", 18, 69, 0), rate("THPHR", 18, 74, 0),
                rate("THZXR", 18, 99, 0), rate("ZBZXRPH", 23, 110, 100), rate("DHZXRPH", 62, 115, 100)));
        service = new CarrierRateService(repository);
    }

    // ------------------------------------------------------------------ la recta

    @ParameterizedTest(name = "{0} a {1} g = {2} RMB")
    @CsvSource({
            // Medidos uno a uno contra el transportista. La columna de la derecha es lo que cotizó.
            "FZZXR,   10, 18.69", "FZZXR,  500, 52.50", "FZZXR, 1000, 87.00", "FZZXR, 2000, 156.00",
            "THPHR,   10, 18.74", "THPHR,  500, 55.00", "THPHR, 2000, 166.00", "THZXR,   10, 18.99",
            "THZXR,  500, 67.50", "THZXR, 2000, 216.00",
            // Y el caso que destapó todo: el par de zapatillas, 936 g por la línea de ropa.
            "FZZXR,  936, 82.58",})
    @DisplayName("el importe reproduce al céntimo lo que cotiza el transportista")
    void reproducesTheRealRate(String channel, int grams, String expected) {
        assertThat(service.freightRmb(YUN_NAME, channel, "ES", grams)).contains(new BigDecimal(expected));
    }

    @ParameterizedTest(name = "ZBZXRPH a {0} g sigue costando 34,00")
    @CsvSource({"1", "10", "50", "100"})
    @DisplayName("el mínimo facturable cobra igual por debajo de su umbral")
    void respectsTheBillableMinimum(int grams) {
        // Sin esto, 10 g saldrían a 24,10 y el transportista cobraría 34,00: diez euros de diferencia
        // cada cien envíos, en el canal que justamente se usa para los bultos medianos.
        assertThat(service.freightRmb(YUN_NAME, "ZBZXRPH", "ES", grams)).contains(new BigDecimal("34.00"));
    }

    @Test
    @DisplayName("pasado el mínimo, vuelve a mandar la recta")
    void pastTheMinimumTheStraightLineRules() {
        assertThat(service.freightRmb(YUN_NAME, "ZBZXRPH", "ES", 200)).contains(new BigDecimal("45.00"));
    }

    @Test
    @DisplayName("un bulto de peso cero se cobra como uno de un gramo, no como gratis")
    void zeroWeightIsNotFree() {
        assertThat(service.freightRmb(YUN_NAME, "FZZXR", "ES", 0)).contains(new BigDecimal("18.07"));
    }

    // ------------------------------------------------------------------ lo que no se sabe

    @Test
    @DisplayName("sin tarifa medida se responde VACÍO, que no es lo mismo que gratis")
    void withoutRateNothingIsMadeUp() {
        assertThat(service.freightRmb(YUN_NAME, "FZZXR", "JP", 500)).isEmpty();
        assertThat(service.freightRmb(YUN_NAME, "NO_EXISTE", "ES", 500)).isEmpty();
        assertThat(service.ofDestination(YUN_NAME, "JP")).isEmpty();
    }

    @ParameterizedTest(name = "canal o país en blanco: [{0}] [{1}]")
    @CsvSource(value = {"'',ES", "FZZXR,''", "NULO,ES", "FZZXR,NULO"}, nullValues = "NULO")
    @DisplayName("sin canal o sin país no hay tarifa, y no se revienta")
    void emptyChannelOrCountry(String channel, String country) {
        assertThat(service.freightRmb(YUN_NAME, channel, country, 500)).isEmpty();
    }

    @Test
    @DisplayName("el país y el canal se comparan sin distinguir mayúsculas")
    void comparesCaseInsensitively() {
        assertThat(service.freightRmb(YUN_NAME, "fzzxr", "es", 500)).contains(new BigDecimal("52.50"));
    }

    @Test
    @DisplayName("si la base falla, se sigue respondiendo con lo que hubiera en memoria")
    void aDownDatabaseDoesNotBreakTheQuote() {
        service.freightRmb(YUN_NAME, "FZZXR", "ES", 500); // llena la caché
        when(repository.findByActiveTrue()).thenThrow(new IllegalStateException("base caída"));
        service.invalidate();

        assertThat(service.freightRmb(YUN_NAME, "FZZXR", "ES", 500))
                .as("una tarifa de hace un rato vale mucho más que ninguna").isEmpty();
    }

    // ------------------------------------------------------------------ tarifas viejas

    @Test
    @DisplayName("una tarifa sin refrescar en diez horas se denuncia como vieja")
    void reportsStaleRates() {
        CarrierRateEntity stale = rate("FZZXR", 18, 69, 0);
        stale.setMeasuredAt(Instant.now().minus(11, ChronoUnit.HOURS));
        when(repository.findByActiveTrue()).thenReturn(List.of(stale));

        assertThat(service.staleOnes()).hasSize(1);
    }

    @Test
    @DisplayName("con el cron al día no se denuncia ninguna")
    void withTheCronUpToDateNothingIsStale() {
        assertThat(service.staleOnes()).isEmpty();
    }

    @Test
    @DisplayName("una tarifa remedida con el MISMO precio no cuenta como vieja")
    void remeasuringAtTheSamePriceDoesNotAgeIt() {
        // El caso real: el cron corría cada tres horas y la tabla decía que llevaba dos días sin
        // refrescarse. `updatedAt` solo cambia cuando cambia un campo, y Hibernate no emite UPDATE
        // si la medición sale idéntica — así que miles de filas recién medidas salían caducadas.
        CarrierRateEntity recent = rate("FZZXR", 18, 69, 0);
        recent.setUpdatedAt(Instant.now().minus(48, ChronoUnit.HOURS));
        recent.setMeasuredAt(Instant.now());
        when(repository.findByActiveTrue()).thenReturn(List.of(recent));

        assertThat(service.staleOnes()).isEmpty();
    }

    @Test
    @DisplayName("una tarifa sin fecha cuenta como vieja: no se sabe de cuándo es")
    void withoutDateItCountsAsStale() {
        CarrierRateEntity noDate = rate("FZZXR", 18, 69, 0);
        noDate.setMeasuredAt(null);
        when(repository.findByActiveTrue()).thenReturn(List.of(noDate));

        assertThat(service.staleOnes()).hasSize(1);
    }

    // ------------------------------------------------------------------ el tramo

    @Test
    @DisplayName("un peso por encima del tramo medido no tiene tarifa")
    void aboveTheTierThereIsNoRate() {
        // El tramo llega a 2 kg porque el contrato no admite más por bulto. Devolver el precio de la
        // recta extrapolado sería inventarse una tarifa que el transportista no ha dado.
        assertThat(service.freightRmb(YUN_NAME, "FZZXR", "ES", 2_500)).isEmpty();
    }

    @Test
    @DisplayName("de destino devuelve todos los canales de ese país, para cotizarlos de una vez")
    void forDestinationReturnsAllChannels() {
        assertThat(service.ofDestination(YUN_NAME, "ES")).hasSize(5);
    }

    // ------------------------------------------------------------------ un canal, una opción

    @Test
    @DisplayName("un canal con muchos TRAMOS sigue siendo UN canal")
    void tiersDoNotMultiplyTheChannel() {
        // Cada canal tiene dieciséis tramos guardados. Quien cotiza recorre los CANALES, no las
        // filas: confundirlos ofrecería el mismo envío dieciséis veces en el checkout.
        List<CarrierRateEntity> tiers = new ArrayList<>();
        for (int until : new int[]{10, 50, 100, 200, 500, 1_000, 2_000}) {
            CarrierRateEntity t = rate("FZZXR", 18, 69, 0);
            t.setUpToGrams(until);
            tiers.add(t);
        }
        when(repository.findByActiveTrue()).thenReturn(tiers);
        service.invalidate();

        assertThat(service.channelsOf(YUN_NAME, "ES")).containsExactly("FZZXR");
        assertThat(service.tiersOf(YUN_NAME, "ES", "FZZXR")).hasSize(7);
    }

    @Test
    @DisplayName("los tramos salen ORDENADOS por techo, aunque la base los devuelva barajados")
    void tiersComeOutSorted() {
        List<CarrierRateEntity> unordered = new ArrayList<>();
        for (int until : new int[]{2_000, 10, 500, 100}) {
            CarrierRateEntity t = rate("FZZXR", 18, 69, 0);
            t.setUpToGrams(until);
            unordered.add(t);
        }
        when(repository.findByActiveTrue()).thenReturn(unordered);
        service.invalidate();

        // Se ordenan al cargar y no al consultar: la tabla son miles de filas y se lee miles de veces
        // entre refresco y refresco. Si llegaran sin ordenar, «el primero que cubre el peso» sería
        // cualquiera, y se cobraría el tramo equivocado.
        assertThat(service.tiersOf(YUN_NAME, "ES", "FZZXR")).extracting(CarrierRateEntity::getUpToGrams)
                .containsExactly(10, 100, 500, 2_000);
    }

    @Test
    @DisplayName("sin canal o sin país, no hay tramos y no se revienta")
    void tiersWithoutChannelOrCountry() {
        assertThat(service.tiersOf(YUN_NAME, "ES", "")).isEmpty();
        assertThat(service.tiersOf(YUN_NAME, "", "FZZXR")).isEmpty();
        assertThat(service.channelsOf(YUN_NAME, null)).isEmpty();
    }

    // ------------------------------------------------------------------ lo que cabe por el mismo precio

    @ParameterizedTest(name = "de {0} g caben {1} más sin pagar otro escalón")
    @CsvSource({"70, 30", "100, 0", "101, 99", "160, 40"})
    @DisplayName("donde se tarifa a escalones de 100 g, dice cuánto falta para el siguiente")
    void whatIsLeftUntilTheStep(int grams, int expected) {
        CarrierRateEntity emirates = rate("THPHR", 18, 74, 0);
        emirates.setCountryCode("AE");
        emirates.setStepGrams(100);
        when(repository.findByActiveTrue()).thenReturn(List.of(emirates));
        service.invalidate();

        assertThat(service.gramsAtSamePrice(YUN_NAME, "THPHR", "AE", grams)).isEqualTo(expected);
    }

    @Test
    @DisplayName("bajo el mínimo facturable, lo que falta hasta él también es gratis")
    void upToTheBillableMinimumNothingMoreIsPaid() {
        assertThat(service.gramsAtSamePrice(YUN_NAME, "ZBZXRPH", "ES", 40)).isEqualTo(60);
    }

    @Test
    @DisplayName("en España cada gramo cuenta: no se promete sitio gratis")
    void aStraightLineHasNoStep() {
        assertThat(service.gramsAtSamePrice(YUN_NAME, "THPHR", "ES", 70)).isZero();
        assertThat(service.gramsAtSamePrice(YUN_NAME, "THPHR", "JP", 70)).as("sin tarifa medida").isZero();
    }
}
