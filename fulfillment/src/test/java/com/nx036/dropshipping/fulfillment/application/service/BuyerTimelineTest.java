package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.fulfillment.application.service.BuyerTimeline.Milestone;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService.TrackingEventView;
import com.nx036.dropshipping.fulfillment.domain.enums.ShipmentPhaseLabel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("El comprador ve un solo viaje aunque el pedido salga en varias cajas")
class BuyerTimelineTest {

    private static final Instant START = Instant.parse("2026-12-01T08:00:00Z");

    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private final List<Milestone> milestones = new ArrayList<>();

    private void reaches(UUID parcel, String phase, int day) {
        milestones.add(new Milestone(parcel, phase, "ENTREGADO".equals(phase) ? "DELIVERED" : "SHIPPED", day(day)));
    }

    private static Instant day(int day) {
        return START.plus(Duration.ofDays(day));
    }

    private List<TrackingEventView> seen(UUID... parcels) {
        return BuyerTimeline.of(milestones, List.of(parcels), "es");
    }

    @Test
    @DisplayName("una fase aparece cuando la han alcanzado todas, con la fecha de la última")
    void aPhaseShowsWhenAllHaveReachedIt() {
        reaches(first, "EN_TRANSITO", 1);
        reaches(second, "EN_TRANSITO", 3);
        reaches(first, "EN_REPARTO", 5);

        assertThat(seen(first, second)).singleElement().satisfies(step -> {
            assertThat(step.phase()).isEqualTo("EN_TRANSITO");
            assertThat(step.occurredAt()).isEqualTo(day(3));
        });
    }

    @Test
    @DisplayName("con una entregada dice que ha llegado parte, y no «Entregado»")
    void withOneDeliveredItSaysPartHasArrived() {
        reaches(first, "EN_TRANSITO", 1);
        reaches(second, "EN_TRANSITO", 1);
        reaches(first, "ENTREGADO", 6);

        List<TrackingEventView> steps = seen(first, second);

        assertThat(steps).extracting(TrackingEventView::phase).containsExactly("EN_TRANSITO", null);
        assertThat(steps.getLast().description())
                .isEqualTo("Ya ha llegado parte de tu pedido; el resto está en camino");
        assertThat(steps.getLast().status()).isEqualTo("SHIPPED");
    }

    @Test
    @DisplayName("con todas entregadas dice «Entregado», una vez y con la fecha de la última")
    void withAllDeliveredItSaysDeliveredOnce() {
        reaches(first, "ENTREGADO", 6);
        reaches(second, "ENTREGADO", 8);

        assertThat(seen(first, second)).singleElement().satisfies(step -> {
            assertThat(step.phase()).isEqualTo("ENTREGADO");
            assertThat(step.occurredAt()).isEqualTo(day(8));
        });
    }

    @Test
    @DisplayName("si el transportista se salta un tramo en una caja, el tramo cuenta como alcanzado")
    void aSkippedStageCountsAsReached() {
        reaches(first, "EN_ADUANA", 3);
        reaches(second, "EN_REPARTO", 5);

        assertThat(seen(first, second)).extracting(TrackingEventView::phase).containsExactly("EN_ADUANA");
    }

    @Test
    @DisplayName("con una sola caja todo es como siempre")
    void withASingleParcelNothingChanges() {
        reaches(first, "EN_ALMACEN", 0);
        reaches(first, "EN_TRANSITO", 1);
        reaches(first, "EN_REPARTO", 5);
        reaches(first, "ENTREGADO", 6);

        assertThat(seen(first)).extracting(TrackingEventView::phase).containsExactly("EN_TRANSITO", "EN_REPARTO",
                "ENTREGADO");
    }

    @ParameterizedTest
    @ValueSource(strings = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"})
    @DisplayName("ningún paso cuenta ni nombra paquetes")
    void noStepMentionsParcels(String lang) {
        reaches(first, "EN_TRANSITO", 1);
        reaches(second, "EN_TRANSITO", 1);
        reaches(first, "ENTREGADO", 6);

        assertThat(BuyerTimeline.of(milestones, List.of(first, second), lang)).allSatisfy(step -> {
            assertThat(step.description())
                    .doesNotContainPattern("(?i)paquete|parcel|package|pacote|包裹|colis|paket|pacco|pakket|\\d");
            assertThat(step.location()).isNull();
        });
    }

    /** La web y la app juntan dos pasos del mismo estado si el texto de uno está dentro del otro, por palabras. */
    @ParameterizedTest
    @ValueSource(strings = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"})
    @DisplayName("la llegada parcial no contiene el nombre de ninguna fase: la web y la app la descartarían")
    void partArrivalDoesNotContainAnyPhaseName(String lang) {
        String partial = words(ShipmentPhaseLabel.PARTLY_DELIVERED.forLanguage(lang));

        assertThat(ShipmentPhaseLabel.values()).allSatisfy(
                label -> assertThat(partial).doesNotContain(words(ShipmentPhaseLabel.de(phaseOf(label), lang))));
    }

    private static ShipmentPhase phaseOf(ShipmentPhaseLabel label) {
        return ShipmentPhase.valueOf(label.name());
    }

    private static String words(String text) {
        return " " + text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip() + " ";
    }
}
