package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.pricing.application.service.PromotionService.Discounted;
import com.nx036.dropshipping.pricing.domain.enums.PromotionKind;
import com.nx036.dropshipping.pricing.domain.enums.PromotionScope;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRedemptionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionTargetRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * El porcentaje de una campaña son PUNTOS DE MARGEN, no un tanto por ciento del precio.
 *
 * <p>Modelo del titular, 27-sep-2026, con sus dos ejemplos: «tenemos un margen del 30 % y aplicamos
 * una campaña por un tiempo determinado para aplicar el descuento de ese 30 % y vender al precio
 * base; luego puedo cambiar ese margen por 80 % y crear una campaña del 50 % para que el margen
 * quede del 30 %, y así sucesivamente».
 *
 * <p><b>Por qué se cambió.</b> Antes la campaña multiplicaba el precio por {@code 1 − X/100}, y eso
 * descuenta sobre el precio que YA lleva el margen: un 30 % sobre 130 deja 91, por debajo del precio
 * base de 100. De ahí venía la pregunta que el titular repitió varias veces —«si se aumenta el 30 %
 * por una regla y luego se rebaja el 30 % con una campaña, el precio debe quedar igual»—, y tenía
 * razón: no quedaba igual porque las dos cosas no hablaban de lo mismo.
 *
 * <p>La cuenta no necesita datos nuevos porque <b>el margen es exactamente {@code precio − suelo}</b>:
 * el suelo que recibe {@code applyAutomatic} es el precio base, y lo que hay encima es el margen.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CampaignSubtractsMarginPointsTest {

    @Mock
    PromotionRepository promotionRepository;
    @Mock
    PromotionTargetRepository targetRepository;
    @Mock
    CategoryRepository categoryRepository;
    @Mock
    PromotionRedemptionRepository redemptionRepository;

    @InjectMocks
    PromotionService service;

    /** El precio base de todos estos casos, para que los porcentajes se lean como puntos. */
    private static final BigDecimal FLOOR = new BigDecimal("100.00");

    @Test
    @DisplayName("margen del 30 % y campaña del 30 %: se vende al precio base, ni un céntimo menos")
    void thirtyAgainstThirtyLeavesTheBasePrice() {
        alive(campaign("Rebaja global", "30"));

        Discounted d = service.applyAutomatic(new ProductEntity(), new BigDecimal("130.00"), FLOOR);

        assertThat(d.applies()).isTrue();
        assertThat(d.finalAmount()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("margen del 80 % y campaña del 50 %: el margen queda en el 30 %")
    void eightyMinusFiftyLeavesThirty() {
        alive(campaign("Rebaja global", "50"));

        Discounted d = service.applyAutomatic(new ProductEntity(), new BigDecimal("180.00"), FLOOR);

        // 180 − 50 puntos sobre el precio base = 130, que es el precio base con un 30 % de margen.
        assertThat(d.finalAmount()).isEqualByComparingTo("130.00");
    }

    /**
     * Lo que se ANUNCIA es el ahorro real, no los puntos de margen.
     *
     * <p>Treinta puntos sobre un producto con un 30 % de margen bajan el precio un 23 %. Anunciar
     * «−30 %» al lado de 130,00 € tachados y 100,00 € en grande es una resta que no cuadra, y el
     * comprador la hace.
     */
    @Test
    @DisplayName("la etiqueta enseña el ahorro real, no los puntos de margen")
    void theLabelShowsTheRealSaving() {
        alive(campaign("Rebaja global", "30"));

        Discounted d = service.applyAutomatic(new ProductEntity(), new BigDecimal("130.00"), FLOOR);

        // (130 − 100) / 130 = 23,07 %
        assertThat(d.percentOff()).isEqualByComparingTo("23");
    }

    /**
     * UN PRODUCTO SIN MARGEN NO ADMITE CAMPAÑA, que es la otra mitad de la regla del titular: «si no
     * tiene margen no se puede crear una campaña».
     *
     * <p>No hace falta impedirlo al crearla —una validación mira el catálogo de ese instante y no
     * protege de que después entre un producto sin margen—: aquí, precio y suelo coinciden, no hay
     * nada que quitar y no se aplica ninguna rebaja.
     */
    @Test
    @DisplayName("un producto sin margen no recibe rebaja ninguna")
    void withoutMarginThereIsNoDiscount() {
        alive(campaign("Rebaja global", "30"));

        Discounted d = service.applyAutomatic(new ProductEntity(), FLOOR, FLOOR);

        assertThat(d.applies()).isFalse();
        assertThat(d.finalAmount()).isEqualByComparingTo(FLOOR);
    }

    /**
     * Y una campaña con MÁS puntos que el margen no vende a pérdida: la recorta el suelo.
     *
     * <p>Es la garantía que pidió el titular —«no se debe permitir crear una promoción que deje la
     * venta del producto a pérdida»— resuelta en el cobro y no en el formulario: una validación al
     * crear la promoción solo mira el catálogo de ese momento, y basta con que después entre un
     * producto con menos margen, o suba el coste del proveedor, para que empiece a vender a pérdida
     * en silencio. El suelo protege siempre, con el catálogo que haya.
     */
    @Test
    @DisplayName("una campaña de más puntos que el margen se recorta al precio base, nunca por debajo")
    void morePointsThanMarginIsCappedAtBasePrice() {
        alive(campaign("Rebaja bestia", "90"));

        Discounted d = service.applyAutomatic(new ProductEntity(), new BigDecimal("130.00"), FLOOR);

        assertThat(d.finalAmount()).isEqualByComparingTo("100.00");
        assertThat(d.finalAmount()).isGreaterThanOrEqualTo(FLOOR);
    }

    /**
     * Sin suelo declarado se mantiene la cuenta de toda la vida.
     *
     * <p>Lo usan los sitios que piden un descuento sobre un importe suelto —sin desglose detrás y por
     * tanto sin precio base que restar—, y dejarlos sin descuento sería peor que descontar de más.
     */
    @Test
    @DisplayName("sin suelo, el porcentaje vuelve a ser un tanto por ciento del importe")
    void withoutFloorItIsAPercentageOfTheAmount() {
        alive(campaign("Rebaja global", "30"));

        Discounted d = service.applyAutomatic(new ProductEntity(), new BigDecimal("130.00"), null);

        assertThat(d.finalAmount()).isEqualByComparingTo("91.00");
    }

    private static PromotionEntity campaign(String name, String points) {
        return PromotionEntity.builder().id(UUID.randomUUID()).name(name).percentOff(new BigDecimal(points))
                .scope(PromotionScope.ALL).kind(PromotionKind.SEASONAL).active(true).createdAt(Instant.now()).build();
    }

    private void alive(PromotionEntity... promos) {
        when(promotionRepository.findLive(any())).thenReturn(List.of(promos));
    }
}
