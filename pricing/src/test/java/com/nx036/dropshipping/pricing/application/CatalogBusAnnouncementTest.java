package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.FailedBusAnnouncementView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ReannouncementView;
import com.nx036.dropshipping.catalog.api.dto.in.AdminMeasuresDtoIn;
import com.nx036.dropshipping.catalog.application.usecase.impl.CatalogUseCaseImpl;
import com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.integration.bus.CatalogBusPublisher;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.ProductIndexer;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.ProductMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Cuándo un cambio en el catálogo deja un producto verificado marcado para anunciar al bus.
 *
 * <p>La regla: SIEMPRE que cambie un producto verificado, se cambie por donde se cambie. Hasta el
 * 19-nov-2026 solo marcaban {@code quickEdit} y los dos masivos de recargo y subvención; una variante
 * corregida, un estado cambiado o un catálogo subido por JSON dejaban a producción con la versión
 * vieja, sin ningún error. 272 categorías divergieron así.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CatalogBusAnnouncementTest {

    @Mock
    ProductRepository productJpaRepository;
    @Mock
    ProductVariantRepository variantRepository;
    @Mock
    ProductIndexer productIndexer;
    @Mock
    ProductMapper productMapper;
    @Mock
    ObjectProvider<CatalogBusPublisher> catalogBus;
    @Mock
    CrossReplicaPriceInvalidation priceInvalidation;

    @Mock
    ProductPriceTierRepository priceTierRepository;

    @InjectMocks
    CatalogUseCaseImpl useCase;

    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void withBus() {
        when(catalogBus.getIfAvailable()).thenReturn(mock(CatalogBusPublisher.class));
    }

    private ProductEntity verified(ProductStatus status) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X-1").status(status).slug("x-1").moq(1)
                .build();
        p.setId(productId);
        p.setVerified(true);
        return p;
    }

    /** El peso decide el envío: si no se anuncia, producción sigue cobrando con el de antes. */
    @Test
    void fixingTheWeightMarksTheProductForBusAndForgetsPrices() {
        ProductEntity p = verified(ProductStatus.ACTIVE);
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).weightGrams(375).active(true).build();
        v.setId(UUID.randomUUID());
        p.setVariants(new ArrayList<>(List.of(v)));
        when(productJpaRepository.findById(productId)).thenReturn(Optional.of(p));

        useCase.updateMeasures(productId, new AdminMeasuresDtoIn(null,
                List.of(new AdminMeasuresDtoIn.VariantData(v.getId(), 395, null, null, null))), "es");

        assertThat(p.getBusStatus()).isEqualTo(BusAnnouncementStatus.PENDIENTE);
        verify(priceInvalidation).invalidateProductAfterCommit(productId);
    }

    /** Corregir el precio de una variante cambia lo que ve el comprador: producción tiene que enterarse. */
    @Test
    void changingAVariantPriceMarksTheProductForTheBus() {
        ProductEntity p = verified(ProductStatus.ACTIVE);
        UUID variantId = UUID.randomUUID();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).externalId("V-1").price(BigDecimal.ONE)
                .build();
        v.setId(variantId);
        when(variantRepository.findById(variantId)).thenReturn(Optional.of(v));
        when(variantRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        useCase.updateVariantPrice(variantId, new BigDecimal("5.00"));

        verify(productJpaRepository).markForAnnouncement(productId);
    }

    /** Borrar una variante también cambia la ficha: el destino debe dejarla de ofrecer. */
    @Test
    void deletingAVariantMarksTheProductForTheBus() {
        ProductEntity p = verified(ProductStatus.ACTIVE);
        UUID variantId = UUID.randomUUID();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).externalId("V-1").build();
        when(variantRepository.findById(variantId)).thenReturn(Optional.of(v));

        useCase.deleteVariant(variantId);

        verify(productJpaRepository).markForAnnouncement(productId);
    }

    /**
     * Pausar un producto verificado hay que contarlo: PAUSED en origen es una RETIRADA en destino. Sin
     * el aviso, producción seguía vendiendo lo que aquí se había retirado.
     */
    @Test
    void pausingAVerifiedProductMarksItForTheBus() {
        ProductEntity p = verified(ProductStatus.ACTIVE);
        when(productJpaRepository.findById(productId)).thenReturn(Optional.of(p));

        useCase.updateStatus(productId, ProductStatus.PAUSED);

        assertThat(p.getBusStatus()).isEqualTo(BusAnnouncementStatus.PENDIENTE);
    }

    /** Un producto sin verificar no se anuncia: cambiarle el estado no deja nada en la cola. */
    @Test
    void changingAnUnverifiedProductStatusDoesNotMarkIt() {
        ProductEntity p = verified(ProductStatus.ACTIVE);
        p.setVerified(false);
        when(productJpaRepository.findById(productId)).thenReturn(Optional.of(p));

        useCase.updateStatus(productId, ProductStatus.PAUSED);

        assertThat(p.getBusStatus()).isNull();
    }

    /** En el entorno que solo consume (producción) la cola de anuncios no se llena de nada. */
    @Test
    void withoutConfiguredBusAnEditMarksNothing() {
        when(catalogBus.getIfAvailable()).thenReturn(null);
        ProductEntity p = verified(ProductStatus.ACTIVE);
        UUID variantId = UUID.randomUUID();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).externalId("V-1").build();
        when(variantRepository.findById(variantId)).thenReturn(Optional.of(v));
        when(variantRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        useCase.updateVariantPrice(variantId, BigDecimal.TEN);

        verify(productJpaRepository, never()).markForAnnouncement(any());
    }

    // ────────────────────────────────────────────── re-anuncio

    /** Por lista: se marcan los verificados y se dice cuáles NO (no existen o no están verificados). */
    @Test
    void reannouncingByListMarksVerifiedAndSaysWhichNot() {
        when(productJpaRepository.verifiedExternalIds(List.of("A", "B"))).thenReturn(List.of("A"));
        when(productJpaRepository.markForAnnouncementByExternalId(List.of("A", "B"))).thenReturn(1);

        ReannouncementView r = useCase.reannounceToBus(List.of("A", "B", "A", " "), false, null);

        assertThat(r.marcados()).isEqualTo(1);
        assertThat(r.noMarcados()).containsExactly("B");
        assertThat(r.quedanMas()).isFalse();
    }

    /** Las listas largas se parten en lotes de 200: una sola sentencia IN con miles de valores castiga a la base. */
    @Test
    void reannouncingByListIsSplitIntoBatches() {
        List<String> ids = java.util.stream.IntStream.range(0, 450).mapToObj(i -> "P" + i).toList();
        when(productJpaRepository.verifiedExternalIds(any())).thenReturn(List.of());
        when(productJpaRepository.markForAnnouncementByExternalId(any())).thenReturn(0);

        useCase.reannounceToBus(ids, false, null);

        verify(productJpaRepository, org.mockito.Mockito.times(3)).markForAnnouncementByExternalId(any());
    }

    /** «Cambiados desde el anuncio» respeta el tope y avisa de que queda más para repetir la llamada. */
    @Test
    void reannouncingChangedRespectsTheCapAndSaysMoreRemain() {
        List<UUID> tres = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        when(productJpaRepository.verifiedIdsChangedSinceAnnouncement(any())).thenReturn(tres);
        when(productJpaRepository.markForAnnouncementByIds(any())).thenReturn(2);

        ReannouncementView r = useCase.reannounceToBus(null, true, 2);

        assertThat(r.marcados()).isEqualTo(2);
        assertThat(r.quedanMas()).isTrue();
        verify(productJpaRepository).markForAnnouncementByIds(tres.subList(0, 2));
    }

    // ────────────────────────────────────────────── el panel de anuncios fallidos

    /** El panel enseña lo que este entorno no pudo anunciar Y lo que el destino rechazó, distinguiéndolos. */
    @Test
    void thePanelShowsFailedAndDestinationRejectedWithStatus() {
        ProductEntity failed = verified(ProductStatus.ACTIVE);
        failed.setBusStatus(BusAnnouncementStatus.FALLIDO);
        failed.setBusError("ADUANA_INCOMPLETA: x-1: falta peso unitario (UnitWeight)");
        ProductEntity rejected = verified(ProductStatus.ACTIVE);
        rejected.setBusStatus(BusAnnouncementStatus.RECHAZADO_EN_DESTINO);
        rejected.setBusError("categoría inexistente");
        rejected.setUpdatedAt(Instant.now());
        when(productJpaRepository.findTop100ByBusStatusInOrderByUpdatedAtDesc(
                List.of(BusAnnouncementStatus.FALLIDO, BusAnnouncementStatus.RECHAZADO_EN_DESTINO)))
                .thenReturn(List.of(failed, rejected));

        List<FailedBusAnnouncementView> vista = useCase.failedBusAnnouncements();

        assertThat(vista).extracting(FailedBusAnnouncementView::estado).containsExactly("FALLIDO",
                "RECHAZADO_EN_DESTINO");
        assertThat(vista.get(0).error()).startsWith("ADUANA_INCOMPLETA");
    }
}
