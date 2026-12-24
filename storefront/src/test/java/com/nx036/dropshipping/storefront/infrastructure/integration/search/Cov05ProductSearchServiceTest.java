package com.nx036.dropshipping.storefront.infrastructure.integration.search;

import com.nx036.dropshipping.catalog.application.service.AppHiddenCategories;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.ProductIndexer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.ShardStatistics;
import org.opensearch.client.opensearch._types.query_dsl.BoolQuery;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import org.opensearch.client.opensearch.core.search.HitsMetadata;
import org.opensearch.client.opensearch.core.search.TotalHits;
import org.opensearch.client.opensearch.core.search.TotalHitsRelation;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;

/**
 * Búsqueda de productos contra OpenSearch. Se fija el saneado de la paginación (un {@code size}
 * disparatado o negativo no puede llegar al motor ni convertirse en un 500), el filtro de imagen que
 * comparte criterio con el escaparate, y que un motor caído devuelva un resultado vacío en vez de
 * tumbar la página de búsqueda.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov05ProductSearchServiceTest {

    @Mock
    OpenSearchClient client;
    @Mock
    ProductIndexer indexer;
    /** Sin cabecera de la app no oculta nada: el mock devuelve un conjunto vacío. */
    @Mock
    AppHiddenCategories hiddenCategories;

    @InjectMocks
    ProductSearchService service;

    @BeforeEach
    void setUp() {
        // El índice ya no es un campo del servicio: su nombre lleva la versión del esquema y lo resuelve
        // el indexador, para que un cambio de analizadores no exija tocar la configuración.
        org.mockito.Mockito.lenient().when(indexer.indexName()).thenReturn("products-v2");
    }

    @SuppressWarnings("rawtypes")
    private SearchResponse<Map> response(Long total, List<Hit<Map>> hits) {
        HitsMetadata.Builder<Map> meta = new HitsMetadata.Builder<Map>().hits(hits);
        if (total != null) {
            meta.total(new TotalHits.Builder().value(total).relation(TotalHitsRelation.Eq).build());
        }
        return new SearchResponse.Builder<Map>().took(4).timedOut(false)
                .shards(new ShardStatistics.Builder().total(1).successful(1).failed(0).build()).hits(meta.build())
                .build();
    }

    @SuppressWarnings("rawtypes")
    private Hit<Map> hit(String id, double score, Map<String, Object> source) {
        return new Hit.Builder<Map>().index("products").id(id).score(score).source(source).build();
    }

    @SuppressWarnings("rawtypes")
    private void stubSearch(SearchResponse<Map> response) throws IOException {
        // doReturn en vez de when().thenReturn(): search() es genérico y con when() el compilador
        // resuelve TDocument a Object, con lo que la respuesta tipada no encajaría.
        doReturn(response).when(client).search(any(SearchRequest.class), any());
    }

    private SearchRequest capturedRequest() throws IOException {
        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(client).search(captor.capture(), any());
        return captor.getValue();
    }

    /* ===================== saneado de la paginación ===================== */

    @ParameterizedTest
    @CsvSource({"-10,1", "0,1", "20,20", "100,100", "5000,100"})
    @DisplayName("el tamaño de página se acota por arriba y por abajo antes de llegar al motor")
    void thePageSizeIsCapped(int requested, int expected) throws IOException {
        stubSearch(response(0L, List.of()));

        service.searchTyped("camisa", "es", 0, requested);

        // Un size negativo llegaba tal cual a OpenSearch y su error salía como 500 al usuario.
        assertThat(capturedRequest().size()).isEqualTo(expected);
    }

    /**
     * Cuántas cláusulas de PREFIJO lleva la consulta, recorriendo el árbol.
     *
     * <p>Se mira el árbol y no {@code toString()}: {@code SearchRequest} no serializa su consulta ahí
     * —devuelve la referencia del objeto—, así que una aserción sobre ese texto pasa o falla por
     * motivos que no tienen que ver con la pregunta que se le hace al motor.
     */
    private static int prefixClauses(SearchRequest request) {
        return countPrefixes(request.query());
    }

    private static int countPrefixes(Query q) {
        if (q == null) {
            return 0;
        }
        if (q.isMatchPhrasePrefix()) {
            return 1;
        }
        if (!q.isBool()) {
            return 0;
        }
        BoolQuery b = q.bool();
        return Stream.of(b.must(), b.should(), b.filter(), b.mustNot()).flatMap(List::stream)
                .mapToInt(Cov05ProductSearchServiceTest::countPrefixes).sum();
    }

    /* ===================== búsqueda mientras se escribe ===================== */

    /**
     * Lo que se vino a arreglar (12-oct-2026): {@code match} exige la palabra ENTERA. Medido contra
     * preproducción, «zapatilla» devolvía 1.591 productos y «zapatil» CERO. Como el escaparate consulta
     * en cada tecla, quien busca ve «ningún producto coincide» durante todo el tecleo y se rinde antes
     * de terminar la palabra — que es exactamente lo que se reportó.
     *
     * <p>Se comprueba sobre la consulta que SALE hacia el motor, no sobre resultados simulados: lo que
     * falló es la forma de la pregunta.
     */
    @Test
    @DisplayName("una palabra a medias se pregunta también como PREFIJO")
    void aHalfTypedWordGoesAsPrefix() throws IOException {
        // UN acierto, no cero: con cero el servicio lanza la segunda pasada (la amplia) y entonces
        // hay dos llamadas al motor, no una. Lo que se mira aquí es la forma de la PRIMERA.
        stubSearch(response(1L, List.of(hit("11111111-1111-1111-1111-111111111111", 1.0, Map.of()))));

        service.searchRelevantIds("zapatil", "es");

        assertThat(prefixClauses(capturedRequest())).isPositive();
    }

    /**
     * Con una o dos letras el prefijo casa con casi todo —«za» traía medio catálogo— y el resultado
     * deja de significar nada. Por debajo del umbral la cláusula no se añade.
     */
    @Test
    @DisplayName("con una o dos letras NO se pregunta por prefijo")
    void withTwoLettersThereIsNoPrefix() throws IOException {
        stubSearch(response(1L, List.of(hit("11111111-1111-1111-1111-111111111111", 1.0, Map.of()))));

        service.searchRelevantIds("za", "es");

        assertThat(prefixClauses(capturedRequest())).isZero();
    }

    /**
     * El umbral mira la ÚLTIMA palabra, que es la que se está tecleando: en «botas de ago» lo corto va
     * al final y aun así merece prefijo, mientras que «botas de a» no.
     */
    @Test
    @DisplayName("el umbral se aplica a la última palabra, que es la que se escribe")
    void theThresholdLooksAtTheLastWord() throws IOException {
        stubSearch(response(1L, List.of(hit("11111111-1111-1111-1111-111111111111", 1.0, Map.of()))));
        service.searchRelevantIds("botas de ago", "es");
        assertThat(prefixClauses(capturedRequest())).isPositive();
    }
}
