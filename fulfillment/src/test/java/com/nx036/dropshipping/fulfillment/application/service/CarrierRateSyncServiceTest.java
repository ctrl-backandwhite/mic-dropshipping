package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.Poll;
import com.nx036.dropshipping.shipping.application.service.CarrierRateService;
import com.nx036.dropshipping.shipping.application.service.CarrierRateSyncService;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierRateRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Partir la tarifa de un canal en tramos a partir de los sondeos.
 *
 * <p>Lo que de verdad hay que garantizar no es qué número sale en cada columna, sino una propiedad:
 * <b>los tramos guardados tienen que devolver EXACTAMENTE lo que cotizó el transportista</b> en cada
 * peso medido. Casi todas las pruebas de aquí comprueban eso, porque es lo único que impide cobrar un
 * envío plausible y equivocado.
 *
 * <p>Y hace falta porque la tarifa <b>no es una sola recta en todos los destinos</b>: medido el
 * 16-oct-2026, España y Alemania sí, pero Suecia, Polonia, Israel, Francia, Países Bajos y Suiza
 * cambian de precio por kilo en los primeros cientos de gramos. Con una sola recta los desvíos
 * llegaban a 4,85 RMB por envío, siempre cobrando de menos.
 */
class CarrierRateSyncServiceTest {

    /** Los mismos pesos que sondea el servicio. */
    private static final int[] POLLS = {1, 10, 50, 100, 120, 150, 160, 200, 210, 220, 240, 250, 300, 350, 400, 450, 460,
            500, 600, 650, 700, 750, 800, 900, 1_000, 1_100, 1_200, 1_300, 1_400, 1_500, 1_600, 1_700, 1_800, 1_900,
            2_000, 2_010, 2_100, 2_500, 3_000, 4_000, 5_000, 5_010, 5_100, 7_500, 10_500};

    private FulfillmentProvider carrier;
    private CarrierRateRepository rateRepository;
    private CarrierRateService rateService;
    private CarrierRateSyncService synchronizer;

    /** Se levanta en cuanto alguien pide una transacción. Es lo que mide la prueba del orden. */
    private final AtomicBoolean openTransaction = new AtomicBoolean(false);

