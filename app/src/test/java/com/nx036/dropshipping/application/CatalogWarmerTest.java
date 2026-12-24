package com.nx036.dropshipping.application;

import com.nx036.dropshipping.application.service.CatalogWarmer;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.storefront.api.StorefrontCatalogApi;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;

import java.lang.reflect.Field;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El precalentado del escaparate.
 *
 * <p>Por qué existe: la caché funciona —la portada tarda 3-6 segundos la primera vez y 0,03 la
 * segunda—, pero casi nadie llegaba a ser la segunda. La caché vive dentro de cada réplica, caduca a
 * los cinco minutos y se parte por idioma, divisa, canal, país y rol, así que a horas tranquilas casi
 * todo el mundo pagaba la primera. Medido en PRE el 5-sep-2026: 5,05 / 1,82 / 2,04 / 1,83 s
 * seguidos, sin bajar nunca a los tiempos de caché caliente.
 *
 * <p>Lo que se fija aquí es lo que hace falta para que el precalentado ayude en vez de estorbar.
 */
@DisplayName("Precalentado del escaparate")
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CatalogWarmerTest {

    @Mock
    StorefrontCatalogApi catalog;
    @Mock
    CatalogStorefrontReadService reading;
    @Mock
    CacheManager cacheManager;
    @Mock
    Cache cache;
    @Mock
    KeyGenerator currencyAwareKeyGenerator;
    @Mock
    ProductRepository productRepository;
    @Mock
    PricingService pricingService;
    /* Un gestor simulado basta: TransactionTemplate le pide la transacción, ejecuta el cuerpo y le
     * pide confirmar. Lo que se comprueba aquí es QUÉ se tarifica, no la transacción en sí. */
    @Mock
    PlatformTransactionManager transactionManager;

    @InjectMocks
    CatalogWarmer precalentador;

    @BeforeEach
    void setUp() throws Exception {
        set("active", true);
        set("bySection", 6);
        set("combinaciones", List.of("es:EUR:ES", "en:USD:US"));
        when(cacheManager.getCache(any())).thenReturn(cache);
        // generate(target, metodo, Object... params): la portada pasa DOS parámetros, así que hacen
        // falta cuatro comparadores. Con tres, el stub no casaba y la clave salía nula — que es
        // exactamente lo que este test destapó.
        when(currencyAwareKeyGenerator.generate(any(), any(), any(), any())).thenReturn("clave");
        CurrencyHolder.clear();
        PricingChannelHolder.clear();
        PricingCountryHolder.clear();
    }

    @Test
    @DisplayName("calienta cada combinación configurada")
    void warms_every_combination() {
        precalentador.precalienta();

        verify(catalog).homeSections("es", 6);
        verify(catalog).homeSections("en", 6);
        verify(reading).categoriesTree("es");
        verify(reading).categoriesTree("en");
        verify(reading, times(2)).productListFull(eq(0), eq(24), any(), any(), any());
    }

    /**
     * El precio se calienta aparte, y SIN cerrojo: una vez por replica y por DIVISA.
     *
     * <p>Va separado de {@code precalienta()} porque aquel lleva {@code SchedulerLock} —lo que
     * calienta vive en Redis y lo comparten todas las replicas— y `pricing` vive EN MEMORIA desde el
     * 22-oct-2026. Medido en preproduccion: con el cerrojo se lo llevaba `backend-espejado`, que
     * calentaba su propia memoria, y el pod que atiende al escaparate seguia frio — la primera
     * persona que filtraba por precio esperaba 17 segundos igual.
     *
     * <p>Y por DIVISA, no por combinacion: la clave de `pricing` lleva divisa, pais y canal, pero NO
     * idioma. Con las cuatro combinaciones de produccion son DOS barridos, no cuatro.
     */
    /**
     * Sin país en la combinación NO se calienta, y es a propósito.
     *
     * <p>La primera versión calentaba con el país vacío y no servía de nada: las peticiones reales
     * siempre llevan país —lo resuelve `PricingCountryFilter` del perfil de quien entra, o del CDN—
     * así que la clave no coincidía. Medido en preproducción: la primera petición seguía costando
     * 26 s con el precalentado «funcionando». Calentar lo que nadie lee no es media mejora, es
     * trabajo de fondo puro, y por eso ahora se salta y se avisa en vez de hacerlo a medias.
     */
    @Test
    @DisplayName("una combinación sin país no calienta el precio: avisaría sin servir de nada")
    void without_country_does_not_warm_the_price() throws Exception {
        set("combinaciones", List.of("es:EUR", "en:USD"));

        precalentador.warmPrice();

        verify(productRepository, never()).findByStatus(any(), any(Pageable.class));
        verify(pricingService, never()).repriceFor(any(ProductEntity.class));
    }

    /**
     * Recorre el catálogo ENTERO, página a página, y no se queda en la primera.
     *
     * <p>Es lo que cambió de fondo: antes se calentaba con una llamada al listado con filtro de
     * precio, que barre como mucho 5.000 productos, y CUÁLES depende del orden. En preproducción,
     * con 11.963 referencias, el precalentado tarificaba sus 5.000 y la persona barría otros 5.000:
     * 40.000 desalojos en la caché y la primera petición a 16 s.
     */
    @Test
    @DisplayName("el precio se calienta para el catálogo entero, no para los primeros 5.000")
    void walks_all_the_pages() throws Exception {
        set("combinaciones", List.of("es:EUR:ES"));
        ProductEntity primero = new ProductEntity();
        ProductEntity segundo = new ProductEntity();
        when(productRepository.findByStatus(eq(ProductStatus.ACTIVE), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(primero), PageRequest.of(0, 1), 2))
                .thenReturn(new PageImpl<>(List.of(segundo), PageRequest.of(1, 1), 2));

        precalentador.warmPrice();

        verify(productRepository, times(2)).findByStatus(eq(ProductStatus.ACTIVE), any(Pageable.class));
        verify(pricingService).repriceFor(primero);
        verify(pricingService).repriceFor(segundo);
    }

    @Test
    @DisplayName("el precio se calienta una vez por divisa, con un filtro que dispara el barrido")
    void warms_the_price_once_per_currency() throws Exception {
        set("combinaciones", List.of("es:EUR:ES", "en:USD:US", "es:USD:US", "en:EUR:ES"));
        ProductEntity one = new ProductEntity();
        ProductEntity dos = new ProductEntity();
        when(productRepository.findByStatus(eq(ProductStatus.ACTIVE), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(one, dos)));

        precalentador.warmPrice();

        // Dos combinaciones distintas de divisa y país, aunque haya cuatro de idioma: el catálogo se
        // recorre DOS veces y cada producto se tarifica una vez por cada una.
        verify(productRepository, times(2)).findByStatus(eq(ProductStatus.ACTIVE), any(Pageable.class));
        verify(pricingService, times(2)).repriceFor(one);
        verify(pricingService, times(2)).repriceFor(dos);
        // Y NUNCA el que lee: leer devuelve lo guardado sin rejuvenecerlo, y con el catálogo entero
        // tardando más que la vida de la entrada, lo del principio de cada vuelta caducaba.
        verify(pricingService, never()).priceFor(any(ProductEntity.class));
    }

    @Test
    @DisplayName("no deja la divisa pegada al hilo: si no, la siguiente petición que lo reutilice tarifaría en la divisa equivocada")
    void leaves_no_trace_in_the_thread() {
        precalentador.precalienta();

        // La última combinación calentada fue "en:USD". Si el precalentado no limpiara, el hilo se
        // quedaría con esa divisa pegada; al reutilizarlo Spring para atender a alguien, esa persona
        // vería los precios en la divisa del precalentado y no en la suya.
        assertThat(CurrencyHolder.get())
                .as("tras limpiar, el hilo vuelve al valor por defecto, no al de la última combinación")
                .isEqualTo("USD");
        assertThat(PricingChannelHolder.get())
                .as("el canal vuelve al del escaparate, no al que dejó la última combinación")
                .isEqualTo(PriceRuleChannel.STOREFRONT);
        assertThat(PricingCountryHolder.get()).isNull();
    }

    @Test
    @DisplayName("si una combinación falla, las demás se calientan igual")
    void one_failure_does_not_drag_down_the_others() {
        when(catalog.homeSections(eq("es"), anyInt())).thenThrow(new IllegalStateException("base ocupada"));

        precalentador.precalienta();

        // La que falla no tumba la tarea, y la siguiente se calienta.
        verify(catalog).homeSections("en", 6);
    }

    @Test
    @DisplayName("apagado no hace nada: tiene que poder desactivarse sin desplegar código")
    void disabled_touches_nothing() throws Exception {
        set("active", false);

        precalentador.precalienta();

        verify(catalog, never()).homeSections(any(), anyInt());
        verify(reading, never()).categoriesTree(any());
    }

    @Test
    @DisplayName("una combinación mal escrita se ignora sin romper el resto")
    void misspelled_combination_is_ignored() throws Exception {
        set("combinaciones", List.of("esto-esta-mal", "en:USD"));

        precalentador.precalienta();

        verify(catalog).homeSections("en", 6);
        verify(catalog, never()).homeSections("esto-esta-mal", 6);
    }

    @Test
    @DisplayName("desaloja la entrada ANTES de pedirla: si no, el precalentado deja de calentar tras la primera vez")
    void evicts_before_requesting() {
        precalentador.precalienta();

        // Es EL fallo que tuvo la primera version. @Cacheable devuelve lo guardado sin reescribirlo,
        // asi que la caducidad seguia contando desde la primera escritura: medido en PRE, el segundo
        // ciclo tardaba 2 ms (acierto de cache, no calentaba) y quedaban TRES minutos frios de cada
        // ocho. Sin este desalojo el precalentado parece funcionar y no funciona.
        InOrder order = inOrder(cache, catalog);
        order.verify(cache).evict(any());
        order.verify(catalog).homeSections("es", 6);
    }

    @Test
    @DisplayName("la clave la pide al MISMO generador que usa la cache, no la compone a mano")
    void uses_the_real_key_generator() {
        precalentador.precalienta();

        // Componer aqui una copia del formato del generador dejaria el precalentado desalojando una
        // clave inexistente en cuanto alguien tocara el generador, y sin que nada fallara.
        verify(currencyAwareKeyGenerator, atLeastOnce()).generate(any(), any(), eq("es"), eq(6));
    }

    private void set(String campo, Object valor) throws Exception {
        Field f = CatalogWarmer.class.getDeclaredField(campo);
        f.setAccessible(true);
        f.set(precalentador, valor);
    }
}
