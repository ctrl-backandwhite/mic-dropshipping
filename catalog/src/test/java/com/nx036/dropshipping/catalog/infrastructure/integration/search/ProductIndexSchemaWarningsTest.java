package com.nx036.dropshipping.catalog.infrastructure.integration.search;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.generic.Body;
import org.opensearch.client.opensearch.generic.OpenSearchGenericClient;
import org.opensearch.client.opensearch.generic.Request;
import org.opensearch.client.opensearch.generic.Response;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Los avisos del arranque sobre un índice que ya existía.
 *
 * <p>Ninguno de los dos ARREGLA nada, y es deliberado: borrar o cerrar un índice de producción en un
 * arranque, con varias réplicas haciéndolo a la vez, deja el escaparate sin buscador. Lo que hacen es
 * que la carencia DEJE DE SER INVISIBLE, que es lo que de verdad costaba — las dos averías que
 * motivaron estos avisos se descubrieron porque alguien dijo «el buscador no funciona», no por una
 * alarma.
 *
 * <p>Por eso estas pruebas afirman sobre el REGISTRO: el registro es aquí la conducta observable.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("El arranque delata lo que no puede arreglar solo")
class ProductIndexSchemaWarningsTest {

    /** Lo que devuelve un índice creado por la plantilla: con los siete analizadores de búsqueda. */
    private static final String COMPLETE_SETTINGS = """
            {"products-v6":{"settings":{"index":{"analysis":{"analyzer":{
            "nx_es_search":{},"nx_en_search":{},"nx_pt_search":{},"nx_fr_search":{},
            "nx_it_search":{},"nx_de_search":{},"nx_nl_search":{}}}}}}}""";

    @Mock
    OpenSearchClient client;
    @Mock
    OpenSearchGenericClient generic;

    private ProductIndexSchema schema;
    private Logger record;
    private ListAppender<ILoggingEvent> recorder;

    @BeforeEach
    void listensToTheLog() {
        schema = new ProductIndexSchema(client);
        when(client.generic()).thenReturn(generic);
        record = (Logger) LoggerFactory.getLogger(ProductIndexSchema.class);
        recorder = new ListAppender<>();
        recorder.start();
        record.addAppender(recorder);
    }

    @AfterEach
    void stopListening() {
        record.detachAppender(recorder);
    }

    @Test
    @DisplayName("avisa de los idiomas a los que les faltan los sinónimos")
    void warnsAboutLanguagesWithoutSynonyms() throws IOException {
        // Lo que había antes del 12-oct-2026: solo español. En los otros seis un sinónimo da cero, y
        // cero es indistinguible de «no hay ese producto».
        respondsWithTheSettings("""
                {"products-v6":{"settings":{"index":{"analysis":{"analyzer":{"nx_es_search":{}}}}}}}""");

        schema.createIfMissing("products");

        assertThat(avisos()).anyMatch(m -> m.contains("faltan los analizadores de sinónimos") && m.contains("en")
                && m.contains("de") && m.contains("nl"));
    }

    @Test
    @DisplayName("con los siete diccionarios puestos no dice nada")
    void withAllSevenItDoesNotWarn() throws IOException {
        respondsWithTheSettings(COMPLETE_SETTINGS);

        schema.createIfMissing("products");

        assertThat(avisos()).noneMatch(m -> m.contains("sinónimos"));
    }

    /**
     * EL control. Un índice que nació de una indexación adelantada tiene {@code status} como
     * {@code text}, y entonces el filtro {@code term status=ACTIVE} de toda búsqueda no casa con NADA:
     * el buscador devuelve cero siempre. Pasó en producción y no lo delató ningún error.
     */
    @Test
    @DisplayName("grita si el índice no nació de la plantilla")
    void shoutsIfTheIndexIsForeign() throws IOException {
        preparesResponses(COMPLETE_SETTINGS, "{\"status\":{\"mapping\":{\"status\":{\"type\":\"text\"}}}}");

        schema.createIfMissing("products");

        assertThat(errors()).anyMatch(m -> m.contains("NO nació de la plantilla"));
    }

    @Test
    @DisplayName("si el índice es de la plantilla no grita")
    void doesNotShoutWithAHealthyIndex() throws IOException {
        preparesResponses(COMPLETE_SETTINGS, "{\"status\":{\"mapping\":{\"status\":{\"type\":\"keyword\"}}}}");

        schema.createIfMissing("products");

        assertThat(errors()).noneMatch(m -> m.contains("NO nació de la plantilla"));
    }

    /** Un buscador que no contesta no debe hacer ruido como si faltara configuración. */
    @Test
    @DisplayName("si no puede leer los ajustes lo dice sin acusar a nadie")
    void ifItCannotReadTheSettingsItDoesNotAccuse() throws IOException {
        when(generic.execute(any(Request.class))).thenAnswer(invocation -> {
            Request r = invocation.getArgument(0);
            if ("HEAD".equals(r.getMethod())) {
                return respuesta(200, "");
            }
            throw new IOException("opensearch no contesta");
        });

        schema.createIfMissing("products");

        assertThat(avisos()).anyMatch(m -> m.contains("No se pudieron comprobar los analizadores"))
                .noneMatch(m -> m.contains("faltan los analizadores de sinónimos"));
    }

    /* ── Utilidades ───────────────────────────────────────────────────────────────────────────── */

    /** El índice EXISTE (HEAD 200) y devuelve estos ajustes; el mapping sale sano. */
    private void respondsWithTheSettings(String settings) throws IOException {
        preparesResponses(settings, "{\"status\":{\"mapping\":{\"status\":{\"type\":\"keyword\"}}}}");
    }

    private void preparesResponses(String settings, String mappingDeStatus) throws IOException {
        when(generic.execute(any(Request.class))).thenAnswer(invocation -> {
            Request r = invocation.getArgument(0);
            if ("HEAD".equals(r.getMethod())) {
                return respuesta(200, "");
            }
            if (r.getEndpoint().endsWith("/_settings")) {
                return respuesta(200, settings);
            }
            if (r.getEndpoint().contains("_mapping/field/status")) {
                return respuesta(200, mappingDeStatus);
            }
            return respuesta(200, "{}");
        });
    }

    private static Response respuesta(int status, String body) {
        Response r = mock(Response.class);
        when(r.getStatus()).thenReturn(status);
        Body b = mock(Body.class);
        when(b.bodyAsString()).thenReturn(body);
        when(r.getBody()).thenReturn(Optional.of(b));
        return r;
    }

    private List<String> avisos() {
        return mensajes(Level.WARN);
    }

    private List<String> errors() {
        return mensajes(Level.ERROR);
    }

    private List<String> mensajes(Level level) {
        return recorder.list.stream().filter(e -> e.getLevel() == level).map(ILoggingEvent::getFormattedMessage)
                .toList();
    }
}
