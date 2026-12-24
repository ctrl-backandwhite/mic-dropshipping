package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.catalog.api.mapper.ProductListFilters;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.storefront.api.StorefrontCatalogApi;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_LIST;

/**
 * Mantiene calientes las respuestas que abre TODO el mundo al entrar.
 *
 * <h2>El problema que resuelve</h2>
 *
 * <p>La caché funciona: la portada tarda 3-6 segundos la primera vez y 0,03 la segunda. El problema
 * nunca fue la segunda — es que casi nadie llegaba a ser la segunda. Tres cosas conspiraban:
 *
 * <ul>
 *   <li>La caché es <b>por réplica</b> (Caffeine vive dentro de la JVM), así que cada réplica tiene
 *       que calentarse por su cuenta y un visitante puede caer en la fría.</li>
 *   <li>Caduca a los <b>5 minutos</b>, de modo que cada cinco minutos alguien vuelve a pagar la
 *       primera vez.</li>
 *   <li>La clave incluye idioma, divisa, canal, país y rol, así que hay muchas entradas distintas y
 *       cada una se calienta sola.</li>
 * </ul>
 *
 * <p>Sumado: quien entra a una hora tranquila paga los segundos casi siempre. Es justo lo que se ve al
 * abrir el escaparate y quedarse mirando los recuadros grises.
 *
 * <h2>Cómo lo resuelve</h2>
 *
 * <p>Cada réplica se calienta a sí misma, antes de que caduque, con las combinaciones que de verdad
 * usa la gente. Lo paga una tarea de fondo a la que no espera nadie, en vez del primer visitante.
 *
 * <p>El intervalo va por debajo del tiempo de vida de la caché a propósito: si fuera igual o mayor
 * habría siempre una ventana con la entrada ya caducada y todavía sin rehacer, que es exactamente el
 * hueco que se quiere cerrar.
 *
 * <p>Se calienta la entrada <b>pública</b>, no la de administrador: la clave incluye el rol y esta
 * tarea no se autentica. Es lo correcto — el escaparate lo abren visitantes, y el panel lo abren unas
 * pocas personas que además navegan seguido y se calientan la suya solas.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CatalogWarmer {

    private static final ProductListFilters NO_FILTERS = new ProductListFilters(null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null);

    private final StorefrontCatalogApi catalog;
    private final CatalogStorefrontReadService reading;
    private final CacheManager cacheManager;
    private final KeyGenerator currencyAwareKeyGenerator;
    private final ProductRepository productRepository;
    private final PricingService pricingService;
    private final PlatformTransactionManager transactionManager;

    @Value("${nexadrop.catalogo.precalentar:true}")
    private boolean active;

    /**
     * Combinaciones de idioma y divisa que se mantienen calientes.
     *
     * <p>No son los ocho idiomas por las nueve divisas: eso serían setenta y dos entradas rehechas
     * cada pocos minutos para que la inmensa mayoría no las mirara nadie. Son las que concentran las
     * visitas; el resto sigue calentándose sola con el primer visitante, como hasta ahora.
     */
    @Value("${nexadrop.catalogo.precalentar-combinaciones:es:EUR:ES,en:USD:US,es:USD:US,en:EUR:ES}")
    private List<String> combinaciones;

    @Value("${nexadrop.catalogo.precalentar-secciones:6}")
    private int bySection;

    /**
     * Cada cuatro minutos, por debajo de los cinco de vida de la caché.
     *
     * <p>{@code fixedDelay} y no {@code fixedRate}: cuenta desde que TERMINA la pasada anterior, así
     * que si una tarda más de lo normal no se solapa consigo misma.
     *
     * <p>La primera pasada espera CINCO MINUTOS, y no veinte segundos como al principio. El motivo:
     * la aplicación tarda entre 200 y 367 segundos en arrancar —Liquibase migra antes de servir—, y
     * ponerse a calentar mientras todavía está levantándose le añade trabajo justo cuando menos
     * margen tiene. El 5-sep-2026 una réplica de PRE se quedó dando vueltas por eso: la sonda de
     * vida la mataba antes de que terminara.
     *
     * <p>Nadie pierde nada esperando: durante esos cinco minutos la caché se llena sola con las
     * primeras visitas, que es como funcionaba antes de que existiera esta tarea.
     */
    @Scheduled(initialDelay = 300_000, fixedDelay = 240_000)
    /*-
     * Calentar lo mismo seis veces no rompe nada, pero son seis veces el trabajo y seis veces la carga
     * sobre la base.
     */
    @SchedulerLock(name = "precalentar-catalogo", lockAtMostFor = "PT4M", lockAtLeastFor = "PT30S")
    public void warmUp() {
        if (!active) {
            return;
        }
        long start = System.nanoTime();
        int doneOnes = 0;
        for (String combination : combinaciones) {
            String[] parts = combination.split(":");
            // Dos partes o TRES: el país lo añadió el precalentado del precio, que sí lo necesita para
            // dar con la clave. A este le sobra, pero una combinación con país no está mal escrita.
            if (parts.length < 2 || parts.length > 3) {
                log.warn("::> [PRECALENTADO] Combinación mal escrita, se ignora: '{}' (se espera idioma:DIVISA:PAIS)",
                        combination);
                continue;
            }
            if (warm(parts[0].trim(), parts[1].trim())) {
                doneOnes++;
            }
        }
        if (log.isDebugEnabled()) {
            log.debug("::> [PRECALENTADO] {} de {} combinaciones en {} ms", doneOnes, combinaciones.size(),
                    (System.nanoTime() - start) / 1_000_000);
        }
    }

    /**
     * Calienta el PRECIO, y va SIN cerrojo a propósito: una por réplica.
     *
     * <p>El precalentado de arriba lleva {@code @SchedulerLock} porque lo que calienta vive en
     * Redis: lo comparten todas las réplicas, así que hacerlo seis veces sería seis veces el
     * trabajo para el mismo resultado. <b>Con la caché de precios no vale el mismo criterio</b>:
     * desde el 22-oct-2026 `pricing` vive EN MEMORIA —se lee 5.000 veces por petición y un salto de
     * red por lectura costaba 5 s— y una caché en memoria solo la calienta el JVM que la ejecuta.
     *
     * <p>Lo que pasaba con el cerrojo, medido en preproducción: el cerrojo se lo llevaba
     * `backend-espejado`, que calentaba su propia memoria, y el pod que atiende al escaparate
     * seguía frío. La primera persona que filtraba por precio esperaba 17 segundos igual.
     *
     * <p>La regla: <b>un precalentado con cerrojo solo sirve para cachés compartidas</b>. Lo que
     * vive en el JVM se calienta sin cerrojo, aunque eso signifique repetir el trabajo por réplica.
     *
     * <p>Se calienta por DIVISA Y PAÍS, no por idioma: la clave de `pricing` lleva los tres primeros
     * y el idioma no. Con `es:EUR:ES, en:USD:US, es:USD:US, en:EUR:ES` son DOS barridos, no cuatro.
     *
     * <p><b>El país hay que ponerlo, y no es un detalle.</b> La primera versión de esto calentaba con
     * {@code PricingCountryHolder.clear()}, o sea con el país VACÍO, y no servía de nada: las
     * peticiones reales SIEMPRE llevan país —lo resuelve {@code PricingCountryFilter} del perfil de
     * quien entra, o del CDN— así que la clave no coincidía y se calentaban entradas que no leía
     * nadie. Medido en preproducción: la primera petición seguía costando 26 s con el precalentado
     * funcionando. Calentar lo que nadie lee no es una mejora a medias, es trabajo de fondo puro.
     *
     * <p>El país es parte de la clave porque la bolsa de subvención de ARANCEL solo se cobra donde
     * hay arancel del que descontarla, así que el precio de un producto con esa bolsa cambia con el
     * destino. No se puede sacar de la clave sin servir precios equivocados.
     */
    @Scheduled(initialDelay = 120_000, fixedDelay = 240_000)
    public void warmPrice() {
        if (!active) {
            return;
        }
        Set<String> doneOnes = new HashSet<>();
        for (String combination : combinaciones) {
            String[] parts = combination.split(":");
            // Tres partes: idioma:DIVISA:PAIS. Con dos —el formato viejo— no se sabe para qué país
            // calentar, y calentar sin país es calentar lo que nadie lee: se salta y queda dicho.
            if (parts.length != 3) {
                log.warn("::> [PRECALENTADO] '{}' no dice el país; el precio se calienta por divisa Y país",
                        combination);
                continue;
            }
            String currency = parts[1].trim();
            String country = parts[2].trim();
            if (!doneOnes.add(currency + ":" + country)) {
                continue;
            }
            try {
                CurrencyHolder.set(currency);
                PricingChannelHolder.set(PriceRuleChannel.STOREFRONT);
                PricingCountryHolder.set(country);
                priceWholeCatalog();
            } catch (RuntimeException e) {
                log.warn("::> [PRECALENTADO] No se pudo calentar el precio en {}/{}: {}", currency, country,
                        e.toString());
            } finally {
                CurrencyHolder.clear();
                PricingChannelHolder.clear();
                PricingCountryHolder.clear();
            }
        }
    }

    /** Productos por página al tarificar el catálogo: cada página es una transacción corta. */
    private static final int PRICE_PAGE = 500;

    /**
     * Tarifica TODOS los productos activos, página a página, dejando cada precio en `pricing`.
     *
     * <p>Antes se hacía con una llamada al listado con filtro de precio, y no servía en un catálogo
     * grande. Ese listado barre como mucho 5.000 productos, y CUÁLES depende del orden: el
     * precalentado tarificaba sus 5.000 y la persona, con orden aleatorio y otra semilla, barría
     * otros 5.000 distintos. Medido en preproducción, con 11.963 referencias: 40.000 desalojos en la
     * caché, la primera petición a 16 s. En producción, con 1.972, el problema no se daba —el
     * catálogo cabía entero en el barrido— pero dejaría de caber al crecer.
     *
     * <p>Página a página y cada una en SU transacción, no todo en una: con el catálogo entero en una
     * sola, la conexión quedaba tomada más de 30 s y Hikari lo denunciaba como fuga aparente.
     *
     * <p>El precio se pide a {@code pricingService}, que es el proxy de Spring: así pasa por su
     * {@code @Cacheable} y queda guardado con la divisa, el país y el canal que se han fijado antes.
     */
    private void priceWholeCatalog() {
        int currentPage = 0;
        boolean hayMas = true;
        while (hayMas) {
            final int current = currentPage;
            Boolean next = PromotionService.inOneBatch(() -> forReading().execute(status -> {
                Page<ProductEntity> chunk = productRepository.findByStatus(ProductStatus.ACTIVE,
                        PageRequest.of(current, PRICE_PAGE, Sort.by("id")));
                // REESCRIBE, no lee: ver repriceFor. Leer no rejuvenece la entrada.
                chunk.forEach(pricingService::repriceFor);
                return chunk.hasNext();
            }));
            hayMas = Boolean.TRUE.equals(next);
            currentPage++;
        }
    }

    /** Transacción de solo lectura: tarificar no escribe nada en la base. */
    private TransactionTemplate forReading() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        return template;
    }

    private boolean warm(String language, String currency) {
        try {
            // Los mismos valores que pondría el filtro de una petición real: si no coinciden, se
            // calentaría una entrada que luego nadie consulta.
            CurrencyHolder.set(currency);
            PricingChannelHolder.set(PriceRuleChannel.STOREFRONT);
            PricingCountryHolder.clear();

            // Se TIRA la entrada antes de pedirla. Sin esto el precalentado no calienta nada pasada la
            // primera vez: `@Cacheable` devuelve lo guardado sin reescribirlo, así que la caducidad
            // sigue contando desde la primera escritura. Medido en PRE el 5-sep-2026: el primer ciclo
            // tardó 18 segundos (calentó) y el segundo 2 milisegundos (acierto de caché, no calentó),
            // y la entrada caducaba a los 5 minutos dejando TRES minutos fríos de cada ocho — justo el
            // hueco que esto viene a cerrar.
            //
            // El desalojo abre una ventana de unos segundos hasta que se rehace. No es un problema:
            // Caffeine bloquea por clave, así que a lo sumo un visitante espera lo que habría esperado
            // igualmente, y solo durante esos segundos en vez de durante tres minutos.
            forget(COVER, language, bySection);
            catalog.homeSections(language, bySection);
            catalog.categoriesFlat(language);
            reading.categoriesTree(language);
            reading.productListFull(0, 24, language, NO_FILTERS, null);
            return true;
        } catch (RuntimeException e) {
            // Que falle el precalentado NO puede tumbar nada: es una comodidad, no un requisito. Si la
            // base de datos está ocupada o el buscador no responde, se avisa y se reintenta en la
            // siguiente vuelta; el visitante sigue teniendo el camino de siempre.
            log.warn("::> [PRECALENTADO] No se pudo calentar {}/{}: {}", language, currency, e.toString());
            return false;
        } finally {
            CurrencyHolder.clear();
            PricingChannelHolder.clear();
            PricingCountryHolder.clear();
        }
    }

    /** El método de la portada, para poder pedirle su clave al MISMO generador que usa la caché. */
    private static final Method COVER = coverMethod();

    private static Method coverMethod() {
        try {
            return StorefrontCatalogApi.class.getMethod("homeSections", String.class, int.class);
        } catch (NoSuchMethodException e) {
            // Si alguien cambia la firma, que se vea al arrancar y no como un precalentado que en
            // silencio deja de calentar.
            throw new IllegalStateException("No se encuentra homeSections: revisa StorefrontCatalogApi", e);
        }
    }

    /**
     * Tira la entrada de caché de esa llamada, para que la siguiente la vuelva a calcular Y a escribir.
     *
     * <p>La clave la pide al MISMO generador que usa {@code @Cacheable} ({@code currencyAwareKeyGenerator}),
     * no se compone a mano: si se escribiera aquí una copia de su formato, cualquier cambio en el
     * generador dejaría el precalentado desalojando una clave que no existe, sin que nada fallara.
     */
    private void forget(Method method, Object... arguments) {
        Cache cache = cacheManager.getCache(CACHE_PRODUCT_LIST);
        if (cache == null) {
            return;
        }
        cache.evict(currencyAwareKeyGenerator.generate(catalog, method, arguments));
    }
}
