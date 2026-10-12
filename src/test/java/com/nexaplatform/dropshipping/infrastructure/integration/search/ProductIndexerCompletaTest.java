package com.nexaplatform.dropshipping.infrastructure.integration.search;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductAttributeRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.OpenSearchException;
import org.opensearch.client.opensearch._types.ErrorResponse;
import org.opensearch.client.opensearch.core.DeleteByQueryRequest;
import org.opensearch.client.opensearch.core.IndexRequest;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import org.opensearch.client.opensearch.core.search.HitsMetadata;
import org.opensearch.client.opensearch.core.search.TotalHitsRelation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La reparación de un índice que se quedó a medias.
 *
 * <p>QUÉ SE ROMPÍA. La pasada que puebla el índice corre DENTRO del proceso del backend, así que
 * cualquier despliegue la corta por donde vaya y nadie la reintenta. Preproducción se quedó así dos
 * veces —2.499 de 7.646 en septiembre de 2026 y 6.734 de 11.968 el 12 de octubre— y en ninguna hubo un
 * error en el registro: el síntoma que llegó fue «el buscador no devuelve nada por los nombres»,
 * porque un producto que no está en el índice no se encuentra aunque el listado sí lo enseñe.
 *
 * <p>Lo que estas pruebas fijan es que la reparación sea SEGURA de correr sola en varias réplicas a la
 * vez: que escriba solo lo que falta y que NO purgue. Si alguien le añadiera una purga «para que quede
 * igual que la base», todas las réplicas purgarían al arrancar y el buscador se quedaría vacío
 * mientras compiten — que es justo el motivo por el que esto no usa {@code reindexAll}.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("El índice incompleto se completa sin purgarlo")
class ProductIndexerCompletaTest {

    private static final String INDEX = "products-v6";
    /** El mismo tamaño de página que usa el indexador: si allí cambia, la prueba de paginación lo dice. */
    private static final int PAGINA = 2_000;

    @Mock
    OpenSearchClient client;
    @Mock
    ProductRepository productRepository;
    @Mock
    ProductAttributeRepository productAttributeRepository;
    @Mock
    ProductIndexSchema schema;
    @Mock
    PlatformTransactionManager gestorDeTransacciones;

    @InjectMocks
    ProductIndexer indexer;

    @BeforeEach
    void preparaElIndexador() throws Exception {
        Field f = ProductIndexer.class.getDeclaredField("index");
        f.setAccessible(true);
        f.set(indexer, INDEX);
        when(productAttributeRepository.findByProduct_Id(any())).thenReturn(List.of());
    }

    @Test
    @DisplayName("indexa SOLO los que faltan y no toca los que ya estaban")
    void indexaSoloLosQueFaltan() throws Exception {
        UUID yaEstaba = UUID.randomUUID();
        UUID falta1 = UUID.randomUUID();
        UUID falta2 = UUID.randomUUID();
        enElCatalogo(yaEstaba, falta1, falta2);
        enElIndice(yaEstaba);

        int puestos = indexer.completaLosQueFaltan();

        assertThat(puestos).isEqualTo(2);
        List<String> indexados = idsIndexados();
        assertThat(indexados).containsExactlyInAnyOrder(falta1.toString(), falta2.toString())
                .doesNotContain(yaEstaba.toString());
    }

    /**
     * EL control de esta clase. Purgar es lo que hace que {@code reindexAll} no se pueda lanzar solo en
     * producción; si esta pasada purgara, la auto-reparación del arranque vaciaría el buscador.
     */
    @Test
    @DisplayName("nunca purga el índice")
    void nuncaPurga() throws Exception {
        enElCatalogo(UUID.randomUUID());
        enElIndice();

        indexer.completaLosQueFaltan();

        verify(client, never()).deleteByQuery(any(DeleteByQueryRequest.class));
        verify(client, never()).deleteByQuery(any(Function.class));
    }

    @Test
    @DisplayName("con el índice ya completo no escribe nada")
    void conElIndiceCompletoNoEscribeNada() throws Exception {
        UUID uno = UUID.randomUUID();
        enElCatalogo(uno);
        enElIndice(uno);

        assertThat(indexer.completaLosQueFaltan()).isZero();
        verify(client, never()).index(any(IndexRequest.class));
    }

