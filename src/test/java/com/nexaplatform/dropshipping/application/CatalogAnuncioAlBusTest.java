package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.AnuncioBusFallidoView;
import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ReanuncioView;
import com.nexaplatform.dropshipping.api.dto.in.AdminMedidasDtoIn;
import com.nexaplatform.dropshipping.application.usecase.impl.CatalogUseCaseImpl;
import com.nexaplatform.dropshipping.domain.enums.BusAnuncioEstado;
import com.nexaplatform.dropshipping.domain.enums.ProductStatus;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.integration.bus.CatalogoBusService;
import com.nexaplatform.dropshipping.infrastructure.integration.search.ProductIndexer;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.mapper.ProductMapper;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductVariantRepository;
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
class CatalogAnuncioAlBusTest {

    @Mock
    ProductRepository productJpaRepository;
    @Mock
    ProductVariantRepository variantRepository;
    @Mock
    ProductIndexer productIndexer;
    @Mock
    ProductMapper productMapper;
    @Mock
    ObjectProvider<CatalogoBusService> busCatalogo;
    @Mock
    InvalidacionDePreciosEntreReplicas invalidacionDePrecios;

    @Mock
    ProductPriceTierRepository priceTierRepository;

    @InjectMocks
    CatalogUseCaseImpl useCase;

    private final UUID productoId = UUID.randomUUID();

    @BeforeEach
    void conBus() {
        when(busCatalogo.getIfAvailable()).thenReturn(mock(CatalogoBusService.class));
    }

