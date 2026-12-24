package com.nx036.dropshipping.storefront.application.service;

import com.nx036.dropshipping.catalog.application.service.CatalogReindexRunner;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.ProductIndexer;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Rellena el índice de búsqueda cuando acaba de crearse.
 *
 * <p>El esquema del índice está versionado ({@code products-v2}): al cambiar los analizadores no se puede
 * modificar el índice existente, hay que crear uno nuevo — y nace vacío. Sin esto, tras el despliegue la
 * búsqueda quedaría degradada al fallback SQL hasta que alguien pulsase "Sincronizar" en el admin, y nadie
 * se enteraría de que hay que hacerlo. Se reindexa una sola vez, en el arranque en que se creó el índice.
 *
 * <p>Va en segundo plano, reutilizando el mismo runner que el botón del admin, así que el arranque no se
 * bloquea; y respeta su cerrojo, de modo que no se solapa con un reindexado manual.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SearchIndexBootstrap {

    /**
     * Por debajo de esta parte del catálogo se avisa de que el índice está incompleto.
     *
     * <p>No se exige coincidencia exacta: siempre hay productos que no llegan al índice por su cuenta —sin
     * imagen espejada, retirados a media pasada—, y una alarma que salta siempre deja de leerse.
     */
    private static final double MIN_INDEXED_SHARE = 0.9;

    private final ProductIndexer productIndexer;
    private final ProductRepository productRepository;
    private final CatalogReindexRunner reindexRunner;

    /** Se desactiva en los tests: allí el índice se crea y se puebla a mano, sin barridos de fondo. */
    @Value("${nexadrop.search.auto-reindex:true}")
    private boolean autoReindex;

    @EventListener(ApplicationReadyEvent.class)
    public void reindexWhenIndexIsNew() {
        if (!autoReindex) {
            return;
        }
        if (!productIndexer.isFreshlyCreated()) {
            completeIndexIfPartial();
            return;
        }
        if (!reindexRunner.tryAcquire()) {
            log.info("::> [SEARCH] índice nuevo, pero ya hay un reindexado en curso");
            return;
        }
        log.info("::> [SEARCH] índice '{}' recién creado — reindexando el catálogo en segundo plano",
                productIndexer.indexName());
        reindexRunner.runAsync();
    }

    /**
     * Completa el índice cuando tiene MENOS productos de los que hay en el catálogo.
     *
     * <p>El reindexado automático de arriba corre UNA vez: en el arranque que crea el índice. Si esa pasada
     * se corta a medias —un despliegue, un reinicio, el buscador que se cae— el índice se queda incompleto
     * sin un solo error en el registro. Pasó dos veces en preproducción: 2.499 de 7.646 productos en
     * septiembre, y 6.734 de 11.968 el 12-oct-2026, cortado por el despliegue de otro cambio. El síntoma
     * que llega no es una alarma sino «el buscador no funciona» — porque los productos que faltan no se
     * pueden encontrar, aunque el listado sí los enseñe (ese no pasa por el índice).
     *
     * <p><b>Antes solo avisaba, y no bastaba.</b> El aviso pedía reconstruir desde el panel, y eso es una
     * persona leyendo una línea de registro: la primera vez nadie la leyó y el índice siguió incompleto
     * hasta que el usuario dijo que la búsqueda no devolvía nada. Lo que no se podía hacer solo era
     * RECONSTRUIR, porque {@code reindexAll} purga antes de repoblar y, con varias réplicas, todas
     * purgarían al arrancar y el buscador se quedaría vacío mientras compiten. Rellenar solo lo que falta
     * no purga y es idempotente, así que sí puede correr sin cerrojo entre réplicas.
     */
    private void completeIndexIfPartial() {
        long enElIndice = productIndexer.documentCount();
        if (enElIndice < 0) {
            return;
        }
        long enElCatalogo = productRepository.count();
        if (enElCatalogo == 0 || enElIndice >= enElCatalogo * MIN_INDEXED_SHARE) {
            return;
        }
        log.warn(
                "::> [SEARCH] el índice '{}' está INCOMPLETO: {} documentos para {} productos del catálogo "
                        + "— completando en segundo plano los que faltan",
                productIndexer.indexName(), enElIndice, enElCatalogo);
        if (!reindexRunner.tryAcquire()) {
            log.info("::> [SEARCH] índice incompleto, pero ya hay un reindexado en curso que lo repoblará");
            return;
        }
        reindexRunner.completeAsync();
    }
}
