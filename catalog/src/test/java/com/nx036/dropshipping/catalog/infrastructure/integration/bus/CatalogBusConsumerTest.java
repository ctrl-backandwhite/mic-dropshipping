package com.nx036.dropshipping.catalog.infrastructure.integration.bus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.application.service.ProductSheetRejectedException;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Lo que este entorno hace con el catálogo que le llega por el bus.
 *
 * <p>La regla que gobierna todo el fichero: <b>ante la duda, no confirmar el mensaje</b>. Un
 * mensaje sin confirmar se reintenta y como mucho cuesta tiempo; uno confirmado por error es un
 * producto que no llega nunca y del que nadie se entera hasta echarlo en falta.
 */
@DisplayName("Recepción del catálogo desde el bus")
class CatalogBusConsumerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    private CatalogUseCase catalogo;
    private com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository categorias;
    private ProductRepository productos;
    private KafkaTemplate<String, Object> bus;
    private CatalogBusConsumer consumidor;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        bus = mock(KafkaTemplate.class);
        when(bus.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(null));
        catalogo = mock(CatalogUseCase.class);
        categorias = mock(
                com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository.class);
        productos = mock(ProductRepository.class);
        consumidor = new CatalogBusConsumer(catalogo, categorias, productos, bus);
    }

    @Test
    @DisplayName("Una categoría raíz se aplica con su código y sus idiomas")
    void rootCategory() {
        consumidor.receiveCategory(
                json(PublishedCategory.de("moda-mujer", Map.of("es", "Mujer", "en", "Women", "zh", "女装"), null, true)));

        ArgumentCaptor<Map<String, String>> names = ArgumentCaptor.captor();
        verify(catalogo).applyCategoryFromBus(eq("moda-mujer"), isNull(), eq("女装"), eq(true), names.capture());
        // El chino va en su propio campo; repetirlo entre las traducciones crearía una fila de
        // traducción al chino que el escaparate no espera.
        assertThat(names.getValue()).containsEntry("es", "Mujer").doesNotContainKey("zh");
    }

    @Test
    @DisplayName("El padre se resuelve por su CÓDIGO, porque el identificador de origen no existe aquí")
    void resolvesTheParentByCode() {
        UUID idPadre = UUID.randomUUID();
        CategoryEntity padre = CategoryEntity.builder().slug("moda-mujer").build();
        padre.setId(idPadre);
        when(categorias.findBySlug("moda-mujer")).thenReturn(Optional.of(padre));

        consumidor.receiveCategory(
                json(PublishedCategory.de("moda-mujer-abrigos", Map.of("es", "Abrigos"), "moda-mujer", true)));

        verify(catalogo).applyCategoryFromBus(eq("moda-mujer-abrigos"), eq(idPadre), isNull(), eq(true), any());
    }

    @Test
    @DisplayName("Si el padre aún no ha llegado se reintenta, en vez de colgarla de la raíz")
    void withoutParentItIsRetried() {
        // Crearla sin padre dejaría la rama colgando de la raíz del escaparate, y el árbol torcido
        // no da ningún error: simplemente queda mal, y nadie lo ve hasta que alguien navega.
        when(categorias.findBySlug("moda-mujer")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> consumidor.receiveCategory(
                json(PublishedCategory.de("moda-mujer-abrigos", Map.of("es", "Abrigos"), "moda-mujer", true))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("moda-mujer");
        verify(catalogo, never()).applyCategoryFromBus(any(), any(), any(), anyBoolean(), any());
    }

    @Test
    @DisplayName("El producto se aplica con el importador de siempre, que ya espeja las imágenes")
    void productIsAppliedWithTheImporter() {
        consumidor.receiveProduct(json(CertifiedProduct.de(ficha())));

        ArgumentCaptor<BulkProductDtoIn> captor = ArgumentCaptor.captor();
        verify(catalogo).applyProductSheetFromBus(captor.capture(), eq(BusEvent.VERSION));
        assertThat(captor.getValue().getExternalId()).isEqualTo("1688-987");
    }

    @Test
    @DisplayName("La versión del evento llega al importador: decide si lo recibido manda")
    void eventVersionReachesTheImporter() {
        // Qué se rompería: un mensaje de la v3 que sigue en el tema (retiene 30 días) se trataría como v4 y
        // vaciaría campos que esa ficha simplemente no traía.
        String old = json(CertifiedProduct.de(ficha())).replace("\"version\":" + BusEvent.VERSION, "\"version\":3");

        consumidor.receiveProduct(old);

        verify(catalogo).applyProductSheetFromBus(any(), eq(3));
    }

    @Test
    @DisplayName("Un campo que este consumidor no conoce no vuelve ilegible el mensaje")
    void aFieldFromALaterVersionDoesNotBreakReading() {
        String withNewField = json(CertifiedProduct.de(ficha())).replace("\"evento\":",
                "\"campoDelFuturo\":1,\"evento\":");

        consumidor.receiveProduct(withNewField);

        verify(catalogo).applyProductSheetFromBus(any(), anyInt());
    }

    @Test
    @DisplayName("Si el producto no entra, NO se da por bueno: se reintenta")
    void failedProductIsRetried() {
        // Confirmarlo lo perdería para siempre, sin más rastro que una línea de registro.
        doThrow(new IllegalStateException("No se pudo aplicar el producto 1688-987: categoría desconocida"))
                .when(catalogo).applyProductSheetFromBus(any(), anyInt());

        assertThatThrownBy(() -> consumidor.receiveProduct(json(CertifiedProduct.de(ficha()))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("1688-987");
        verify(bus, never()).send(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("Una ficha con la aduana incompleta se descarta YA, con su identificador y su motivo")
    void rejectedProductSheetGoesToRejectionsWithItsReason() {
        // Qué se rompería: la ficha incompleta entraba ACTIVE en producción y el fallo aparecía con un
        // pedido cobrado; o, si solo se lanzaba, se reintentaba cinco veces sin dejar motivo propio.
        doThrow(new ProductSheetRejectedException("1688-987", "ADUANA_INCOMPLETA: 1688-987: falta partida arancelaria"))
                .when(catalogo).applyProductSheetFromBus(any(), anyInt());

        consumidor.receiveProduct(json(CertifiedProduct.de(ficha())));

        ArgumentCaptor<Object> rejection = ArgumentCaptor.captor();
        verify(bus).send(eq(BusEvent.DESCARTES), eq("1688-987"), rejection.capture());
        RejectedProduct sent = (RejectedProduct) rejection.getValue();
        assertThat(sent.externalId()).isEqualTo("1688-987");
        assertThat(sent.motivo()).startsWith("ADUANA_INCOMPLETA");
    }

    @Test
    @DisplayName("Si el descarte no llega al broker el mensaje NO se da por procesado")
    void withoutRejectionAckItIsRetried() {
        doThrow(new ProductSheetRejectedException("1688-987", "ADUANA_INCOMPLETA: x")).when(catalogo)
                .applyProductSheetFromBus(any(), anyInt());
        when(bus.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker caído")));

        assertThatThrownBy(() -> consumidor.receiveProduct(json(CertifiedProduct.de(ficha()))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("1688-987");
    }

    @Test
    @DisplayName("Un producto retirado se PAUSA, nunca se borra")
    void withdrawalPausesInsteadOfDeleting() {
        // Borrarlo se llevaría por delante el historial de los pedidos que ya lo compraron.
        UUID id = UUID.randomUUID();
        ProductEntity p = ProductEntity.builder().externalId("1688-987").build();
        p.setId(id);
        when(productos.findFirstByExternalId("1688-987")).thenReturn(Optional.of(p));

        consumidor.receiveWithdrawal(json(WithdrawnProduct.de("1688-987", "abrigo", "prohibido")));

        verify(catalogo).updateStatus(id, ProductStatus.PAUSED);
    }

    @Test
    @DisplayName("Retirar algo que aquí nunca existió no es un error")
    void withdrawalOfUnknownProduct() {
        when(productos.findFirstByExternalId("1688-000")).thenReturn(Optional.empty());

        consumidor.receiveWithdrawal(json(WithdrawnProduct.de("1688-000", "nada", "prohibido")));

        verify(catalogo, never()).updateStatus(any(UUID.class), any(ProductStatus.class));
    }

    @Test
    @DisplayName("Un mensaje ilegible se registra entero y no se da por procesado")
    void unreadableMessage() {
        assertThatThrownBy(() -> consumidor.receiveProduct("no soy json")).isInstanceOf(IllegalArgumentException.class);
    }

    private BulkProductDtoIn ficha() {
        BulkProductDtoIn d = new BulkProductDtoIn();
        d.setExternalId("1688-987");
        d.setTitleEs("Abrigo de lana");
        d.setCategorySlug("moda-mujer-abrigos");
        return d;
    }

    /** Serializa el evento como viaja de verdad por el bus: texto plano. */
    private String json(Object event) {
        try {
            return MAPPER.writeValueAsString(event);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