    @BeforeEach
    void prepareTheSynchronizer() {
        carrier = mock(FulfillmentProvider.class);
        when(carrier.name()).thenReturn("YUNEXPRESS");
        when(carrier.isSupported(anyString())).thenReturn(true);
        rateRepository = mock(CarrierRateRepository.class);
        rateService = mock(CarrierRateService.class);
        openTransaction.set(false);
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(i -> {
            openTransaction.set(true);
            return mock(TransactionStatus.class);
        });
        synchronizer = new CarrierRateSyncService(List.of(carrier), mock(CarrierShippingZoneRepository.class),
                rateRepository, rateService, manager);
        when(rateRepository.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndUpToGrams(
                anyString(), anyString(), anyString(), anyInt())).thenReturn(Optional.empty());
        when(rateRepository.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    /** Hace que el transportista cotice ese canal según la función de precio que se le pase. */
    private void quotes(String channel, IntFunction<Double> priceOf) {
        for (int g : POLLS) {
            Map<String, Poll> reply = new LinkedHashMap<>();
            reply.put(channel, new Poll(BigDecimal.valueOf(priceOf.apply(g)).setScale(2, RoundingMode.HALF_UP),
                    "Canal " + channel, 4, 14));
            when(carrier.probeRateRmb("ES", g)).thenReturn(reply);
        }
    }

    /** Una recta de toda la vida: registro + precio por kilo. */
    private static IntFunction<Double> straightLine(double record, double pricePerKg) {
        return g -> record + pricePerKg * g / 1000.0;
    }

    private List<CarrierRateEntity> savedRows() {
        ArgumentCaptor<CarrierRateEntity> captor = ArgumentCaptor.forClass(CarrierRateEntity.class);
        verify(rateRepository, atLeastOnce()).save(captor.capture());
        return captor.getAllValues();
    }

    /**
     * Lo que cobraría la tabla guardada por ese peso, calculado como lo hace {@link CarrierRateService}:
     * primero se sube el peso a su peldaño —si el canal escalona— y después se aplica la recta del
     * tramo. El orden importa: al revés, un canal en escalera se cotiza por debajo.
     */
    private BigDecimal accordingToTheTable(List<CarrierRateEntity> tiers, int grams) {
        CarrierRateEntity tier = tiers.stream().sorted(Comparator.comparingInt(CarrierRateEntity::getUpToGrams))
                .filter(t -> grams <= t.getUpToGrams()).findFirst().orElseThrow();
        int step = tier.getStepGrams();
        int billables = step > 0 ? ((grams + step - 1) / step) * step : grams;
        return tier.getRegistrationRmb()
                .add(tier.getPricePerKgRmb().multiply(
                        BigDecimal.valueOf(billables).divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP)))
                .setScale(2, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------- la propiedad que importa

    @Test
    @DisplayName("con una tarifa que SÍ es una recta, los tramos la reproducen al céntimo")
    void reproducesAStraightLine() {
        quotes("FZZXR", straightLine(18, 69)); // la línea de ropa a España

        synchronizer.refreshDestination("ES");

        List<CarrierRateEntity> tiers = savedRows();
        for (int g : POLLS) {
            assertThat(accordingToTheTable(tiers, g)).as("a %d g", g)
                    .isEqualByComparingTo(BigDecimal.valueOf(18 + 69.0 * g / 1000).setScale(2, RoundingMode.HALF_UP));
        }
    }

    @Test
    @DisplayName("con una tarifa de pendiente VARIABLE también, que es para lo que están los tramos")
    void reproducesABrokenLineRate() {
        // Este es el caso de Suecia y compañía: caro al principio y más barato según sube el peso. Con
        // una sola recta, este canal se cobraba hasta 4,85 RMB por debajo de lo que pasa el carrier.
        IntFunction<Double> brokenLine = g -> g <= 200 ? 25 + 0.12 * g : 31 + 0.07 * g;
        quotes("THPHR", brokenLine);

        synchronizer.refreshDestination("ES");

        List<CarrierRateEntity> tiers = savedRows();
        for (int g : POLLS) {
            assertThat(accordingToTheTable(tiers, g)).as("a %d g", g)
                    .isEqualByComparingTo(BigDecimal.valueOf(brokenLine.apply(g)).setScale(2, RoundingMode.HALF_UP));
        }
    }

    @Test
    @DisplayName("un canal con mínimo facturable: por debajo del suelo se cobra el suelo")
    void respectsTheFloor() {
        // ZBZXRPH cobra igual de 1 a 100 g. El primer tramo lo recoge con pendiente cero; sin él, un
        // bulto de 10 g se cotizaría por debajo de lo que el transportista cobra.
        IntFunction<Double> withFloor = g -> 23 + 110 * Math.max(g, 100) / 1000.0;
        quotes("ZBZXRPH", withFloor);

        synchronizer.refreshDestination("ES");

        List<CarrierRateEntity> tiers = savedRows();
        assertThat(accordingToTheTable(tiers, 10)).isEqualByComparingTo("34.00");
        assertThat(accordingToTheTable(tiers, 1)).as("aún más ligero sigue pagando el suelo")
                .isEqualByComparingTo("34.00");
        assertThat(accordingToTheTable(tiers, 500)).isEqualByComparingTo("78.00");
    }

    @Test
    @DisplayName("el primer tramo va con pendiente CERO: es el suelo del canal, no una recta desde cero")
    void theFirstTierIsFlat() {
        quotes("FZZXR", straightLine(18, 69));

        synchronizer.refreshDestination("ES");

        CarrierRateEntity first = savedRows().stream().min(Comparator.comparingInt(CarrierRateEntity::getUpToGrams))
                .orElseThrow();
        assertThat(first.getUpToGrams()).isEqualTo(POLLS[0]);
        assertThat(first.getPricePerKgRmb()).isEqualByComparingTo("0.00");
        assertThat(first.getRegistrationRmb()).isEqualByComparingTo("18.07");
    }

    @Test
    @DisplayName("en un canal que ESCALONA, la tabla reproduce cualquier peldaño")
    void reproducesTheStaircase() {
        // Emiratos: 22 RMB y 7,30 por cada peldaño de 100 g, con el peso redondeado hacia arriba. Lo
        // delicado es que un sondeo de 1.250 g devuelve el precio de 1.300 —miente sobre su propio
        // peso—, y si ese punto entra en el ajuste la recta del tramo sale torcida: 1.100 g pasaba a
        // cotizarse en 103,76 cuando el carrier cobra 102,30.
        IntFunction<Double> ladder = g -> 22 + 7.30 * Math.ceil(g / 100.0);
        quotes("FZZXR", ladder);
        when(carrier.probeRateRmb("ES", 101)).thenReturn(Map.of("FZZXR",
                new Poll(BigDecimal.valueOf(ladder.apply(101)).setScale(2, RoundingMode.HALF_UP), "Ropa", 4, 14)));

        synchronizer.refreshDestination("ES");

        List<CarrierRateEntity> tiers = savedRows();
        assertThat(tiers).allSatisfy(t -> assertThat(t.getStepGrams()).isEqualTo(100));
        for (int g : new int[]{100, 1_000, 1_100, 1_200, 1_900, 2_000}) {
            assertThat(accordingToTheTable(tiers, g)).as("a %d g", g)
                    .isEqualByComparingTo(BigDecimal.valueOf(ladder.apply(g)).setScale(2, RoundingMode.HALF_UP));
        }
    }

    // ------------------------------------------------------------- forma de lo guardado

    @Test
    @DisplayName("se escribe un tramo por cada peso medido, y el último llega al tope del contrato")
    void oneTierPerMeasuredWeight() {
        quotes("FZZXR", straightLine(18, 69));

        assertThat(synchronizer.refreshDestination("ES")).isEqualTo(POLLS.length);

        assertThat(savedRows()).extracting(CarrierRateEntity::getUpToGrams)
                .containsExactlyInAnyOrderElementsOf(java.util.Arrays.stream(POLLS).boxed().toList());
    }

    @Test
    @DisplayName("el nombre y el plazo se guardan en todos los tramos, para no volver a preguntarlos")
    void storesNameAndDeliveryTime() {
        quotes("FZZXR", straightLine(18, 69));

        synchronizer.refreshDestination("ES");

        assertThat(savedRows()).allSatisfy(t -> {
            assertThat(t.getChannelName()).isEqualTo("Canal FZZXR");
            assertThat(t.getMinDays()).isEqualTo(4);
            assertThat(t.getMaxDays()).isEqualTo(14);
            assertThat(t.isActive()).isTrue();
            assertThat(t.getCountryCode()).isEqualTo("ES");
        });
    }

    @Test
    @DisplayName("el canal se guarda en mayúsculas aunque llegue en minúsculas")
    void normalizesTheChannel() {
        quotes("fzzxr", straightLine(18, 69));

        synchronizer.refreshDestination("ES");

        assertThat(savedRows()).allSatisfy(t -> assertThat(t.getChannelCode()).isEqualTo("FZZXR"));
    }

    @Test
    @DisplayName("varios canales del mismo destino se guardan cada uno con sus tramos")
    void severalChannelsAtOnce() {
        for (int g : POLLS) {
            Map<String, Poll> r = new LinkedHashMap<>();
            r.put("FZZXR", new Poll(BigDecimal.valueOf(18 + 69.0 * g / 1000).setScale(2, RoundingMode.HALF_UP), "Ropa",
                    4, 14));
            r.put("THPHR", new Poll(BigDecimal.valueOf(18 + 74.0 * g / 1000).setScale(2, RoundingMode.HALF_UP),
                    "General", 5, 25));
            when(carrier.probeRateRmb("ES", g)).thenReturn(r);
        }

        assertThat(synchronizer.refreshDestination("ES")).isEqualTo(2 * POLLS.length);

        assertThat(savedRows()).extracting(CarrierRateEntity::getChannelCode).containsOnly("FZZXR", "THPHR");
    }

    @Test
    @DisplayName("una fila que ya estaba se actualiza en vez de duplicarse")
    void updatesTheExistingRow() {
        CarrierRateEntity previousOne = CarrierRateEntity.builder().channelCode("FZZXR").countryCode("ES")
                .upToGrams(2_000).registrationRmb(BigDecimal.ONE).pricePerKgRmb(BigDecimal.ONE)
                .deviationRmb(BigDecimal.ZERO).active(false).build();
        when(rateRepository.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndUpToGrams(
                "YUNEXPRESS", "FZZXR", "ES", 2_000)).thenReturn(Optional.of(previousOne));
        quotes("FZZXR", straightLine(18, 69));

        synchronizer.refreshDestination("ES");

        assertThat(savedRows()).contains(previousOne);
        assertThat(previousOne.isActive()).as("medirla de nuevo la devuelve al servicio").isTrue();
        assertThat(previousOne.getPricePerKgRmb()).isEqualByComparingTo("69.00");
    }

    @Test
    @DisplayName("los importes se guardan con dos decimales, como los cobra el transportista")
    void twoDecimals() {
        quotes("THZXR", straightLine(18, 99));

        synchronizer.refreshDestination("ES");

        assertThat(savedRows()).allSatisfy(t -> {
            assertThat(t.getRegistrationRmb().scale()).isEqualTo(2);
            assertThat(t.getPricePerKgRmb().scale()).isEqualTo(2);
        });
    }

    // ------------------------------------------------------------- el escalón

    @Test
    @DisplayName("un canal que tarifa en ESCALERA se detecta y se guarda su escalón")
    void detectsTheStep() {
        // Emiratos con la línea de ropa: 110 y 200 g cuestan lo mismo porque redondea a 100 g. Sin
        // detectarlo, un bulto de 150 g se cotizaba 3,65 RMB por debajo de lo que pasa el carrier.
        quotes("FZZXR", straightLine(22, 73));
        when(carrier.probeRateRmb("ES", 101))
                .thenReturn(Map.of("FZZXR", new Poll(new BigDecimal("36.60"), "Ropa", 4, 14)));
        when(carrier.probeRateRmb("ES", 200))
                .thenReturn(Map.of("FZZXR", new Poll(new BigDecimal("36.60"), "Ropa", 4, 14)));

        synchronizer.refreshDestination("ES");

        assertThat(savedRows()).allSatisfy(t -> assertThat(t.getStepGrams()).isEqualTo(100));
    }

    @Test
    @DisplayName("un canal que cotiza de forma continua se queda SIN escalón")
    void noStepWhenItIsContinuous() {
        // Es el caso de la mayoría —España, Alemania, Suecia, Francia, EE.UU.—, y por eso inventarle
        // un escalón a todos habría cobrado de más justo donde ahora se cobra bien.
        quotes("FZZXR", straightLine(18, 69));
        when(carrier.probeRateRmb("ES", 101))
                .thenReturn(Map.of("FZZXR", new Poll(new BigDecimal("24.97"), "Ropa", 4, 14)));

        synchronizer.refreshDestination("ES");

        assertThat(savedRows()).allSatisfy(t -> assertThat(t.getStepGrams()).isZero());
    }

    // ------------------------------------------------------------- lo que no se puede medir

    @Test
    @DisplayName("un canal con un solo sondeo no da tramos y no se guarda a medias")
    void aSinglePointIsNotEnough() {
        when(carrier.probeRateRmb(anyString(), anyInt())).thenReturn(Map.of());
        when(carrier.probeRateRmb("ES", 500)).thenReturn(Map.of("RARO", new Poll(BigDecimal.TEN, "Raro", 1, 2)));

        assertThat(synchronizer.refreshDestination("ES")).isZero();
        verify(rateRepository, never()).save(any());
    }

    @Test
    @DisplayName("un destino que no cotiza nada no escribe ninguna fila")
    void destinationWithoutCoverage() {
        when(carrier.probeRateRmb(anyString(), anyInt())).thenReturn(Map.of());

        assertThat(synchronizer.refreshDestination("XX")).isZero();
        verify(rateRepository, never()).save(any());
    }

    @Test
    @DisplayName("se mide SIN dimensiones: lo que se busca es la tarifa por peso limpia")
    void probesWithoutDimensions() {
        quotes("FZZXR", straightLine(18, 69));

        synchronizer.refreshDestination("ES");

        // Con una caja declarada entraría el volumétrico en la medida y la pendiente saldría torcida.
        for (int g : POLLS) {
            verify(carrier).probeRateRmb("ES", g);
        }
    }

    // ------------------------------------------------------------- el barrido entero

    @Test
    @DisplayName("desactivado, el cron no toca al transportista")
    void whenDisabledItCallsNobody() {
        synchronizer.refreshAll();

        verify(carrier, never()).probeRateRmb(anyString(), anyInt());
    }

    @Test
    @DisplayName("el refresco a mano mide aunque el cron esté apagado")
    void manualRunMeasuresEvenIfTheCronIsOff() {
        // El interruptor gobierna la tarea programada, no la capacidad de medir: quien pulsa el botón
        // del panel quiere medir ahora, y no pasar nada sin decir por qué sería lo peor.
        synchronizer.refreshAllNow();

        verify(rateService).invalidate();
    }

    @Test
    @DisplayName("sin destinos abiertos el barrido no escribe nada, y no revienta")
    void withoutDestinations() {
        synchronizer.refreshAllNow();

        verify(rateRepository, never()).save(any());
    }

    @Test
    @DisplayName("se mide con el transportista ANTES de abrir la transacción, nunca dentro")
    void measuresOutsideTheTransaction() {
        // Lo que esto impide es muy concreto: con el método entero anotado @Transactional, la conexión
        // de la base se tomaba al entrar y no se soltaba hasta después de los treinta y seis sondeos.
        // En producción Hikari lo denunciaba como fuga aparente a los 30 s, y con 52 destinos por
        // pasada eran decenas de minutos de conexión del pool ocupada esperando a una red ajena.
        for (int g : POLLS) {
            Map<String, Poll> reply = new LinkedHashMap<>();
            reply.put("FZZXR", new Poll(BigDecimal.valueOf(18 + 69.0 * g / 1000.0).setScale(2, RoundingMode.HALF_UP),
                    "Canal FZZXR", 4, 14));
            when(carrier.probeRateRmb("ES", g)).thenAnswer(i -> {
                assertThat(openTransaction).withFailMessage("se llamó al transportista con una transacción abierta")
                        .isFalse();
                return reply;
            });
        }

        int rows = synchronizer.refreshDestination("ES");

        // Y la transacción sí se abre: la escritura del destino sigue siendo atómica.
        assertThat(rows).isPositive();
        assertThat(openTransaction).isTrue();
    }

    @Test
    @DisplayName("en un canal que redondea a DECENAS, la tabla cobra lo que cobra el transportista")
    void reproducesTheFineStep() {
        // Jordania. Su tarifa salía 0,60 RMB por debajo de la real en los siete pesos de comprobación
        // y en los tres canales, sin crecer con el peso: no era la pendiente, era que redondea a diez
        // gramos. Con 119 RMB/kg, los cinco gramos que le faltan a un 135 para llegar a su decena son
        // exactamente esos 0,60 — y se cobraban de MENOS en todo bulto que no pesara un múltiplo de 10.
        IntFunction<Double> tens = g -> 18 + 119.0 * (Math.ceil(g / 10.0) * 10) / 1000.0;
        quotes("FZZXR", tens);
        when(carrier.probeRateRmb("ES", 101)).thenReturn(Map.of("FZZXR",
                new Poll(BigDecimal.valueOf(tens.apply(101)).setScale(2, RoundingMode.HALF_UP), "Ropa", 4, 14)));

        synchronizer.refreshDestination("ES");

        List<CarrierRateEntity> tiers = savedRows();
        assertThat(tiers).allSatisfy(t -> assertThat(t.getStepGrams()).isEqualTo(10));
        // Los pesos que delataron el fallo: ninguno es múltiplo de diez.
        for (int g : new int[]{135, 175, 275, 375, 475, 675, 875}) {
            assertThat(accordingToTheTable(tiers, g)).as("a %d g", g)
                    .isEqualByComparingTo(BigDecimal.valueOf(tens.apply(g)).setScale(2, RoundingMode.HALF_UP));
        }
    }

    @Test
    @DisplayName("a un canal que NO redondea no se le inventa escalón, que cobraría de más")
    void withoutStepNoneIsMadeUp() {
        // Es el error caro en el otro sentido. Poner escalón donde no lo hay sube el peso facturable
        // de todo bulto intermedio: un 101 g se cobraría como 110. De siete destinos medidos el
        // 16-oct solo uno escalonaba, así que lo normal es NO tener escalón y el detector tiene que
        // equivocarse hacia ese lado.
        // 70 y no 69 por un detalle de la PRUEBA, no del código: con 69 RMB/kg un peso acabado en 5
        // cuesta medio céntimo exacto —135 g son 27,315— y ahí la tabla redondea hacia arriba
        // mientras BigDecimal.valueOf(double) deja 27,3149…, así que fallaría por un céntimo que no
        // existe. Con 70 no hay empates y la comprobación mide lo que dice medir.
        IntFunction<Double> continuous = straightLine(18, 70);
        quotes("FZZXR", continuous);
        when(carrier.probeRateRmb("ES", 101)).thenReturn(Map.of("FZZXR",
                new Poll(BigDecimal.valueOf(continuous.apply(101)).setScale(2, RoundingMode.HALF_UP), "Ropa", 4, 14)));

        synchronizer.refreshDestination("ES");

        List<CarrierRateEntity> tiers = savedRows();
        assertThat(tiers).allSatisfy(t -> assertThat(t.getStepGrams()).isZero());
        for (int g : new int[]{101, 135, 275, 875}) {
            assertThat(accordingToTheTable(tiers, g)).as("a %d g", g)
                    .isEqualByComparingTo(BigDecimal.valueOf(continuous.apply(g)).setScale(2, RoundingMode.HALF_UP));
        }
    }

    @Test
    @DisplayName("si el canal redondea a CIEN, manda el escalón grande y no el de diez")
    void theLargeStepWins() {
        // Un canal que redondea a 100 también cumple, de paso, que su 101 cuesta más que la recta en
        // 101. Si el detector fino se evaluara primero le pondría escalón 10 y cobraría de menos en
        // todo el tramo de 110 a 200.
        IntFunction<Double> ladder = g -> 22 + 7.30 * Math.ceil(g / 100.0);
        quotes("FZZXR", ladder);
        when(carrier.probeRateRmb("ES", 101)).thenReturn(Map.of("FZZXR",
                new Poll(BigDecimal.valueOf(ladder.apply(101)).setScale(2, RoundingMode.HALF_UP), "Ropa", 4, 14)));

        synchronizer.refreshDestination("ES");

        assertThat(savedRows()).allSatisfy(t -> assertThat(t.getStepGrams()).isEqualTo(100));
    }

    @Test
    @DisplayName("un tramo que esta medición ya no produce se BORRA, no se queda de la pasada anterior")
    void removesTiersNoLongerMeasured() {
        // Guardar era solo un upsert, y eso dejaba tramos de pasadas distintas conviviendo. Pasó en
        // Alemania el 19-oct-2026: un sondeo de 120 g no devolvió el canal, ajusta() emparejó el 100
        // con el 150 saltándose el hueco, y el tramo viejo de 120 siguió ahí. La tabla quedó siendo
        // una escalera de dos mediciones que no encajan y 135 g se cobraba a 31,02 cuando el
        // transportista pasa 30,72. Había tres marcas de tiempo en 35 tramos del mismo canal.
        CarrierRateEntity orphan = CarrierRateEntity.builder().channelCode("FZZXR").countryCode("ES").upToGrams(1_950)
                .build();
        when(rateRepository.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase("YUNEXPRESS",
                "FZZXR", "ES")).thenReturn(List.of(orphan));
        quotes("FZZXR", straightLine(18, 70));

        synchronizer.refreshDestination("ES");

        ArgumentCaptor<List<CarrierRateEntity>> captor = ArgumentCaptor.captor();
        verify(rateRepository).deleteAll(captor.capture());
        assertThat(captor.getValue()).containsExactly(orphan);
    }

    @Test
    @DisplayName("si el precio por kilo salta a los 2 kg, los bultos de poco más no se cobran de menos")
    void reproducesThePriceJumpAtTwoKilos() {
        IntFunction<Double> rate = g -> 18 + (g <= 2_000 ? 86 : g <= 5_000 ? 89 : 92) * g / 1000.0;
        quotes("THPHR", rate);

        synchronizer.refreshDestination("ES");

        List<CarrierRateEntity> tiers = savedRows();
        for (int g : new int[]{2_000, 2_010, 2_050, 2_300, 2_594, 3_500, 5_000, 5_010, 5_300, 9_000}) {
            assertThat(accordingToTheTable(tiers, g).doubleValue()).as("a %d g", g).isCloseTo(rate.apply(g),
                    org.assertj.core.api.Assertions.within(0.03));
        }
    }

    @Test
    @DisplayName("si fallan los sondeos altos, los tramos de más peso se conservan")
    void keepsTheHeavierTiersWhenTheirProbesFail() {
        CarrierRateEntity heavy = CarrierRateEntity.builder().channelCode("FZZXR").countryCode("ES").upToGrams(15_000)
                .build();
        when(rateRepository.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase("YUNEXPRESS",
                "FZZXR", "ES")).thenReturn(List.of(heavy));
        quotes("FZZXR", straightLine(18, 70));

        synchronizer.refreshDestination("ES");

        verify(rateRepository, never()).deleteAll(any());
    }

    @Test
    @DisplayName("si el canal no contesta, sus tramos viejos se CONSERVAN: valen más que ninguno")
    void aNonRespondingChannelKeepsItsData() {
        // El borrado solo alcanza a los canales que esta pasada ha medido. Si se borrara por destino,
        // un canal que falle una vez se quedaría sin tarifa hasta la pasada siguiente, y el checkout
        // dejaría de ofrecerlo. Una tarifa de hace tres horas sirve; ninguna, no.
        quotes("FZZXR", straightLine(18, 70));

        synchronizer.refreshDestination("ES");

        verify(rateRepository, never())
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase("YUNEXPRESS", "THPHR", "ES");
    }
}