    private ProductEntity verificado(ProductStatus estado) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X-1").status(estado).slug("x-1").moq(1)
                .build();
        p.setId(productoId);
        p.setVerified(true);
        return p;
    }

    /** El peso decide el envío: si no se anuncia, producción sigue cobrando con el de antes. */
    @Test
    void corregirElPesoMarcaElProductoParaElBusYOlvidaSusPrecios() {
        ProductEntity p = verificado(ProductStatus.ACTIVE);
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).weightGrams(375).active(true).build();
        v.setId(UUID.randomUUID());
        p.setVariants(new ArrayList<>(List.of(v)));
        when(productJpaRepository.findById(productoId)).thenReturn(Optional.of(p));

        useCase.actualizaMedidas(productoId,
                new AdminMedidasDtoIn(null, List.of(new AdminMedidasDtoIn.Variante(v.getId(), 395, null, null, null))),
                "es");

        assertThat(p.getBusEstado()).isEqualTo(BusAnuncioEstado.PENDIENTE);
        verify(invalidacionDePrecios).invalidarProductoTrasCommit(productoId);
    }

    /** Corregir el precio de una variante cambia lo que ve el comprador: producción tiene que enterarse. */
    @Test
    void cambiarElPrecioDeUnaVarianteMarcaElProductoParaElBus() {
        ProductEntity p = verificado(ProductStatus.ACTIVE);
        UUID varianteId = UUID.randomUUID();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).externalId("V-1").price(BigDecimal.ONE)
                .build();
        v.setId(varianteId);
        when(variantRepository.findById(varianteId)).thenReturn(Optional.of(v));
        when(variantRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        useCase.updateVariantPrice(varianteId, new BigDecimal("5.00"));

        verify(productJpaRepository).marcarParaAnunciar(productoId);
    }

    /** Borrar una variante también cambia la ficha: el destino debe dejarla de ofrecer. */
    @Test
    void borrarUnaVarianteMarcaElProductoParaElBus() {
        ProductEntity p = verificado(ProductStatus.ACTIVE);
        UUID varianteId = UUID.randomUUID();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).externalId("V-1").build();
        when(variantRepository.findById(varianteId)).thenReturn(Optional.of(v));

        useCase.deleteVariant(varianteId);

        verify(productJpaRepository).marcarParaAnunciar(productoId);
    }

    /**
     * Pausar un producto verificado hay que contarlo: PAUSED en origen es una RETIRADA en destino. Sin
     * el aviso, producción seguía vendiendo lo que aquí se había retirado.
     */
    @Test
    void pausarUnProductoVerificadoLoMarcaParaElBus() {
        ProductEntity p = verificado(ProductStatus.ACTIVE);
        when(productJpaRepository.findById(productoId)).thenReturn(Optional.of(p));

        useCase.updateStatus(productoId, ProductStatus.PAUSED);

        assertThat(p.getBusEstado()).isEqualTo(BusAnuncioEstado.PENDIENTE);
    }

    /** Un producto sin verificar no se anuncia: cambiarle el estado no deja nada en la cola. */
    @Test
    void cambiarElEstadoDeUnProductoSinVerificarNoLoMarca() {
        ProductEntity p = verificado(ProductStatus.ACTIVE);
        p.setVerified(false);
        when(productJpaRepository.findById(productoId)).thenReturn(Optional.of(p));

        useCase.updateStatus(productoId, ProductStatus.PAUSED);

        assertThat(p.getBusEstado()).isNull();
    }

    /** En el entorno que solo consume (producción) la cola de anuncios no se llena de nada. */
    @Test
    void sinBusConfiguradoUnaEdicionNoMarcaNada() {
        when(busCatalogo.getIfAvailable()).thenReturn(null);
        ProductEntity p = verificado(ProductStatus.ACTIVE);
        UUID varianteId = UUID.randomUUID();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).externalId("V-1").build();
        when(variantRepository.findById(varianteId)).thenReturn(Optional.of(v));
        when(variantRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        useCase.updateVariantPrice(varianteId, BigDecimal.TEN);

        verify(productJpaRepository, never()).marcarParaAnunciar(any());
    }

    // ────────────────────────────────────────────── re-anuncio

    /** Por lista: se marcan los verificados y se dice cuáles NO (no existen o no están verificados). */
    @Test
    void reanunciarPorListaMarcaLosVerificadosYDiceCualesNo() {
        when(productJpaRepository.externalIdsVerificados(List.of("A", "B"))).thenReturn(List.of("A"));
        when(productJpaRepository.marcarParaAnunciarPorExternalId(List.of("A", "B"))).thenReturn(1);

        ReanuncioView r = useCase.reanunciarAlBus(List.of("A", "B", "A", " "), false, null);

        assertThat(r.marcados()).isEqualTo(1);
        assertThat(r.noMarcados()).containsExactly("B");
        assertThat(r.quedanMas()).isFalse();
    }

    /** Las listas largas se parten en lotes de 200: una sola sentencia IN con miles de valores castiga a la base. */
    @Test
    void reanunciarPorListaSeParteEnLotes() {
        List<String> ids = java.util.stream.IntStream.range(0, 450).mapToObj(i -> "P" + i).toList();
        when(productJpaRepository.externalIdsVerificados(any())).thenReturn(List.of());
        when(productJpaRepository.marcarParaAnunciarPorExternalId(any())).thenReturn(0);

        useCase.reanunciarAlBus(ids, false, null);

        verify(productJpaRepository, org.mockito.Mockito.times(3)).marcarParaAnunciarPorExternalId(any());
    }

    /** «Cambiados desde el anuncio» respeta el tope y avisa de que queda más para repetir la llamada. */
    @Test
    void reanunciarLosCambiadosRespetaElTopeYAvisaDeQueQuedaMas() {
        List<UUID> tres = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        when(productJpaRepository.idsVerificadosCambiadosDesdeElAnuncio(any())).thenReturn(tres);
        when(productJpaRepository.marcarParaAnunciarPorIds(any())).thenReturn(2);

        ReanuncioView r = useCase.reanunciarAlBus(null, true, 2);

        assertThat(r.marcados()).isEqualTo(2);
        assertThat(r.quedanMas()).isTrue();
        verify(productJpaRepository).marcarParaAnunciarPorIds(tres.subList(0, 2));
    }

    // ────────────────────────────────────────────── el panel de anuncios fallidos

    /** El panel enseña lo que este entorno no pudo anunciar Y lo que el destino rechazó, distinguiéndolos. */
    @Test
    void elPanelEnseniaLosFallidosYLosRechazadosEnDestinoConSuEstado() {
        ProductEntity fallido = verificado(ProductStatus.ACTIVE);
        fallido.setBusEstado(BusAnuncioEstado.FALLIDO);
        fallido.setBusError("ADUANA_INCOMPLETA: x-1: falta peso unitario (UnitWeight)");
        ProductEntity rechazado = verificado(ProductStatus.ACTIVE);
        rechazado.setBusEstado(BusAnuncioEstado.RECHAZADO_EN_DESTINO);
        rechazado.setBusError("categoría inexistente");
        rechazado.setUpdatedAt(Instant.now());
        when(productJpaRepository.findTop100ByBusEstadoInOrderByUpdatedAtDesc(
                List.of(BusAnuncioEstado.FALLIDO, BusAnuncioEstado.RECHAZADO_EN_DESTINO)))
                .thenReturn(List.of(fallido, rechazado));

        List<AnuncioBusFallidoView> vista = useCase.anunciosAlBusFallidos();

        assertThat(vista).extracting(AnuncioBusFallidoView::estado).containsExactly("FALLIDO", "RECHAZADO_EN_DESTINO");
        assertThat(vista.get(0).error()).startsWith("ADUANA_INCOMPLETA");
    }
}