    /**
     * Si no se puede leer el índice, «lo que falta» sería el catálogo entero y esto se convertiría en un
     * reindexado a ciegas: con el buscador a medio arrancar escribiría 12.000 documentos sin necesidad, y
     * con una respuesta que no se entiende podría hacerlo en el índice equivocado. Devuelve -1 y no toca
     * nada; el arranque lo reintentará la próxima vez.
     */
    @Test
    @DisplayName("si no puede leer el índice no indexa nada y lo dice")
    void siNoPuedeLeerElIndiceNoIndexaNada() throws Exception {
        enElCatalogo(UUID.randomUUID(), UUID.randomUUID());
        when(client.search(any(Function.class), eq(Map.class)))
                .thenThrow(new OpenSearchException(new ErrorResponse.Builder().status(503)
                        .error(e -> e.type("search_phase_execution_exception").reason("no disponible")).build()));

        assertThat(indexer.completaLosQueFaltan()).isEqualTo(-1);
        verify(client, never()).index(any(IndexRequest.class));
    }

    /**
     * El catálogo ya pasa de 11.000 productos y {@code max_result_window} corta en 20.000, así que leer
     * «qué hay en el índice» de una sola petición dejaría de funcionar sin avisar: la pasada vería menos
     * productos indexados de los que hay y reescribiría miles de documentos en cada arranque.
     */
    @Test
    @DisplayName("pagina cuando el índice no cabe en una respuesta")
    void paginaCuandoNoCabeEnUnaRespuesta() throws Exception {
        List<UUID> enIndice = new ArrayList<>();
        for (int i = 0; i < PAGINA + 1; i++) {
            enIndice.add(UUID.randomUUID());
        }
        UUID falta = UUID.randomUUID();
        List<UUID> catalogo = new ArrayList<>(enIndice);
        catalogo.add(falta);
        enElCatalogo(catalogo.toArray(UUID[]::new));

        // Dos páginas: la primera llena (hay más), la segunda con el resto.
        when(client.search(any(Function.class), eq(Map.class)))
                .thenReturn(respuestaCon(enIndice.subList(0, PAGINA)))
                .thenReturn(respuestaCon(enIndice.subList(PAGINA, enIndice.size())));

        int puestos = indexer.completaLosQueFaltan();

        verify(client, times(2)).search(any(Function.class), eq(Map.class));
        assertThat(puestos).isEqualTo(1);
        assertThat(idsIndexados()).containsExactly(falta.toString());
    }

    /* ── Utilidades ───────────────────────────────────────────────────────────────────────────── */

    private void enElCatalogo(UUID... ids) {
        when(productRepository.findAllIds()).thenReturn(List.of(ids));
        for (UUID id : ids) {
            ProductEntity p = new ProductEntity();
            ReflectionTestUtils.setField(p, "id", id);
            when(productRepository.findWithDetailsById(id)).thenReturn(Optional.of(p));
        }
    }

    private void enElIndice(UUID... ids) throws Exception {
        when(client.search(any(Function.class), eq(Map.class))).thenReturn(respuestaCon(List.of(ids)));
    }

    private SearchResponse<Map> respuestaCon(List<UUID> ids) {
        List<Hit<Map>> hits = new ArrayList<>();
        for (UUID id : ids) {
            // El `sort` es el cursor de search_after: sin él la segunda página no sabría por dónde seguir.
            hits.add(Hit.of(h -> h.index(INDEX).id(id.toString()).sort(List.of(id.toString()))));
        }
        HitsMetadata<Map> meta = HitsMetadata.of(m -> m.hits(hits)
                .total(t -> t.value(hits.size()).relation(TotalHitsRelation.Eq)));
        return SearchResponse.searchResponseOf(r -> r.took(1).timedOut(false)
                .shards(s -> s.total(1).successful(1).failed(0)).hits(meta));
    }

    private List<String> idsIndexados() throws Exception {
        ArgumentCaptor<IndexRequest<?>> captor = ArgumentCaptor.forClass(IndexRequest.class);
        verify(client, org.mockito.Mockito.atLeast(0)).index(captor.capture());
        return captor.getAllValues().stream().map(IndexRequest::id).toList();
    }
}
