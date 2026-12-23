package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.IngestProductRequest;
import com.nexaplatform.dropshipping.api.dto.CatalogDtos.IngestVariant;
import com.nexaplatform.dropshipping.api.dto.in.BulkProductDtoIn;
import com.nexaplatform.dropshipping.api.mapper.CatalogStorefrontMapper;
import com.nexaplatform.dropshipping.api.mapper.ProductBulkExportMapper;
import com.nexaplatform.dropshipping.application.service.CustomsProfileService;
import com.nexaplatform.dropshipping.application.service.FichaRechazadaException;
import com.nexaplatform.dropshipping.application.usecase.CatalogUseCase;
import com.nexaplatform.dropshipping.application.usecase.impl.CatalogUseCaseImpl;
import com.nexaplatform.dropshipping.domain.enums.ProductStatus;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.integration.bus.CatalogoBusService;
import com.nexaplatform.dropshipping.infrastructure.integration.bus.EventoBus;
import com.nexaplatform.dropshipping.infrastructure.integration.search.CategoryIndexer;
import com.nexaplatform.dropshipping.infrastructure.integration.search.ProductIndexer;
import com.nexaplatform.dropshipping.infrastructure.integration.storage.ImageMirrorService;
import com.nexaplatform.dropshipping.infrastructure.integration.storage.ObjectStorageService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CategoryCustomsProfileEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CategoryEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.mapper.ProductMapper;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.Category1688MappingRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryAttributeSchemaRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductAttributeRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductImageRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductReviewJpaRepositoryAdapter;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductSpecificationRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductVariantRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.SupplierRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.VariantValueRepository;
import com.nexaplatform.dropshipping.infrastructure.seed.CatalogFillWriter;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Lo que {@link CatalogUseCaseImpl#aplicarFichaDelBus} hace con una ficha que llega por el bus, frente a la carga
 * masiva manual: rechaza la aduana incompleta ANTES de tocar nada, no borra lo que no viaja en el mensaje y deja
 * que lo recibido mande.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CatalogFichaDelBusTest {

    private static final UUID CATEGORY_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID PRODUCT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID SUPPLIER_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final String CATEGORY_SLUG = "moda-mujer";

    @Mock
    com.nexaplatform.dropshipping.domain.repository.ProductRepository productRepository;
    @Mock
    SupplierRepository supplierRepository;
    @Mock
    CategoryRepository categoryRepository;
    @Mock
    CustomsProfileService customsProfileService;
    @Mock
    ProductPriceTierRepository priceTierRepository;
    @Mock
    ProductImageRepository imageRepository;
    @Mock
    ObjectStorageService objectStorage;
    @Mock
    ProductRepository productJpaRepository;
    @Mock
    ProductMapper productMapper;
    @Mock
    CatalogStorefrontMapper catalogStorefrontMapper;
    @Mock
    KafkaTemplate<String, Object> kafkaTemplate;
    @Mock
    ProductVariantRepository variantRepository;
    @Mock
    ProductIndexer productIndexer;
    @Mock
    CategoryIndexer categoryIndexer;
    @Mock
    ProductAttributeRepository productAttributeRepository;
    @Mock
    ProductSpecificationRepository productSpecificationRepository;
    @Mock
    VariantValueRepository variantValueRepository;
    @Mock
    JdbcTemplate jdbcTemplate;
    @Mock
    ProductBulkExportMapper bulkExportMapper;
    @Mock
    ImageMirrorService imageMirrorService;
    @Mock
    Category1688MappingRepository category1688MappingRepository;
    @Mock
    CategoryAttributeSchemaRepository categoryAttributeSchemaRepository;
    @Mock
    ProductReviewJpaRepositoryAdapter productReviewJpaRepositoryAdapter;

    /**
     * El bus de integración está apagado en las pruebas: sin él, publicar no forma parte de lo que
     * se está comprobando aquí. Hace falta declararlo igualmente porque Mockito solo inyecta los
     * colaboradores que se le nombran, y el que falta llega como null.
     */
    @Mock
    private ObjectProvider<CatalogoBusService> busCatalogo;

    @Mock
    private InvalidacionDePreciosEntreReplicas invalidacionDePrecios;

    @InjectMocks
    CatalogUseCaseImpl useCase;

    /** Auto-referencia por el proxy y colaboradores inyectados por campo (@Lazy / @PersistenceContext). */
    @Mock
    CatalogUseCase self;
    @Mock
    CatalogFillWriter catalogFillWriter;
    @Mock
    EntityManager em;

    private CategoryEntity category;
    private SupplierEntity defaultSupplier;
    private ProductEntity managed;

    @BeforeEach
    void setUp() {
        // Los campos @Lazy/@PersistenceContext no entran por constructor: Mockito no los inyecta.
        ReflectionTestUtils.setField(useCase, "self", self);
        ReflectionTestUtils.setField(useCase, "catalogFillWriter", catalogFillWriter);
        ReflectionTestUtils.setField(useCase, "em", em);

        category = CategoryEntity.builder().slug(CATEGORY_SLUG).build();
        category.setId(CATEGORY_ID);
        defaultSupplier = SupplierEntity.builder().source("1688").externalId("SUP-DEF").name("Proveedor por defecto")
                .build();
        defaultSupplier.setId(SUPPLIER_ID);
        managed = ProductEntity.builder().build();
        managed.setId(PRODUCT_ID);
        managed.setCategory(category);

        when(categoryRepository.findBySlug(CATEGORY_SLUG)).thenReturn(Optional.of(category));
        when(categoryAttributeSchemaRepository.findByCategory_IdOrderByPositionAsc(CATEGORY_ID)).thenReturn(List.of());
        when(supplierRepository.findAll()).thenReturn(List.of(defaultSupplier));
        when(supplierRepository.save(any(SupplierEntity.class))).thenAnswer(inv -> {
            SupplierEntity s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(UUID.randomUUID());
            }
            return s;
        });
        when(productJpaRepository.findFirstByExternalId(anyString())).thenReturn(Optional.empty());
        when(productJpaRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(managed));
        when(productJpaRepository.save(any(ProductEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        // El escritor real corre en su propia transacción; aquí sólo se ejecuta el hook de enriquecido
        // sobre la entidad gestionada, que es lo que fija logística, atributos y ficha técnica.
        when(catalogFillWriter.write(any(IngestProductRequest.class), any(), any(), any(), any(), any(), any(), any(),
                any(), any())).thenAnswer(inv -> {
                    Consumer<ProductEntity> enrich = inv.getArgument(9);
                    enrich.accept(managed);
                    return PRODUCT_ID;
                });
    }

    private static BulkProductDtoIn ficha() {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setCategorySlug(CATEGORY_SLUG);
        r.setTitleEs("Camiseta de algodón");
        r.setPrice(new BigDecimal("12.50"));
        r.setShippingCny(new BigDecimal("10"));
        r.setMargenInternoPct(new BigDecimal("16"));
        r.setImageUrls(List.of("https://cbu01.alicdn.com/a.jpg"));
        r.setExternalId("OFFER-1");
        r.setHsCode("611241");
        r.setCountryOfOrigin("CN");
        r.setPackageWeightGrams(300);
        return r;
    }

    private void productoYaExistenteEnDestino() {
        ProductEntity existing = ProductEntity.builder().externalId("OFFER-1").build();
        existing.setId(PRODUCT_ID);
        when(productJpaRepository.findFirstByExternalId("OFFER-1")).thenReturn(Optional.of(existing));
    }

    /**
     * Qué se rompía: un coste nuevo que llegaba por el bus se veía en la réplica que lo recibió, pero la otra
     * servía el precio viejo en favoritos y listados hasta 20 minutos. Se anota (no se publica por ficha).
     */
    @Test
    void porElBusSeAnotaElCambioDePrecioParaLasDemasReplicas() {
        productoYaExistenteEnDestino();

        useCase.aplicarFichaDelBus(ficha(), EventoBus.VERSION);

        verify(invalidacionDePrecios).anotaCambioDePrecio(any());
    }

    /**
     * Re-anunciar un producto que ya vive en destino NO borra lo que nació allí.
     *
     * <p>Qué se rompía: el upsert destructivo vaciaba reseñas de compradores, listados de las tiendas
     * conectadas, stock de almacén y señales de ranking cada vez que preproducción volvía a anunciar el
     * producto. Ningún error: simplemente las reseñas desaparecían.
     */
    @Test
    void porElBusNoSeBorraLoQueNoViajaEnElMensaje() {
        productoYaExistenteEnDestino();

        useCase.aplicarFichaDelBus(ficha(), EventoBus.VERSION);

        for (String intocable : List.of("shop_product_listing", "product_warehouse_stock", "bestseller_ranking",
                "category_ranking", "trend_signal", "product_sync_state", "product_history", "product_keyword",
                "product_tag_link", "pod_design")) {
            verify(jdbcTemplate, never()).update("DELETE FROM " + intocable + " WHERE product_id = ?", PRODUCT_ID);
        }
        // Lo que sí viaja se reconstruye.
        verify(jdbcTemplate).update("DELETE FROM product_price_tier WHERE product_id = ?", PRODUCT_ID);
        verify(jdbcTemplate).update("DELETE FROM product_specification WHERE product_id = ?", PRODUCT_ID);
        verify(jdbcTemplate).update("DELETE FROM product_attribute WHERE product_id = ?", PRODUCT_ID);
    }

    /** De las reseñas solo se rehacen las del proveedor (las que viajan); las de compradores se quedan. */
    @Test
    void porElBusSoloSeRehacenLasResenasDelProveedor() {
        productoYaExistenteEnDestino();

        useCase.aplicarFichaDelBus(ficha(), EventoBus.VERSION);

        verify(jdbcTemplate).update("DELETE FROM product_review WHERE product_id = ? AND source = ?", PRODUCT_ID,
                "SUPPLIER");
        verify(jdbcTemplate, never()).update("DELETE FROM product_review WHERE product_id = ?", PRODUCT_ID);
    }

    /** La carga manual sigue siendo destructiva a propósito: va la ficha entera o no va. */
    @Test
    void laCargaManualSigueBorrandoTodasLasHijas() {
        productoYaExistenteEnDestino();

        useCase.createProductManual(ficha());

        verify(jdbcTemplate).update("DELETE FROM product_review WHERE product_id = ?", PRODUCT_ID);
        verify(jdbcTemplate).update("DELETE FROM shop_product_listing WHERE product_id = ?", PRODUCT_ID);
    }

    /**
     * La ficha sin partida no nace ACTIVE en destino, y se rechaza ANTES de borrar nada.
     *
     * <p>Qué se rompía: producción daba de alta el producto sin partida y el fallo aparecía con el
     * pedido cobrado (la guía se rechaza o la aduana retiene el paquete).
     */
    @Test
    void laFichaSinPartidaSeRechazaAntesDeTocarNada() {
        productoYaExistenteEnDestino();
        BulkProductDtoIn sinPartida = ficha();
        sinPartida.setHsCode(null);

        assertThatThrownBy(() -> useCase.aplicarFichaDelBus(sinPartida, EventoBus.VERSION))
                .isInstanceOf(FichaRechazadaException.class).hasMessageStartingWith("ADUANA_INCOMPLETA")
                .hasMessageContaining("HSCode");

        verifyNoInteractions(jdbcTemplate);
        verify(catalogFillWriter, never()).write(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void laFichaSinOrigenOSinPesoTambienSeRechaza() {
        BulkProductDtoIn r = ficha();
        r.setCountryOfOrigin(null);
        r.setPackageWeightGrams(null);

        assertThatThrownBy(() -> useCase.aplicarFichaDelBus(r, EventoBus.VERSION))
                .isInstanceOf(FichaRechazadaException.class).hasMessageContaining("CountryOfOrigin")
                .hasMessageContaining("UnitWeight");
    }

    /** Un mensaje antiguo sin partida se acepta si el perfil de la categoría la aporta: así llegaba antes. */
    @Test
    void unMensajeAnteriorSinPartidaSeAceptaSiElPerfilDeLaCategoriaLaTiene() {
        BulkProductDtoIn r = ficha();
        r.setHsCode(null);
        CategoryCustomsProfileEntity perfil = CategoryCustomsProfileEntity.builder().categorySlug(CATEGORY_SLUG)
                .hsCode("611241").build();
        when(customsProfileService.resolve(CATEGORY_SLUG)).thenReturn(Optional.of(perfil));

        useCase.aplicarFichaDelBus(r, 3);

        verify(customsProfileService).applyDefaults(any(ProductEntity.class), anyString(), anyBoolean());
    }

    /** Por el bus v4 el perfil de la categoría de DESTINO no rellena nada: la ficha es la verdad. */
    @Test
    void conLaVersionCuatroNoSeRellenaConElPerfil() {
        useCase.aplicarFichaDelBus(ficha(), 4);

        verify(customsProfileService, never()).applyDefaults(any(), any());
        verify(customsProfileService, never()).applyDefaults(any(), any(), anyBoolean());
    }

    /** La carga manual sigue rellenando con el perfil, con la llamada de siempre. */
    @Test
    void laCargaManualSigueRellenandoConElPerfil() {
        useCase.createProductManual(ficha());

        verify(customsProfileService).applyDefaults(managed, CATEGORY_SLUG);
    }

    /** Una batería NONE que llega por un mensaje anterior se respeta: no la rellena el perfil. */
    @Test
    void unaBateriaExplicitaEnUnMensajeAnteriorSePropagaAlPerfil() {
        BulkProductDtoIn r = ficha();
        r.setBatteryType("NONE");

        useCase.aplicarFichaDelBus(r, 3);

        verify(customsProfileService).applyDefaults(managed, CATEGORY_SLUG, true);
    }

    /** Por el bus el estado de origen manda: PAUSED/ARCHIVED no se publican como ACTIVE. */
    @Test
    void porElBusElEstadoPausadoSeRespeta() {
        BulkProductDtoIn r = ficha();
        r.setStatus("PAUSED");

        useCase.aplicarFichaDelBus(r, EventoBus.VERSION);

        assertThat(managed.getStatus()).isEqualTo(ProductStatus.PAUSED);
    }

    /** En la carga manual solo DRAFT degrada: PAUSED sigue ignorándose, como hoy. */
    @Test
    void enLaCargaManualElEstadoPausadoSigueIgnorandose() {
        BulkProductDtoIn r = ficha();
        r.setStatus("PAUSED");
        managed.setStatus(ProductStatus.ACTIVE);

        useCase.createProductManual(r);

        assertThat(managed.getStatus()).isEqualTo(ProductStatus.ACTIVE);
    }

    /** Cualquier otro fallo sube sin confirmar, con el identificador del producto en el texto. */
    @Test
    void unFalloDelImportadorSubeConElIdentificadorDelProducto() {
        when(categoryRepository.findBySlug(CATEGORY_SLUG)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.aplicarFichaDelBus(ficha(), EventoBus.VERSION))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("OFFER-1");
    }

    // ────────────────────────────────────────────── categoría por el bus

    /** La categoría desactivada en origen se desactiva en destino, y puede volver a la raíz. */
    @Test
    void laCategoriaDelBusRespetaActivaYPuedeVolverALaRaiz() {
        CategoryEntity existente = CategoryEntity.builder().slug("moda-x").active(true).externalId("1688-42")
                .position(7).icon("tag").parent(category).build();
        when(categoryRepository.findBySlug("moda-x")).thenReturn(Optional.of(existente));
        when(categoryRepository.save(any(CategoryEntity.class))).thenAnswer(i -> i.getArgument(0));

        useCase.aplicarCategoriaDelBus("moda-x", null, null, false, Map.of("es", "X"));

        assertThat(existente.isActive()).isFalse();
        assertThat(existente.getParent()).isNull();
        // Lo que es de este entorno NO se pisa: el id de 1688, la posición y el icono.
        assertThat(existente.getExternalId()).isEqualTo("1688-42");
        assertThat(existente.getPosition()).isEqualTo(7);
        assertThat(existente.getIcon()).isEqualTo("tag");
    }

    @Test
    void unaCategoriaNuevaDelBusNaceSinIdentificadorDeOrigenInventado() {
        when(categoryRepository.findBySlug("moda-nueva")).thenReturn(Optional.empty());
        when(categoryRepository.save(any(CategoryEntity.class))).thenAnswer(i -> i.getArgument(0));

        CategoryEntity creada = useCase.aplicarCategoriaDelBus("moda-nueva", null, "新", true, Map.of());

        assertThat(creada.getExternalId()).isNull();
        assertThat(creada.isActive()).isTrue();
        assertThat(creada.getNameZh()).isEqualTo("新");
    }

    // ────────────────────────────────────────────── variantes: el id de la que ya existe se conserva

    private static ProductVariantEntity heredada(ProductEntity p, String externalId, String color, String talla) {
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).externalId(externalId).sku(externalId)
                .price(BigDecimal.ONE).stock(1).active(true).build();
        Map<String, String> opts = new LinkedHashMap<>();
        opts.put("Color", color);
        opts.put("Talla", talla);
        v.setOptions(opts);
        v.setId(UUID.randomUUID());
        return v;
    }

    private static IngestVariant entrante(String externalId, String color, String talla) {
        Map<String, String> opts = new LinkedHashMap<>();
        opts.put("Color", color);
        opts.put("Talla", talla);
        return new IngestVariant(externalId, externalId, "t", BigDecimal.TEN, 2, null, opts);
    }

    private ProductEntity productoConVariantes(ProductVariantEntity... variantes) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X").status(ProductStatus.ACTIVE).slug("x")
                .moq(1).build();
        p.setId(UUID.randomUUID());
        for (ProductVariantEntity v : variantes) {
            v.setProduct(p);
        }
        p.setVariants(new java.util.ArrayList<>(List.of(variantes)));
        when(productJpaRepository.findBySourceAndExternalId("1688", "X")).thenReturn(Optional.of(p));
        return p;
    }

    private IngestProductRequest peticion(IngestVariant... variantes) {
        return new IngestProductRequest("1688", "X", "标题", null, null, null, 1, BigDecimal.TEN, "CNY", 300, 0, null,
                null, 0, "https://detail.1688.com/offer/X.html", null, null, List.of(), null, List.of(variantes), null);
    }

    /**
     * La variante que ya existe con las MISMAS opciones conserva su id aunque su identificador generado sea otro.
     *
     * <p>Qué se rompía: las variantes sin SKU llevaban X-1, X-2… por posición; al cambiar el orden, la
     * variante nueva «X-2» casaba con la vieja «X-2» (otra combinación) y le escribía los datos encima,
     * o se creaba una variante nueva y la vieja se desactivaba. En ambos casos el id cambiaba y con él
     * cualquier línea de carrito o de pedido que apuntara a ella.
     */
    @Test
    void laVarianteConLasMismasOpcionesConservaSuIdAunqueCambieElIdentificadorGenerado() {
        ProductVariantEntity rojoM = heredada(null, "X-1", "Rojo", "M");
        ProductVariantEntity azulM = heredada(null, "X-2", "Azul", "M");
        UUID idRojo = rojoM.getId();
        UUID idAzul = azulM.getId();
        ProductEntity p = productoConVariantes(rojoM, azulM);
        when(productJpaRepository.save(any(ProductEntity.class))).thenAnswer(i -> i.getArgument(0));

        // Llegan en el orden contrario y con identificadores nuevos (los generados por firma).
        useCase.upsertProduct(peticion(entrante("X-aaaa", "Azul", "M"), entrante("X-bbbb", "Rojo", "M")));

        assertThat(p.getVariants()).hasSize(2).allMatch(ProductVariantEntity::isActive);
        assertThat(rojoM.getId()).isEqualTo(idRojo);
        assertThat(azulM.getId()).isEqualTo(idAzul);
        assertThat(rojoM.getOptions()).containsEntry("Color", "Rojo");
        assertThat(azulM.getOptions()).containsEntry("Color", "Azul");
        // Conservan su identificador y su SKU de siempre.
        assertThat(rojoM.getExternalId()).isEqualTo("X-1");
        assertThat(azulM.getSku()).isEqualTo("X-2");
    }

    @Test
    void laVarianteQueYaNoViajaSeDesactivaYNoSeBorra() {
        ProductVariantEntity rojoM = heredada(null, "X-1", "Rojo", "M");
        ProductVariantEntity azulM = heredada(null, "X-2", "Azul", "M");
        ProductEntity p = productoConVariantes(rojoM, azulM);
        when(productJpaRepository.save(any(ProductEntity.class))).thenAnswer(i -> i.getArgument(0));

        useCase.upsertProduct(peticion(entrante("X-bbbb", "Rojo", "M")));

        assertThat(p.getVariants()).hasSize(2);
        assertThat(rojoM.isActive()).isTrue();
        assertThat(azulM.isActive()).isFalse();
    }

    /** Una variante heredada que OTRA entrante reclama por su identificador no se roba por firma. */
    @Test
    void noSeRobaPorFirmaLaVarianteQueOtraEntranteReclamaPorIdentificador() {
        ProductVariantEntity a = heredada(null, "SKU-A", "Rojo", "M");
        ProductEntity p = productoConVariantes(a);
        when(productJpaRepository.save(any(ProductEntity.class))).thenAnswer(i -> i.getArgument(0));

        // «SKU-A» ahora es la combinación Azul/M, y la Rojo/M llega con otro identificador.
        useCase.upsertProduct(peticion(entrante("SKU-A", "Azul", "M"), entrante("SKU-B", "Rojo", "M")));

        assertThat(p.getVariants()).hasSize(2);
        assertThat(a.getOptions()).containsEntry("Color", "Azul");
    }
}
