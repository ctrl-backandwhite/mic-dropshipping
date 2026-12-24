package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierRateRepository;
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
    private static final String NOMBRE_YUN = "YUNEXPRESS";

    private CarrierRateRepository repository;
    private CarrierRateService servicio;

    /** La tarifa real de España el 16-oct-2026. */
    private static CarrierRateEntity tarifa(String canal, double registro, double precioKg, int minGramos) {
        CarrierRateEntity t = CarrierRateEntity.builder().carrier(NOMBRE_YUN).channelCode(canal).countryCode("ES")
                .hastaGramos(2_000).registroRmb(BigDecimal.valueOf(registro)).precioRmbKg(BigDecimal.valueOf(precioKg))
                .minGramos(minGramos).desvioRmb(BigDecimal.ZERO).diasMin(4).diasMax(14).nombreCanal(canal).activo(true)
                .build();
        t.setMedidoEn(Instant.now());
        return t;
    }

    @BeforeEach
    void preparaLaTarifaDeEspana() {
        repository = mock(CarrierRateRepository.class);
        when(repository.findByActivoTrue()).thenReturn(List.of(tarifa("FZZXR", 18, 69, 0), tarifa("THPHR", 18, 74, 0),
                tarifa("THZXR", 18, 99, 0), tarifa("ZBZXRPH", 23, 110, 100), tarifa("DHZXRPH", 62, 115, 100)));
        servicio = new CarrierRateService(repository);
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
    void reproduceLaTarifaReal(String canal, int gramos, String esperado) {
        assertThat(servicio.fleteRmb(NOMBRE_YUN, canal, "ES", gramos)).contains(new BigDecimal(esperado));
    }

    @ParameterizedTest(name = "ZBZXRPH a {0} g sigue costando 34,00")
    @CsvSource({"1", "10", "50", "100"})
    @DisplayName("el mínimo facturable cobra igual por debajo de su umbral")
    void respetaElMinimoFacturable(int gramos) {
        // Sin esto, 10 g saldrían a 24,10 y el transportista cobraría 34,00: diez euros de diferencia
        // cada cien envíos, en el canal que justamente se usa para los bultos medianos.
        assertThat(servicio.fleteRmb(NOMBRE_YUN, "ZBZXRPH", "ES", gramos)).contains(new BigDecimal("34.00"));
    }

    @Test
    @DisplayName("pasado el mínimo, vuelve a mandar la recta")
    void superadoElMinimoMandaLaRecta() {
        assertThat(servicio.fleteRmb(NOMBRE_YUN, "ZBZXRPH", "ES", 200)).contains(new BigDecimal("45.00"));
    }

    @Test
    @DisplayName("un bulto de peso cero se cobra como uno de un gramo, no como gratis")
    void elPesoCeroNoEsGratis() {
        assertThat(servicio.fleteRmb(NOMBRE_YUN, "FZZXR", "ES", 0)).contains(new BigDecimal("18.07"));
    }

    // ------------------------------------------------------------------ lo que no se sabe

    @Test
    @DisplayName("sin tarifa medida se responde VACÍO, que no es lo mismo que gratis")
    void sinTarifaNoSeInventa() {
        assertThat(servicio.fleteRmb(NOMBRE_YUN, "FZZXR", "JP", 500)).isEmpty();
        assertThat(servicio.fleteRmb(NOMBRE_YUN, "NO_EXISTE", "ES", 500)).isEmpty();
        assertThat(servicio.deDestino(NOMBRE_YUN, "JP")).isEmpty();
    }

    @ParameterizedTest(name = "canal o país en blanco: [{0}] [{1}]")
    @CsvSource(value = {"'',ES", "FZZXR,''", "NULO,ES", "FZZXR,NULO"}, nullValues = "NULO")
    @DisplayName("sin canal o sin país no hay tarifa, y no se revienta")
    void canalOPaisVacio(String canal, String pais) {
        assertThat(servicio.fleteRmb(NOMBRE_YUN, canal, pais, 500)).isEmpty();
    }

    @Test
    @DisplayName("el país y el canal se comparan sin distinguir mayúsculas")
    void comparaSinMayusculas() {
        assertThat(servicio.fleteRmb(NOMBRE_YUN, "fzzxr", "es", 500)).contains(new BigDecimal("52.50"));
    }

    @Test
    @DisplayName("si la base falla, se sigue respondiendo con lo que hubiera en memoria")
    void laBaseCaidaNoTumbaLaCotizacion() {
        servicio.fleteRmb(NOMBRE_YUN, "FZZXR", "ES", 500); // llena la caché
        when(repository.findByActivoTrue()).thenThrow(new IllegalStateException("base caída"));
        servicio.invalida();

        assertThat(servicio.fleteRmb(NOMBRE_YUN, "FZZXR", "ES", 500))
                .as("una tarifa de hace un rato vale mucho más que ninguna").isEmpty();
    }

    // ------------------------------------------------------------------ tarifas viejas

    @Test
    @DisplayName("una tarifa sin refrescar en diez horas se denuncia como vieja")
    void denunciaLasTarifasViejas() {
        CarrierRateEntity rancia = tarifa("FZZXR", 18, 69, 0);
        rancia.setMedidoEn(Instant.now().minus(11, ChronoUnit.HOURS));
        when(repository.findByActivoTrue()).thenReturn(List.of(rancia));

        assertThat(servicio.lasQueEstanViejas()).hasSize(1);
    }

    @Test
    @DisplayName("con el cron al día no se denuncia ninguna")
    void conElCronAlDiaNoHayViejas() {
        assertThat(servicio.lasQueEstanViejas()).isEmpty();
    }

    @Test
    @DisplayName("una tarifa remedida con el MISMO precio no cuenta como vieja")
    void remedirConElMismoPrecioNoLaEnvejece() {
        // El caso real: el cron corría cada tres horas y la tabla decía que llevaba dos días sin
        // refrescarse. `updatedAt` solo cambia cuando cambia un campo, y Hibernate no emite UPDATE
        // si la medición sale idéntica — así que miles de filas recién medidas salían caducadas.
        CarrierRateEntity reciente = tarifa("FZZXR", 18, 69, 0);
        reciente.setUpdatedAt(Instant.now().minus(48, ChronoUnit.HOURS));
        reciente.setMedidoEn(Instant.now());
        when(repository.findByActivoTrue()).thenReturn(List.of(reciente));

        assertThat(servicio.lasQueEstanViejas()).isEmpty();
    }

    @Test
    @DisplayName("una tarifa sin fecha cuenta como vieja: no se sabe de cuándo es")
    void sinFechaCuentaComoVieja() {
        CarrierRateEntity sinFecha = tarifa("FZZXR", 18, 69, 0);
        sinFecha.setMedidoEn(null);
        when(repository.findByActivoTrue()).thenReturn(List.of(sinFecha));

        assertThat(servicio.lasQueEstanViejas()).hasSize(1);
    }

    // ------------------------------------------------------------------ el tramo

    @Test
    @DisplayName("un peso por encima del tramo medido no tiene tarifa")
    void porEncimaDelTramoNoHayTarifa() {
        // El tramo llega a 2 kg porque el contrato no admite más por bulto. Devolver el precio de la
        // recta extrapolado sería inventarse una tarifa que el transportista no ha dado.
        assertThat(servicio.fleteRmb(NOMBRE_YUN, "FZZXR", "ES", 2_500)).isEmpty();
    }

    @Test
    @DisplayName("de destino devuelve todos los canales de ese país, para cotizarlos de una vez")
    void deDestinoDevuelveTodosLosCanales() {
        assertThat(servicio.deDestino(NOMBRE_YUN, "ES")).hasSize(5);
    }

    // ------------------------------------------------------------------ un canal, una opción

    @Test
    @DisplayName("un canal con muchos TRAMOS sigue siendo UN canal")
    void losTramosNoMultiplicanElCanal() {
        // Cada canal tiene dieciséis tramos guardados. Quien cotiza recorre los CANALES, no las
        // filas: confundirlos ofrecería el mismo envío dieciséis veces en el checkout.
        List<CarrierRateEntity> tramos = new ArrayList<>();
        for (int hasta : new int[]{10, 50, 100, 200, 500, 1_000, 2_000}) {
            CarrierRateEntity t = tarifa("FZZXR", 18, 69, 0);
            t.setHastaGramos(hasta);
            tramos.add(t);
        }
        when(repository.findByActivoTrue()).thenReturn(tramos);
        servicio.invalida();

        assertThat(servicio.canalesDe(NOMBRE_YUN, "ES")).containsExactly("FZZXR");
        assertThat(servicio.tramosDe(NOMBRE_YUN, "ES", "FZZXR")).hasSize(7);
    }

    @Test
    @DisplayName("los tramos salen ORDENADOS por techo, aunque la base los devuelva barajados")
    void losTramosSalenOrdenados() {
        List<CarrierRateEntity> desordenados = new ArrayList<>();
        for (int hasta : new int[]{2_000, 10, 500, 100}) {
            CarrierRateEntity t = tarifa("FZZXR", 18, 69, 0);
            t.setHastaGramos(hasta);
            desordenados.add(t);
        }
        when(repository.findByActivoTrue()).thenReturn(desordenados);
        servicio.invalida();

        // Se ordenan al cargar y no al consultar: la tabla son miles de filas y se lee miles de veces
        // entre refresco y refresco. Si llegaran sin ordenar, «el primero que cubre el peso» sería
        // cualquiera, y se cobraría el tramo equivocado.
        assertThat(servicio.tramosDe(NOMBRE_YUN, "ES", "FZZXR")).extracting(CarrierRateEntity::getHastaGramos)
                .containsExactly(10, 100, 500, 2_000);
    }

    @Test
    @DisplayName("sin canal o sin país, no hay tramos y no se revienta")
    void tramosSinCanalOSinPais() {
        assertThat(servicio.tramosDe(NOMBRE_YUN, "ES", "")).isEmpty();
        assertThat(servicio.tramosDe(NOMBRE_YUN, "", "FZZXR")).isEmpty();
        assertThat(servicio.canalesDe(NOMBRE_YUN, null)).isEmpty();
    }

    // ------------------------------------------------------------------ lo que cabe por el mismo precio

    @ParameterizedTest(name = "de {0} g caben {1} más sin pagar otro escalón")
    @CsvSource({"70, 30", "100, 0", "101, 99", "160, 40"})
    @DisplayName("donde se tarifa a escalones de 100 g, dice cuánto falta para el siguiente")
    void loQueFaltaParaElEscalon(int gramos, int esperado) {
        CarrierRateEntity emiratos = tarifa("THPHR", 18, 74, 0);
        emiratos.setCountryCode("AE");
        emiratos.setEscalonGramos(100);
        when(repository.findByActivoTrue()).thenReturn(List.of(emiratos));
        servicio.invalida();

        assertThat(servicio.gramosAlMismoPrecio(NOMBRE_YUN, "THPHR", "AE", gramos)).isEqualTo(esperado);
    }

    @Test
    @DisplayName("bajo el mínimo facturable, lo que falta hasta él también es gratis")
    void hastaElMinimoFacturableNoSePagaMas() {
        assertThat(servicio.gramosAlMismoPrecio(NOMBRE_YUN, "ZBZXRPH", "ES", 40)).isEqualTo(60);
    }

    @Test
    @DisplayName("en España cada gramo cuenta: no se promete sitio gratis")
    void enUnaRectaNoHayEscalon() {
        assertThat(servicio.gramosAlMismoPrecio(NOMBRE_YUN, "THPHR", "ES", 70)).isZero();
        assertThat(servicio.gramosAlMismoPrecio(NOMBRE_YUN, "THPHR", "JP", 70)).as("sin tarifa medida").isZero();
    }
}
