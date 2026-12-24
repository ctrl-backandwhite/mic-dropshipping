package com.nx036.dropshipping.catalog.infrastructure.persistence.repository;

import com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus;
import com.nx036.dropshipping.catalog.domain.enums.MirrorStatus;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProductRepository extends JpaRepository<ProductEntity, UUID> {

    Optional<ProductEntity> findBySlug(String slug);

    /** Number of products already attached to a category — used by the demo catalog filler. */
    long countByCategoryId(UUID categoryId);

    /** Number of products from a given supplier — used by the storefront supplier view count. */
    long countBySupplierId(UUID supplierId);

    Optional<ProductEntity> findBySourceAndExternalId(String source, String externalId);

    /** Resolución de SKU/external id sin saber la fuente — útil para inbound webhooks de tiendas. */
    Optional<ProductEntity> findFirstByExternalId(String externalId);

    @EntityGraph(attributePaths = {"supplier", "category"})
    Optional<ProductEntity> findWithDetailsBySlug(String slug);

    @EntityGraph(attributePaths = {"supplier", "category"})
    Optional<ProductEntity> findWithDetailsById(UUID id);

    Page<ProductEntity> findByStatus(ProductStatus status, Pageable pageable);

    /**
     * Identificadores a repasar en la auditoría aduanera, de los más nuevos a los más viejos.
     *
     * <p>Se piden solo los ids, y luego los productos en tandas: cargar el catálogo entero con sus
     * traducciones y variantes de una vez es justo lo que no se puede hacer con miles de referencias.
     * {@code status} nulo repasa todo el catálogo.
     */
    @Query("SELECT p.id FROM ProductEntity p WHERE (:status IS NULL OR p.status = :status)")
    Page<UUID> findIdsForCustomsAudit(@Param("status") ProductStatus status, Pageable pageable);

    /**
     * Solo los identificadores de TODO el catálogo, para barrerlo sin traerse las entidades.
     *
     * <p>El reindexado hacía {@code findAll()} y se quedaba con miles de {@code ProductEntity} vivas en
     * la sesión durante todo el barrido. Con los ids, cada producto se carga y se suelta en su propia
     * transacción corta, que es lo que impide que el barrido entero sea UNA transacción de minutos
     * reteniendo cerrojos sobre {@code product}.
     */
    @Query("SELECT p.id FROM ProductEntity p")
    List<UUID> findAllIds();

    /**
     * Productos de una tanda con sus traducciones ya cargadas.
     *
     * <p>Va aparte de {@link #findWithVariantsByIds} a propósito: traer las dos colecciones en el mismo
     * {@code JOIN FETCH} es un producto cartesiano que Hibernate rechaza (dos bolsas). Ejecutadas
     * seguidas dentro de la misma transacción, la segunda rellena las variantes sobre estas mismas
     * instancias, que es lo que necesita la comprobación.
     */
    @Query("SELECT DISTINCT p FROM ProductEntity p LEFT JOIN FETCH p.translations WHERE p.id IN :ids")
    List<ProductEntity> findWithTranslationsByIds(@Param("ids") List<UUID> ids);

    /** La otra mitad de la tanda: las variantes, que son las que llevan peso y precio propios. */
    @Query("SELECT DISTINCT p FROM ProductEntity p LEFT JOIN FETCH p.variants WHERE p.id IN :ids")
    List<ProductEntity> findWithVariantsByIds(@Param("ids") List<UUID> ids);

    /** Total publicado: la portada lo enseña sin necesidad de abrir el listado. */
    long countByStatus(ProductStatus status);

    /**
     * Variante de escaparate de {@link #findByStatus}: solo productos con al menos UNA imagen ya
     * espejada a nuestro storage (cdn_url no nulo). Garantiza que lo listado siempre renderiza una
     * imagen y oculta los productos sin imagen utilizable, sin borrarlos (el admin los sigue viendo;
     * reaparecen solos en cuanto se les espeje una imagen). Usar esta en rutas públicas; dejar
     * {@link #findByStatus} para conteos/admin.
     */
    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@appHiddenCategories.idsForQuery()})
            """)
    Page<ProductEntity> findVisibleByStatus(@Param("status") ProductStatus status, Pageable pageable);

    /** Productos visibles de una etiqueta, paginados en la base (antes se cargaban todos sus ids). */
    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM ProductTagEntity t WHERE t.product = p AND LOWER(t.tag) = LOWER(:tag))
              AND (p.category IS NULL OR p.category.id NOT IN :#{@appHiddenCategories.idsForQuery()})
            ORDER BY p.monthlySales DESC NULLS LAST, p.id ASC
            """)
    List<ProductEntity> findVisibleByTag(@Param("status") ProductStatus status, @Param("tag") String tag,
            Pageable pageable);

    /**
     * Cuántos productos ve de verdad el cliente: los mismos que lista {@link #findVisibleByStatus}.
     *
     * <p>La portada anunciaba el conteo de {@code countByStatus}, que incluye los productos sin imagen
     * espejada —invisibles en el catálogo—. El 26-ago-2026 eso eran 415 de 4.830: la portada prometía 4.830
     * y al entrar había 4.415. Un conteo que no se puede recorrer no es un conteo, es una promesa
     * incumplida, así que la portada usa este y {@code countByStatus} se queda para el panel de admin.
     */
    @Query("""
            SELECT count(p) FROM ProductEntity p
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@appHiddenCategories.idsForQuery()})
            """)
    long countVisibleByStatus(@Param("status") ProductStatus status);

    /**
     * Productos que caben en el hueco de un paquete y se pueden añadir de uno en uno: visibles, con partida, con
     * peso y con pedido mínimo de una unidad. Los más vendidos primero; donde se cobra arancel por partida
     * ({@code conArancel}), antes los que lo llevan cubierto en su precio.
     *
     * <p>El peso es el de la ficha; el de cada variante lo comprueba quien llama, que ya las carga.
     */
    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status
              AND p.moq <= 1
              AND p.hsCode IS NOT NULL AND p.hsCode <> ''
              AND p.weightGrams > 0 AND p.weightGrams <= :gramos
              AND (:admiteBateria = true OR UPPER(p.batteryType) = 'NONE')
              AND p.id NOT IN :excluidos
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@appHiddenCategories.idsForQuery()})
            ORDER BY CASE WHEN :conArancel = true AND p.dutyUserEur > 0 THEN 0 ELSE 1 END, p.monthlySales DESC, p.id ASC
            """)
    List<ProductEntity> findFittingInPackage(@Param("status") ProductStatus status, @Param("gramos") int grams,
            @Param("admiteBateria") boolean admiteBateria, @Param("excluidos") Collection<UUID> excluidos,
            @Param("conArancel") boolean withDuty, Pageable pageable);

    /**
     * Candidatos para los ejemplos de la guía de bienvenida: productos que el cliente puede comprar de
     * verdad y que se pueden declarar y pesar.
     *
     * <p>Se exige HS, material y peso porque de esos tres sale lo que la guía enseña: la partida
     * arancelaria —HS6 más descripción más origen— y el porte, que va por peso. Un producto sin peso
     * mentiría en el envío, y uno sin HS no tiene partida que compartir con nadie.
     *
     * <p>Ordenados por ventas para que los ejemplos sean artículos reconocibles del catálogo y no el
     * primer registro que devuelva la tabla.
     */
    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status
              AND p.hsCode IS NOT NULL AND p.customsMaterial IS NOT NULL
              AND p.weightGrams IS NOT NULL AND p.weightGrams > 0
              AND p.basePrice IS NOT NULL AND p.basePrice > 0
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
            ORDER BY p.monthlySales DESC NULLS LAST, p.id ASC
            """)
    List<ProductEntity> findWelcomeExampleCandidates(@Param("status") ProductStatus status, Pageable pageable);

    /**
     * Escaparate — productos VISIBLES que tienen vídeo de explicación ({@code hasVideo = true}). Filtra en
     * BD (no trae un lote y filtra en memoria), así la sección "Productos con vídeo" del home los encuentra
     * aunque estén lejos en el catálogo. Misma visibilidad que {@link #findVisibleByStatus} (activo + imagen
     * espejada). Orden por trendScore para mostrar primero los más relevantes.
     */
    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status
              AND p.hasVideo = TRUE
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@appHiddenCategories.idsForQuery()})
            ORDER BY p.trendScore DESC NULLS LAST, p.id ASC
            """)
    Page<ProductEntity> findVisibleWithVideo(@Param("status") ProductStatus status, Pageable pageable);

    /** Admin product list filtered by category (any status). */
    Page<ProductEntity> findByCategoryId(UUID categoryId, Pageable pageable);

    /** Admin product list filtered by category and status. */
    Page<ProductEntity> findByCategoryIdAndStatus(UUID categoryId, ProductStatus status, Pageable pageable);

    // Escaparate: EXISTS sobre una imagen con cdn_url no nulo → solo se listan productos cuya imagen
    // renderiza de verdad (espejada a nuestro storage). Misma lógica que findVisibleByStatus.
    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@appHiddenCategories.idsForQuery()})
            ORDER BY p.trendScore DESC NULLS LAST, p.id ASC
            """)
    Page<ProductEntity> findTopByTrendScore(@Param("status") ProductStatus status, Pageable pageable);

    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status AND p.category.id = :categoryId
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@appHiddenCategories.idsForQuery()})
            ORDER BY p.trendScore DESC NULLS LAST, p.id ASC
            """)
    Page<ProductEntity> findByCategoryOrderByTrend(@Param("categoryId") UUID categoryId,
            @Param("status") ProductStatus status, Pageable pageable);

    /**
     * Listado del storefront con filtros aplicados en SQL — sustituye al stream
     * Java del controlador que se cargaba 2000 productos en memoria.
     * <p>
     * Todos los parámetros aceptan {@code null} y se omiten en la query mediante
     * el patrón {@code :p IS NULL OR p.col = :p}. Los índices compuestos creados
     * en {@code schema-v29-perf-composite-indexes.sql} cubren las combinaciones
     * más golpeadas (status+category+trend, status+supplier, status+ship_from).
     *
     * <p>El sort no se expresa aquí porque Spring lo añade desde el {@code Pageable}.
     *
     * <p><b>Precisión del texto libre</b> (buscar "botas" devolvía vestidos y blazers):
     * <ul>
     *   <li>{@code lang} — el fuzzy ({@code nx_wmatch}) SOLO se aplica al título del idioma activo. Al
     *       evaluarlo contra los 8 idiomas a la vez, "botas" (es) casaba con "botao" (pt) con similitud
     *       0.50 ≥ 0.45. El LIKE literal sí sigue cruzando idiomas: una subcadena exacta es intencional.</li>
     *   <li>{@code wide} — las descripciones solo se miran si se pide. Una falda cuya descripción dice
     *       "combina con botas" no es un resultado de "botas"; el servicio reintenta con {@code wide=true}
     *       únicamente cuando el match fuerte (título/slug/atributo/variante) no devuelve nada.</li>
     *   <li>{@code ranked} — con texto y orden "best_match", los productos que llevan el término EN EL
     *       TÍTULO van primero y el resto (atributo, variante, descripción) después. Con {@code false}
     *       todos empatan a 0 y manda el {@code Sort} del {@code Pageable} (precio, novedad…).</li>
     * </ul>
     */
    // DROP-556: CAST(:needle AS string) y CAST(:shipFrom AS string) son
    // necesarios — Hibernate JPA, al hacer el binding de un parámetro String null
    // contra PostgreSQL, envía `setNull(BYTES)` por defecto y la query falla con
    // "operator does not exist: text ~~ bytea". El CAST fuerza el tipo varchar.
    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@appHiddenCategories.idsForQuery()})
              AND (:categoryId IS NULL OR p.category.id = :categoryId)
              AND (:supplierId IS NULL OR p.supplier.id = :supplierId)
              AND (:minPrice   IS NULL OR p.basePrice >= :minPrice)
              AND (:maxPrice   IS NULL OR p.basePrice <= :maxPrice)
              AND (CAST(:shipFrom AS string) IS NULL OR p.shipFrom = CAST(:shipFrom AS string))
              AND (:conSubsidioDeEnvio IS NULL
                   OR (:conSubsidioDeEnvio = TRUE  AND COALESCE(p.shippingUserCny, 0) > 0)
                   OR (:conSubsidioDeEnvio = FALSE AND COALESCE(p.shippingUserCny, 0) = 0))
              AND (:selfPickup IS NULL OR COALESCE(p.selfPickup, FALSE) = :selfPickup)
              AND (:hasVideo   IS NULL OR COALESCE(p.hasVideo, FALSE) = :hasVideo)
              AND (:minRating  IS NULL OR p.rating >= :minRating)
              AND (:minInv     IS NULL OR p.inventoryCount >= :minInv)
              AND (:verified   IS NULL OR COALESCE(p.verified, FALSE) = :verified)
              AND (CAST(:stockCountry AS string) IS NULL
                   OR EXISTS (SELECT 1 FROM ProductEntity pc JOIN pc.stockCountries sc
                              WHERE pc = p AND sc = CAST(:stockCountry AS string)))
              AND (CAST(:needle AS string) IS NULL
                   OR nx_norm(p.titleZh)    LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%')
                   OR nx_norm(p.externalId) LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%')
                   OR nx_norm(p.slug)       LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%')
                   OR nx_wmatch(CAST(:needle AS string), p.titleZh) = TRUE
                   OR EXISTS (SELECT 1 FROM ProductTranslationEntity t
                              WHERE t.product = p
                                AND (nx_norm(t.title) LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%')
                                     OR (t.language = CAST(:lang AS string)
                                         AND nx_wmatch(CAST(:needle AS string), t.title) = TRUE)))
                   OR EXISTS (SELECT 1 FROM ProductAttributeEntity a
                              WHERE a.product = p
                                AND nx_norm(a.attrValue) LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%'))
                   OR EXISTS (SELECT 1 FROM VariantOptionEntity vo JOIN vo.values vv
                              WHERE vo.product = p
                                AND (nx_norm(vv.valueZh) LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%')
                                     OR nx_norm(vv.value) LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%')))
                   OR EXISTS (SELECT 1 FROM VariantValueTranslationEntity vt
                              WHERE vt.variantValue.option.product = p
                                AND nx_norm(vt.value) LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%'))
                   OR (:wide = TRUE
                       AND EXISTS (SELECT 1 FROM ProductTranslationEntity t2
                                   WHERE t2.product = p
                                     AND (nx_norm(t2.shortDescription) LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%')
                                          OR nx_norm(t2.description)   LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%')))))
            ORDER BY CASE WHEN :ranked = FALSE THEN 0
                          WHEN nx_norm(p.titleZh) LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%') THEN 0
                          WHEN EXISTS (SELECT 1 FROM ProductTranslationEntity tr
                                       WHERE tr.product = p
                                         AND nx_norm(tr.title) LIKE CONCAT('%', nx_norm(CAST(:needle AS string)), '%')) THEN 0
                          ELSE 1 END ASC
            """)
    // OJO: aquí NO se añade desempate por id. Esta consulta recibe el Sort del Pageable (lo construye
    // `CatalogStorefrontReadService.sortFor`, que YA termina en id), y Spring Data CONCATENA ese Sort
    // detrás del ORDER BY de la consulta. Un `p.id ASC` escrito aquí quedaría ANTES del criterio del
    // usuario —`ORDER BY relevancia, id, basePrice`— y el id mandaría sobre el precio: ordenar por
    // «precio ascendente» dejaba de ordenar por precio. Lo detectó CatalogFlowIT.ordenPorPrecio.
    // Un parámetro por filtro es una exigencia de Spring Data: cada :nombre de la consulta se enlaza con un
    // argumento del método. Agruparlos en un record obligaría a reescribir la consulta con expresiones SpEL
    // y a tocar el binding de nulos (los CAST de arriba), que es justo lo que rompía la búsqueda en DROP-556.
    @SuppressWarnings("java:S107")
    Page<ProductEntity> searchStorefront(@Param("status") ProductStatus status, @Param("needle") String needle,
            @Param("categoryId") UUID categoryId, @Param("supplierId") UUID supplierId,
            @Param("minPrice") BigDecimal minPrice, @Param("maxPrice") BigDecimal maxPrice,
            @Param("shipFrom") String shipFrom, @Param("conSubsidioDeEnvio") Boolean withShippingSubsidy,
            @Param("selfPickup") Boolean selfPickup, @Param("hasVideo") Boolean hasVideo,
            @Param("minRating") BigDecimal minRating, @Param("minInv") Integer minInv,
            @Param("verified") Boolean verified, @Param("stockCountry") String stockCountry, @Param("lang") String lang,
            @Param("wide") boolean wide, @Param("ranked") boolean ranked, Pageable pageable);

    /**
     * Cuántos productos VISIBLES hay por país donde están (desplegable del filtro). Visible = lo mismo que
     * exige {@link #searchStorefront}: ACTIVE, con imagen espejada y fuera de las categorías ocultas en la app
     * (si la petición es de la app). Si se contara más ancho, el desplegable ofrecería un país que luego
     * devuelve una lista vacía.
     *
     * <p>Filas {@code [country_code, count]}, por cuenta descendente y luego por código.
     */
    @Query("""
            SELECT sc, COUNT(DISTINCT p.id) FROM ProductEntity p JOIN p.stockCountries sc
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@appHiddenCategories.idsForQuery()})
            GROUP BY sc
            ORDER BY COUNT(DISTINCT p.id) DESC, sc ASC
            """)
    List<Object[]> countVisibleByStockCountry(@Param("status") ProductStatus status);

    /**
     * Productos del escaparate restringidos a un conjunto de identificadores — el camino que se usa cuando
     * el texto libre lo ha resuelto OpenSearch.
     *
     * <p>El reparto de responsabilidades es deliberado: el buscador decide QUÉ casa y en qué orden de
     * relevancia (que es lo que sabe hacer bien en 8 idiomas), y esta consulta aplica lo que solo la base
     * de datos sabe — visibilidad real (publicado y con imagen espejada) y el resto de filtros. Así el
     * índice no necesita conocer reglas de negocio ni reindexarse cuando cambia un margen.
     *
     * <p>Sin paginación a propósito: el conjunto ya viene acotado por el buscador y quien llama ordena por
     * relevancia y pagina en memoria, porque ese orden no existe en SQL.
     */
    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status
              AND p.id IN :ids
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@appHiddenCategories.idsForQuery()})
              AND (:categoryId IS NULL OR p.category.id = :categoryId)
              AND (:supplierId IS NULL OR p.supplier.id = :supplierId)
              AND (CAST(:shipFrom AS string) IS NULL OR p.shipFrom = CAST(:shipFrom AS string))
              AND (:conSubsidioDeEnvio IS NULL
                   OR (:conSubsidioDeEnvio = TRUE  AND COALESCE(p.shippingUserCny, 0) > 0)
                   OR (:conSubsidioDeEnvio = FALSE AND COALESCE(p.shippingUserCny, 0) = 0))
              AND (:selfPickup IS NULL OR COALESCE(p.selfPickup, FALSE) = :selfPickup)
              AND (:hasVideo IS NULL OR COALESCE(p.hasVideo, FALSE) = :hasVideo)
              AND (:minRating IS NULL OR p.rating >= :minRating)
              AND (:minInv IS NULL OR p.inventoryCount >= :minInv)
              AND (:verified IS NULL OR COALESCE(p.verified, FALSE) = :verified)
              AND (CAST(:stockCountry AS string) IS NULL
                   OR EXISTS (SELECT 1 FROM ProductEntity pc JOIN pc.stockCountries sc
                              WHERE pc = p AND sc = CAST(:stockCountry AS string)))
            """)
    @SuppressWarnings("java:S107")
    List<ProductEntity> searchStorefrontByIds(@Param("status") ProductStatus status, @Param("ids") List<UUID> ids,
            @Param("categoryId") UUID categoryId, @Param("supplierId") UUID supplierId,
            @Param("shipFrom") String shipFrom, @Param("conSubsidioDeEnvio") Boolean withShippingSubsidy,
            @Param("selfPickup") Boolean selfPickup, @Param("hasVideo") Boolean hasVideo,
            @Param("minRating") BigDecimal minRating, @Param("minInv") Integer minInv,
            @Param("verified") Boolean verified, @Param("stockCountry") String stockCountry);

    /**
     * Admin free-text search across the WHOLE catalogue and ALL languages, mirroring the storefront
     * {@link #searchStorefront} matching rules but WITHOUT the {@code ACTIVE}-only / has-image constraints
     * (the admin list must surface every product, in any status, with or without an image). Matches the
     * needle against the Chinese title, the supplier external id, the slug and every translation
     * ({@link com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity}:
     * title / short description / description — i.e. ES/EN/PT/…). Optional {@code status}/{@code categoryId}
     * filters still apply. The {@code needle} is expected already lower-cased and non-null (callers only use
     * this method when the free-text box has content).
     */
    @Query("""
            SELECT p FROM ProductEntity p
            WHERE (:status IS NULL OR p.status = :status)
              AND (:categoryId IS NULL OR p.category.id = :categoryId)
              AND (:verified IS NULL OR p.verified = :verified)
              AND (:minCost IS NULL OR p.basePrice >= :minCost)
              AND (:maxCost IS NULL OR p.basePrice <= :maxCost)
              AND (CAST(:stockCountry AS string) IS NULL
                   OR EXISTS (SELECT 1 FROM ProductEntity pc JOIN pc.stockCountries sc
                              WHERE pc = p AND sc = CAST(:stockCountry AS string)))
              AND (:minSales IS NULL OR p.monthlySales >= :minSales)
              AND (:minTrend IS NULL OR p.trendScore >= :minTrend)
              AND (:conDesde = FALSE OR p.ingestedAt >= :createdFrom)
              AND (:conHasta = FALSE OR p.ingestedAt < :createdTo)
              AND (:needle = ''
                   OR nx_norm(p.titleZh)    LIKE CONCAT('%', nx_norm(:needle), '%')
                   OR nx_norm(p.externalId) LIKE CONCAT('%', nx_norm(:needle), '%')
                   OR nx_norm(p.slug)       LIKE CONCAT('%', nx_norm(:needle), '%')
                   OR nx_wmatch(:needle, p.titleZh) = TRUE
                   OR EXISTS (SELECT 1 FROM ProductTranslationEntity t
                              WHERE t.product = p
                                AND (nx_norm(t.title) LIKE CONCAT('%', nx_norm(:needle), '%')
                                     OR (t.language = CAST(:lang AS string)
                                         AND nx_wmatch(:needle, t.title) = TRUE)))
                   OR EXISTS (SELECT 1 FROM ProductAttributeEntity a
                              WHERE a.product = p
                                AND nx_norm(a.attrValue) LIKE CONCAT('%', nx_norm(:needle), '%'))
                   OR EXISTS (SELECT 1 FROM VariantOptionEntity vo JOIN vo.values vv
                              WHERE vo.product = p
                                AND (nx_norm(vv.valueZh) LIKE CONCAT('%', nx_norm(:needle), '%')
                                     OR nx_norm(vv.value) LIKE CONCAT('%', nx_norm(:needle), '%')))
                   OR EXISTS (SELECT 1 FROM VariantValueTranslationEntity vt
                              WHERE vt.variantValue.option.product = p
                                AND nx_norm(vt.value) LIKE CONCAT('%', nx_norm(:needle), '%'))
                   OR (:wide = TRUE
                       AND EXISTS (SELECT 1 FROM ProductTranslationEntity t2
                                   WHERE t2.product = p
                                     AND (nx_norm(t2.shortDescription) LIKE CONCAT('%', nx_norm(:needle), '%')
                                          OR nx_norm(t2.description)   LIKE CONCAT('%', nx_norm(:needle), '%')))))
            """)
    @SuppressWarnings("java:S107")
    Page<ProductEntity> searchAdminInRange(@Param("status") ProductStatus status, @Param("categoryId") UUID categoryId,
            @Param("needle") String needle, @Param("verified") Boolean verified, @Param("lang") String lang,
            @Param("wide") boolean wide,
            // Filtros de la tabla del panel. El COSTE va en CNY, que es como está guardado: la columna del
            // panel lo convierte a la moneda del administrador, así que el navegador deshace esa conversión
            // antes de mandarlo. Filtrar aquí y no en memoria mantiene exacto el total y la paginación.
            @Param("minCost") BigDecimal minCost, @Param("maxCost") BigDecimal maxCost,
            @Param("minSales") Integer minSales, @Param("minTrend") BigDecimal minTrend,
            @Param("conDesde") boolean withFrom, @Param("createdFrom") Instant createdFrom,
            @Param("conHasta") boolean withUntil, @Param("createdTo") Instant createdTo,
            // País donde está el producto (ISO alfa-2 en mayúsculas); nulo = sin filtro.
            @Param("stockCountry") String stockCountry, Pageable pageable);

    /**
     * La búsqueda del panel, con el rango por fecha de CARGA opcional.
     *
     * <p>La exportación tenía su propia consulta, y por eso la lista y el volcado podían decir cosas
     * distintas sobre el mismo catálogo. Ahora es UNA, y el rango de fechas entra aquí.
     *
     * <p>El rango se activa con un BOOLEANO y la fecha nunca viaja nula, y eso no es un rodeo: un
     * `Instant` nulo lo manda Hibernate como `bytea` y PostgreSQL tumba la consulta ENTERA —«cannot cast
     * type bytea to timestamp with time zone»—. Es el mismo fallo de DROP-556 con los String, pero aquí
     * el CAST del JPQL no lo salva, porque lo que está mal es el enlace del parámetro, no el SQL. Y sin
     * rango de fechas —el uso normal de la lista— los dos llegarían nulos: no fallaría la exportación,
     * fallaría el panel entero.
     */
    @SuppressWarnings("java:S107")
    default Page<ProductEntity> searchAdmin(ProductStatus status, UUID categoryId, String needle, Boolean verified,
            String lang, boolean wide, BigDecimal minCost, BigDecimal maxCost, Integer minSales, BigDecimal minTrend,
            Instant createdFrom, Instant createdTo, String stockCountry, Pageable pageable) {
        return searchAdminInRange(status, categoryId, needle, verified, lang, wide, minCost, maxCost, minSales,
                minTrend, createdFrom != null, createdFrom == null ? Instant.EPOCH : createdFrom, createdTo != null,
                createdTo == null ? Instant.EPOCH : createdTo, stockCountry, pageable);
    }

    /** IDs (distintos) de categorías con productos del estado dado ingeridos desde {@code since} — campaña de novedades. */
    @Query("""
            SELECT DISTINCT p.category.id FROM ProductEntity p
             WHERE p.status = :status AND p.category IS NOT NULL AND p.ingestedAt >= :since
            """)
    List<UUID> findCategoryIdsWithProductsIngestedSince(@Param("status") ProductStatus status,
            @Param("since") Instant since);

    /**
     * Las ternas aduaneras distintas del catálogo —partida, material y uso—, las más pobladas primero.
     *
     * <p>Es la entrada de la siembra de {@code customs_declaration_group}: una fila aquí es un grupo de
     * declaración candidato. Se agrupa por los valores <b>en crudo</b> y se normaliza después en Java
     * (ver {@link CustomsTripleRow}), así que la misma terna puede venir en varias filas con distinta
     * grafía; el orden por cuenta descendente hace que la grafía mayoritaria sea la que dé el borrador.
     */
    @Query("""
            SELECT new com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CustomsTripleRow(
                       p.hsCode, p.customsMaterial, p.customsUsage, COUNT(p))
            FROM ProductEntity p
            WHERE p.hsCode IS NOT NULL AND p.hsCode <> ''
            GROUP BY p.hsCode, p.customsMaterial, p.customsUsage
            ORDER BY COUNT(p) DESC
            """)
    List<CustomsTripleRow> customsTriples();

    /**
     * Los productos que comparten terna aduanera con un grupo de declaración: los que se declaran con su
     * misma descripción y por tanto <b>no abren línea nueva</b> en la aduana.
     *
     * <p>Es el filtro «ver los que no suman arancel». Devuelve solo identificadores porque la visibilidad
     * real del escaparate —publicado y con imagen espejada— y el resto de filtros los aplica después
     * {@link #searchStorefrontByIds}, que es el mismo camino por el que entran los resultados del buscador.
     *
     * <p>El orden es el que manda cuando el usuario no ha pedido otro, y termina en {@code id}: sin
     * desempate, dos productos con la misma tendencia y las mismas ventas pueden salir repetidos en una
     * página e inalcanzables en la siguiente.
     *
     * <p>La normalización tiene que coincidir con {@code CustomsDeclarationGroupService.normalizeKeyPart}.
     * {@code TRIM} y {@code UPPER} cubren lo que hay hoy en el catálogo (ni un solo valor con espacios
     * dobles ni con bordes sin recortar); el colapso de espacios interiores no se puede expresar en JPQL,
     * así que un valor futuro con dos espacios seguidos quedaría fuera del filtro — se vería el producto en
     * el catálogo general, nunca una promesa falsa.
     */
    @Query("""
            SELECT p.id FROM ProductEntity p
            WHERE p.status = :status
              AND p.hsCode LIKE CONCAT(CAST(:hs6 AS string), '%')
              AND UPPER(TRIM(COALESCE(p.customsMaterial, ''))) = CAST(:material AS string)
              AND UPPER(TRIM(COALESCE(p.customsUsage, ''))) = CAST(:usageCode AS string)
              AND (CAST(:origin AS string) IS NULL
                   OR UPPER(TRIM(COALESCE(p.countryOfOrigin, ''))) = CAST(:origin AS string))
            ORDER BY p.trendScore DESC, p.monthlySales DESC, p.id ASC
            """)
    List<UUID> idsForCustomsTriple(@Param("status") ProductStatus status, @Param("hs6") String hs6,
            @Param("material") String material, @Param("usageCode") String usageCode, @Param("origin") String origin);

    // ── v164: espejado del vídeo. Mismos métodos que ProductImageRepository usa para las imágenes, para
    // que el servicio de vídeo sea el mismo mecanismo y no uno nuevo que haya que aprender aparte. ──

    /** Lo recién importado primero: así el vídeo aparece en la ficha cuanto antes durante una carga. */
    List<ProductEntity> findTop50ByVideoMirrorStatusOrderByUpdatedAtDesc(MirrorStatus status);

    long countByVideoMirrorStatus(MirrorStatus status);

    /** Vídeos de un conjunto de productos en un estado — para espejar YA lo que se acaba de guardar. */
    List<ProductEntity> findByIdInAndVideoMirrorStatus(List<UUID> ids, MirrorStatus status);

    /**
     * ¿Hay OTRA ficha con ese mismo vídeo?
     *
     * <p>Se mira por las dos urls: {@code videoUrl} es la del origen —lo único que hay mientras el
     * espejado no ha terminado— y {@code videoCdnUrl} el fichero ya espejado, nombrado por el hash
     * de su contenido, donde convergen orígenes distintos que resultaron ser el mismo clip.
     */
    @Query("SELECT count(p) FROM ProductEntity p WHERE p.id <> :id "
            + "AND (p.videoUrl = :url OR p.videoCdnUrl = :url)")
    long countOtherProductsWithVideo(@Param("url") String url, @Param("id") UUID id);

    /** Marca el vídeo como espejado: fija la dirección en nuestro almacenamiento y sus metadatos. */
    @Modifying
    @Transactional
    @Query("UPDATE ProductEntity p SET p.videoCdnUrl = :cdnUrl, p.videoBytes = :bytes, p.videoHash = :hash, "
            + "p.videoMirrorStatus = :status, p.videoMirroredAt = :at, p.videoMirrorAttempts = 0 " + "WHERE p.id = :id")
    void markVideoMirrored(@Param("id") UUID id, @Param("cdnUrl") String cdnUrl, @Param("bytes") Long bytes,
            @Param("hash") String hash, @Param("status") MirrorStatus status, @Param("at") Instant at);

    /** Marca el fallo y suma un intento, que es lo que espacia el siguiente y lo que acaba parándolos. */
    @Modifying
    @Transactional
    @Query("UPDATE ProductEntity p SET p.videoMirrorStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.MirrorStatus.FAILED, "
            + "p.videoMirrorAttempts = coalesce(p.videoMirrorAttempts, 0) + 1 WHERE p.id = :id")
    void markVideoFailedAndCountAttempt(@Param("id") UUID id);

    /**
     * Candidatas a reintento: las fallidas que aún no han agotado sus intentos, de la más antigua a la
     * más nueva. Cuál toca de verdad lo decide el servicio con la espera de cada una; aquí solo se acota
     * el conjunto.
     */
    @Query("SELECT p FROM ProductEntity p "
            + "WHERE p.videoMirrorStatus = com.nx036.dropshipping.catalog.domain.enums.MirrorStatus.FAILED "
            + "AND coalesce(p.videoMirrorAttempts, 0) < :maxAttempts ORDER BY p.updatedAt ASC LIMIT :limit")
    List<ProductEntity> findVideosFailedForRetry(@Param("maxAttempts") int maxAttempts, @Param("limit") int limit);

    // ── v165: anuncio al bus, diferido. La petición marca; el barrido construye y publica. ──

    /** Los que esperan a ser anunciados, del más antiguo al más nuevo: nadie se queda atrás. */
    List<ProductEntity> findTop50ByBusStatusOrderByUpdatedAtAsc(BusAnnouncementStatus status);

    long countByBusStatus(BusAnnouncementStatus status);

    /**
     * Marca UN producto certificado como pendiente de anunciar. Si no está certificado no toca nada:
     * lo que no se vende en destino no se anuncia.
     */
    @Modifying(flushAutomatically = true)
    @Transactional
    @Query("UPDATE ProductEntity p SET p.busStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.PENDIENTE, "
            + "p.busAttempts = 0, p.busError = null WHERE p.id = :id AND p.verified = true")
    int markForAnnouncement(@Param("id") UUID id);

    /** Los identificadores de origen, de entre los pedidos, que están verificados (los únicos que se anuncian). */
    @Query("SELECT p.externalId FROM ProductEntity p WHERE p.externalId IN :externalIds AND p.verified = true")
    List<String> externalIdsVerificados(@Param("externalIds") List<String> externalIds);

    /** Marca en cola, por identificador de origen, los certificados de la lista. Devuelve cuántos marcó. */
    @Modifying(flushAutomatically = true)
    @Transactional
    @Query("UPDATE ProductEntity p SET p.busStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.PENDIENTE, "
            + "p.busAttempts = 0, p.busError = null WHERE p.externalId IN :externalIds AND p.verified = true")
    int markForAnnouncementByExternalId(@Param("externalIds") List<String> externalIds);

    /**
     * Verificados cuya ficha cambió DESPUÉS de su último anuncio, del más antiguo al más nuevo. Los que
     * ya están en cola o fallidos se dejan: están a la vista, y re-marcarlos les borraría el motivo.
     */
    @Query("SELECT p.id FROM ProductEntity p WHERE p.verified = true AND p.busAnnouncedAt IS NOT NULL "
            + "AND p.updatedAt > p.busAnnouncedAt AND p.busStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.ANUNCIADO ORDER BY p.updatedAt ASC")
    List<UUID> verifiedIdsChangedSinceAnnouncement(Pageable limite);

    /** Marca en cola los certificados de la lista de identificadores internos. */
    @Modifying(flushAutomatically = true)
    @Transactional
    @Query("UPDATE ProductEntity p SET p.busStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.PENDIENTE, "
            + "p.busAttempts = 0, p.busError = null WHERE p.id IN :ids AND p.verified = true")
    int markForAnnouncementByIds(@Param("ids") List<UUID> ids);

    /** Anunciado: la ficha ya está en la bandeja de salida. Se limpia el error de intentos previos. */
    @Modifying
    @Transactional
    @Query("UPDATE ProductEntity p SET p.busStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.ANUNCIADO, "
            + "p.busAnnouncedAt = :at, p.busError = null WHERE p.id = :id")
    void markBusAnnounced(@Param("id") UUID id, @Param("at") Instant at);

    /**
     * No se pudo anunciar. Se guarda el motivo —para poder enseñarlo en el panel— y se suma el intento.
     * Sigue en PENDIENTE mientras le queden intentos; el barrido decide cuándo darlo por perdido.
     */
    @Modifying
    @Transactional
    @Query("UPDATE ProductEntity p SET p.busAttempts = coalesce(p.busAttempts, 0) + 1, "
            + "p.busError = :error WHERE p.id = :id")
    void recordAnnouncementFailure(@Param("id") UUID id, @Param("error") String error);

    /**
     * Los que se dieron por perdidos, para ENSENARLOS en el panel. El admin marca un producto como
     * certificado y se va; si el anuncio no llegó a producción, nadie se enteraría sin esta lista.
     */
    List<ProductEntity> findTop100ByBusStatusInOrderByUpdatedAtDesc(List<BusAnnouncementStatus> statuses);

    /**
     * Devuelve a la cola todo lo que se dio por perdido, con el contador a cero.
     *
     * <p>El contador se reinicia a propósito: quien pulsa «reintentar» lo hace porque ha arreglado lo
     * que fallaba —el bus caído, una categoría que faltaba—, así que los intentos gastados contra el
     * problema anterior no deben restarle oportunidades al nuevo.
     */
    @Modifying
    @Transactional
    @Query("UPDATE ProductEntity p SET p.busStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.PENDIENTE, "
            + "p.busAttempts = 0 WHERE p.busStatus IN ("
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.FALLIDO, "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.RECHAZADO_EN_DESTINO)")
    int requeueFailedAnnouncements();

    /**
     * Una puerta cerrada, no un fallo pasajero: el motivo queda a la vista y el producto sale de la cola
     * SIN gastar intentos, porque reintentar no lo arregla —lo arregla quien corrige los datos, y al
     * editar el producto vuelve a quedar marcado—.
     */
    @Modifying
    @Transactional
    @Query("UPDATE ProductEntity p SET p.busStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.FALLIDO, p.busError = :error "
            + "WHERE p.id = :id")
    void blockAnnouncement(@Param("id") UUID id, @Param("error") String error);

    /**
     * El destino rechazó el producto. Solo si sigue en {@code ANUNCIADO} Y su último anuncio es anterior al
     * descarte: si desde entonces se editó y está de nuevo en cola, o se re-anunció y llegó bien, el
     * rechazo es de una versión anterior y anotarlo taparía lo que ya está bien. Cuenta porque el tema
     * conserva semanas de descartes y el consumidor los lee todos al arrancar.
     */
    @Modifying
    @Transactional
    @Query("UPDATE ProductEntity p SET p.busStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.RECHAZADO_EN_DESTINO, "
            + "p.busError = :motivo WHERE p.externalId = :externalId AND p.busStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.ANUNCIADO "
            + "AND (p.busAnnouncedAt IS NULL OR p.busAnnouncedAt <= :descartadoEn)")
    int markRejectedAtDestination(@Param("externalId") String externalId, @Param("motivo") String reason,
            @Param("descartadoEn") Instant descartadoEn);

    /** Se agotaron los intentos: deja de barrerse y queda a la vista con su motivo. */
    @Modifying
    @Transactional
    @Query("UPDATE ProductEntity p SET p.busStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus.FALLIDO WHERE p.id = :id")
    void giveUpAnnouncement(@Param("id") UUID id);

    /** Devuelve un vídeo a la cola. El contador de intentos NO se toca: es lo que espacia los reintentos. */
    @Modifying
    @Transactional
    @Query("UPDATE ProductEntity p SET p.videoMirrorStatus = "
            + "com.nx036.dropshipping.catalog.domain.enums.MirrorStatus.PENDING WHERE p.id IN :ids")
    void requeueVideos(@Param("ids") List<UUID> ids);

    /** Pares {@code [slug, título]} en un idioma, para volver a redactar los avisos que llevan productos. */
    @Query("SELECT p.slug, t.title FROM ProductEntity p JOIN p.translations t WHERE p.slug IN :slugs AND t.language = :lang")
    List<Object[]> titlesBySlug(@Param("slugs") Collection<String> slugs, @Param("lang") String lang);
}
