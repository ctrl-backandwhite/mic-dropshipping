package com.nexaplatform.dropshipping.infrastructure.integration.bus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.api.dto.in.BulkProductDtoIn;
import com.nexaplatform.dropshipping.application.service.FichaRechazadaException;
import com.nexaplatform.dropshipping.application.usecase.CatalogUseCase;
import com.nexaplatform.dropshipping.domain.enums.ProductStatus;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CategoryEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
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
class CatalogoBusConsumerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    private CatalogUseCase catalogo;
    private com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository categorias;
    private ProductRepository productos;
    private KafkaTemplate<String, Object> bus;
    private CatalogoBusConsumer consumidor;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        bus = mock(KafkaTemplate.class);
        when(bus.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(null));
        catalogo = mock(CatalogUseCase.class);
        categorias = mock(com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository.class);
        productos = mock(ProductRepository.class);
        consumidor = new CatalogoBusConsumer(catalogo, categorias, productos, bus);
    }

    @Test
    @DisplayName("Una categoría raíz se aplica con su código y sus idiomas")
    void categoriaRaiz() {
        consumidor.recibirCategoria(json(
                CategoriaPublicada.de("moda-mujer", Map.of("es", "Mujer", "en", "Women", "zh", "女装"), null, true)));

        ArgumentCaptor<Map<String, String>> nombres = ArgumentCaptor.captor();
        verify(catalogo).aplicarCategoriaDelBus(eq("moda-mujer"), isNull(), eq("女装"), eq(true), nombres.capture());
        // El chino va en su propio campo; repetirlo entre las traducciones crearía una fila de
        // traducción al chino que el escaparate no espera.
        assertThat(nombres.getValue()).containsEntry("es", "Mujer").doesNotContainKey("zh");
    }

    @Test
    @DisplayName("El padre se resuelve por su CÓDIGO, porque el identificador de origen no existe aquí")
    void resuelveElPadrePorCodigo() {
        UUID idPadre = UUID.randomUUID();
        CategoryEntity padre = CategoryEntity.builder().slug("moda-mujer").build();
        padre.setId(idPadre);
        when(categorias.findBySlug("moda-mujer")).thenReturn(Optional.of(padre));

        consumidor.recibirCategoria(
                json(CategoriaPublicada.de("moda-mujer-abrigos", Map.of("es", "Abrigos"), "moda-mujer", true)));

        verify(catalogo).aplicarCategoriaDelBus(eq("moda-mujer-abrigos"), eq(idPadre), isNull(), eq(true), any());
    }

    @Test
    @DisplayName("Si el padre aún no ha llegado se reintenta, en vez de colgarla de la raíz")
    void sinPadreSeReintenta() {
        // Crearla sin padre dejaría la rama colgando de la raíz del escaparate, y el árbol torcido
        // no da ningún error: simplemente queda mal, y nadie lo ve hasta que alguien navega.
        when(categorias.findBySlug("moda-mujer")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> consumidor.recibirCategoria(
                json(CategoriaPublicada.de("moda-mujer-abrigos", Map.of("es", "Abrigos"), "moda-mujer", true))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("moda-mujer");
        verify(catalogo, never()).aplicarCategoriaDelBus(any(), any(), any(), anyBoolean(), any());
    }

    @Test
    @DisplayName("El producto se aplica con el importador de siempre, que ya espeja las imágenes")
    void productoSeAplicaConElImportador() {
        consumidor.recibirProducto(json(ProductoCertificado.de(ficha())));

        ArgumentCaptor<BulkProductDtoIn> captor = ArgumentCaptor.captor();
        verify(catalogo).aplicarFichaDelBus(captor.capture(), eq(EventoBus.VERSION));
        assertThat(captor.getValue().getExternalId()).isEqualTo("1688-987");
    }

    @Test
    @DisplayName("La versión del evento llega al importador: decide si lo recibido manda")
    void laVersionDelEventoLlegaAlImportador() {
        // Qué se rompería: un mensaje de la v3 que sigue en el tema (retiene 30 días) se trataría como v4 y
        // vaciaría campos que esa ficha simplemente no traía.
        String antiguo = json(ProductoCertificado.de(ficha())).replace("\"version\":" + EventoBus.VERSION,
                "\"version\":3");

        consumidor.recibirProducto(antiguo);

        verify(catalogo).aplicarFichaDelBus(any(), eq(3));
    }

    @Test
    @DisplayName("Un campo que este consumidor no conoce no vuelve ilegible el mensaje")
    void unCampoDeUnaVersionPosteriorNoRompeLaLectura() {
        String conCampoNuevo = json(ProductoCertificado.de(ficha())).replace("\"evento\":",
                "\"campoDelFuturo\":1,\"evento\":");

        consumidor.recibirProducto(conCampoNuevo);

        verify(catalogo).aplicarFichaDelBus(any(), anyInt());
    }

    @Test
    @DisplayName("Si el producto no entra, NO se da por bueno: se reintenta")
    void productoFallidoSeReintenta() {
        // Confirmarlo lo perdería para siempre, sin más rastro que una línea de registro.
        doThrow(new IllegalStateException("No se pudo aplicar el producto 1688-987: categoría desconocida"))
                .when(catalogo).aplicarFichaDelBus(any(), anyInt());

        assertThatThrownBy(() -> consumidor.recibirProducto(json(ProductoCertificado.de(ficha()))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("1688-987");
        verify(bus, never()).send(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("Una ficha con la aduana incompleta se descarta YA, con su identificador y su motivo")
    void fichaRechazadaVaADescartesConSuMotivo() {
        // Qué se rompería: la ficha incompleta entraba ACTIVE en producción y el fallo aparecía con un
        // pedido cobrado; o, si solo se lanzaba, se reintentaba cinco veces sin dejar motivo propio.
        doThrow(new FichaRechazadaException("1688-987", "ADUANA_INCOMPLETA: 1688-987: falta partida arancelaria"))
                .when(catalogo).aplicarFichaDelBus(any(), anyInt());

        consumidor.recibirProducto(json(ProductoCertificado.de(ficha())));

        ArgumentCaptor<Object> descarte = ArgumentCaptor.captor();
        verify(bus).send(eq(EventoBus.DESCARTES), eq("1688-987"), descarte.capture());
        ProductoDescartado enviado = (ProductoDescartado) descarte.getValue();
        assertThat(enviado.externalId()).isEqualTo("1688-987");
        assertThat(enviado.motivo()).startsWith("ADUANA_INCOMPLETA");
    }

    @Test
    @DisplayName("Si el descarte no llega al broker el mensaje NO se da por procesado")
    void sinConfirmacionDelDescarteSeReintenta() {
        doThrow(new FichaRechazadaException("1688-987", "ADUANA_INCOMPLETA: x")).when(catalogo)
                .aplicarFichaDelBus(any(), anyInt());
        when(bus.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker caído")));

        assertThatThrownBy(() -> consumidor.recibirProducto(json(ProductoCertificado.de(ficha()))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("1688-987");
    }

    @Test
    @DisplayName("Un producto retirado se PAUSA, nunca se borra")
    void retiradaPausaEnVezDeBorrar() {
        // Borrarlo se llevaría por delante el historial de los pedidos que ya lo compraron.
        UUID id = UUID.randomUUID();
        ProductEntity p = ProductEntity.builder().externalId("1688-987").build();
        p.setId(id);
        when(productos.findFirstByExternalId("1688-987")).thenReturn(Optional.of(p));

        consumidor.recibirRetirada(json(ProductoRetirado.de("1688-987", "abrigo", "prohibido")));

        verify(catalogo).updateStatus(id, ProductStatus.PAUSED);
    }

    @Test
    @DisplayName("Retirar algo que aquí nunca existió no es un error")
    void retiradaDeProductoDesconocido() {
        when(productos.findFirstByExternalId("1688-000")).thenReturn(Optional.empty());

        consumidor.recibirRetirada(json(ProductoRetirado.de("1688-000", "nada", "prohibido")));

        verify(catalogo, never()).updateStatus(any(UUID.class), any(ProductStatus.class));
    }

    @Test
    @DisplayName("Un mensaje ilegible se registra entero y no se da por procesado")
    void mensajeIlegible() {
        assertThatThrownBy(() -> consumidor.recibirProducto("no soy json"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private BulkProductDtoIn ficha() {
        BulkProductDtoIn d = new BulkProductDtoIn();
        d.setExternalId("1688-987");
        d.setTitleEs("Abrigo de lana");
        d.setCategorySlug("moda-mujer-abrigos");
        return d;
    }

    /** Serializa el evento como viaja de verdad por el bus: texto plano. */
    private String json(Object evento) {
        try {
            return MAPPER.writeValueAsString(evento);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
