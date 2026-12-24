package com.nx036.dropshipping.storefront.application.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.nx036.dropshipping.catalog.application.service.CatalogReindexRunner;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.ProductIndexer;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Relleno del índice tras un cambio de esquema. Si esto no salta, el escaparate queda con la búsqueda
 * degradada al fallback SQL hasta que alguien se acuerde de pulsar "Sincronizar" en el admin.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SearchIndexBootstrapTest {

    @Mock
    ProductIndexer productIndexer;
    @Mock
    ProductRepository productRepository;
    @Mock
    CatalogReindexRunner reindexRunner;

    @InjectMocks
    SearchIndexBootstrap bootstrap;

    private Logger record;
    private ListAppender<ILoggingEvent> recorder;

    @BeforeEach
    void listensToTheLog() {
        record = (Logger) LoggerFactory.getLogger(SearchIndexBootstrap.class);
        recorder = new ListAppender<>();
        recorder.start();
        record.addAppender(recorder);
    }

    @AfterEach
    void stopListening() {
        record.detachAppender(recorder);
    }

    @Test
    void aNewlyCreatedIndexIsFilledInTheBackground() {
        activate(true);
        when(productIndexer.isFreshlyCreated()).thenReturn(true);
        when(reindexRunner.tryAcquire()).thenReturn(true);

        bootstrap.reindexWhenIndexIsNew();

        verify(reindexRunner).runAsync();
    }

    /** Índice que ya existía = ya tiene datos: reindexar en cada arranque sería un barrido inútil. */
    @Test
    void ifTheIndexAlreadyExistedItIsNotReindexed() {
        activate(true);
        when(productIndexer.isFreshlyCreated()).thenReturn(false);

        bootstrap.reindexWhenIndexIsNew();

        verify(reindexRunner, never()).runAsync();
    }

    /** Con un reindexado manual ya en curso no se lanza otro encima. */
    @Test
    void doesNotOverlapWithARunningReindex() {
        activate(true);
        when(productIndexer.isFreshlyCreated()).thenReturn(true);
        when(reindexRunner.tryAcquire()).thenReturn(false);

        bootstrap.reindexWhenIndexIsNew();

        verify(reindexRunner, never()).runAsync();
    }

    /** El interruptor de configuración manda (los tests y los arranques de emergencia lo apagan). */
    @Test
    void disabledByConfigurationDoesNothing() {
        activate(false);
        when(productIndexer.isFreshlyCreated()).thenReturn(true);

        bootstrap.reindexWhenIndexIsNew();

        verify(reindexRunner, never()).runAsync();
    }

    /* ── El índice que se quedó a medias ──────────────────────────────────────────────────────── */

    /**
     * El caso real, dos veces: en preproducción el índice se quedó con 2.499 de 7.646 productos en
     * septiembre, y con 6.734 de 11.968 el 12-oct-2026 porque la pasada que lo puebla se cortó —corre
     * dentro del proceso y un despliegue se lleva el pod por delante—. No hubo ni un error en el
     * registro; el síntoma llegó como «el buscador no funciona», porque los que faltan no se encuentran
     * aunque el listado —que no pasa por el índice— sí los enseñe.
     *
     * <p>La primera vez esto solo AVISABA, y el aviso no lo leyó nadie. Ahora rellena lo que falta.
     */
    @Test
    void aHalfBuiltIndexIsCompletedAtStartup() {
        activate(true);
        when(productIndexer.isFreshlyCreated()).thenReturn(false);
        when(productIndexer.indexName()).thenReturn("products-v6");
        when(productIndexer.documentCount()).thenReturn(2_499L);
        when(productRepository.count()).thenReturn(7_646L);
        when(reindexRunner.tryAcquire()).thenReturn(true);

        bootstrap.reindexWhenIndexIsNew();

        assertThat(warnings()).anyMatch(m -> m.contains("INCOMPLETO"));
        verify(reindexRunner).completeAsync();
        // Rellena, pero NO reconstruye: reconstruir purga, y con varias réplicas todas purgarían a la
        // vez dejando el buscador vacío mientras compiten.
        verify(reindexRunner, never()).runAsync();
    }

    /**
     * Con un reindexado completo ya en curso no se rellena encima: ese sí purga, y mientras purga «lo
     * que falta» es el catálogo entero, así que las dos pasadas se pelearían por el mismo índice.
     */
    @Test
    void itIsNotCompletedIfAReindexIsAlreadyRunning() {
        activate(true);
        when(productIndexer.isFreshlyCreated()).thenReturn(false);
        when(productIndexer.indexName()).thenReturn("products-v6");
        when(productIndexer.documentCount()).thenReturn(2_499L);
        when(productRepository.count()).thenReturn(7_646L);
        when(reindexRunner.tryAcquire()).thenReturn(false);

        bootstrap.reindexWhenIndexIsNew();

        verify(reindexRunner, never()).completeAsync();
    }

    /** Un índice completo no dice nada: una alarma que salta siempre deja de leerse. */
    @Test
    void aCompleteIndexReportsNothing() {
        activate(true);
        when(productIndexer.isFreshlyCreated()).thenReturn(false);
        when(productIndexer.documentCount()).thenReturn(7_640L);
        when(productRepository.count()).thenReturn(7_646L);

        bootstrap.reindexWhenIndexIsNew();

        assertThat(warnings()).isEmpty();
        verify(reindexRunner, never()).completeAsync();
    }

    /**
     * Con el buscador caído no se cuenta como índice vacío. Si contara, cada arranque con OpenSearch
     * inaccesible gritaría que el índice está incompleto — justo cuando el aviso no ayuda a nadie.
     */
    @Test
    void withTheSearchEngineDownNothingIsReported() {
        activate(true);
        when(productIndexer.isFreshlyCreated()).thenReturn(false);
        when(productIndexer.documentCount()).thenReturn(-1L);

        bootstrap.reindexWhenIndexIsNew();

        assertThat(warnings()).isEmpty();
        verify(reindexRunner, never()).completeAsync();
        verify(productRepository, never()).count();
    }

    /** Un catálogo vacío tampoco: cero de cero está completo, y avisar sería ruido en cada entorno nuevo. */
    @Test
    void anEmptyCatalogReportsNothing() {
        activate(true);
        when(productIndexer.isFreshlyCreated()).thenReturn(false);
        when(productIndexer.documentCount()).thenReturn(0L);
        when(productRepository.count()).thenReturn(0L);

        bootstrap.reindexWhenIndexIsNew();

        assertThat(warnings()).isEmpty();
        verify(reindexRunner, never()).completeAsync();
    }

    private List<String> warnings() {
        return recorder.list.stream().filter(e -> e.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private void activate(boolean valor) {
        ReflectionTestUtils.setField(bootstrap, "autoReindex", valor);
    }
}
