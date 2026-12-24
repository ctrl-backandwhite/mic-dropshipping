package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.application.service.RequestClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * LA ÚNICA fuente de qué categorías no enseña la app móvil. Decisión del titular (14-dic-2026) por las
 * políticas de Google Play: se ocultan SOLO en la app; la web sigue igual.
 *
 * <p><b>Cuándo se aplica.</b> Cuando la petición trae la cabecera {@code X-Client: mobile}, que la app manda en
 * TODAS sus peticiones y que resuelve {@link RequestClient}. Sin cabecera (o con
 * una desconocida) todo es como siempre. Falsificarla no da nada: solo recorta el catálogo a quien la pone.
 *
 * <p><b>Qué es «oculta».</b> Las categorías con {@code category.oculta_en_app = true} y TODAS sus descendientes
 * (recursivo por {@code parent_id}, expandido en SQL: una subcategoría nueva hereda sin que nadie la marque).
 *
 * <p><b>Dónde se usa — y qué se rompe en la tienda si se olvida uno:</b>
 * <ul>
 *   <li>Consultas del escaparate de {@code ProductRepository} / {@code ProductJpaRepositoryAdapter}, por SpEL
 *       ({@code :#{@appHiddenCategories.idsForQuery()}}): listado, búsqueda por BD y por OpenSearch
 *       (el buscador solo devuelve ids y la BD decide), más vendidos, portada, sugerencias. Quitar una cláusula
 *       deja productos prohibidos en la lista de la app.</li>
 *   <li>El buscador {@code /api/search} (OpenSearch devuelve el documento entero): {@code must_not} por
 *       {@code categoryId} con {@link #hiddenOnes()}.</li>
 *   <li>Árbol y listados de categorías, ficha por slug/id/externo, relacionados, por etiqueta, favoritos e
 *       historial: {@link #hidden}, {@link #masked} y {@link #exigeVisible}.</li>
 *   <li><b>Cachés</b>: la respuesta de la app y la de la web NO pueden compartir entrada. {@link #claveDeCache()}
 *       entra en {@code currencyAwareKeyGenerator} y en la clave de {@code searchTyped}; y {@code HttpCacheFilter}
 *       añade {@code X-Client} a {@code Vary}. Olvidarlo hace que la web reciba la lista recortada de la app —o,
 *       peor, que la app reciba de la caché de la web lo que Google prohíbe.</li>
 * </ul>
 *
 * <p>El conjunto se cachea 5 minutos por réplica (como el resto de cachés de catálogo; no hay invalidación entre
 * réplicas). Nada edita la marca en caliente: solo una migración.
 */
// Nombre EXPLÍCITO: las consultas la citan por SpEL (@appHiddenCategories) y un @Import (los @DataJpaTest)
// registra el bean con el nombre completo de la clase, no con este.
@Service("appHiddenCategories")
@RequiredArgsConstructor
public class AppHiddenCategories {

    /** Un id que no existe: {@code NOT IN ()} no es válido en SQL, así que «ninguna» se pasa como este. */
    private static final UUID NONE = new UUID(0, 0);
    private static final Duration TTL = Duration.ofMinutes(5);

    private final CategoryRepository categorias;

    private record Instantanea(Set<UUID> ids, long loadedAt) {
    }

    private volatile Instantanea snapshot;

    /** ¿La petición en curso viene de la app móvil? */
    public boolean isActiveEntry() {
        return RequestClient.esApp();
    }

    /** Las categorías ocultas para ESTA petición: vacío para la web. */
    public Set<UUID> hiddenOnes() {
        return isActiveEntry() ? allOnes() : Set.of();
    }

    public boolean hidden(UUID categoryId) {
        return categoryId != null && hiddenOnes().contains(categoryId);
    }

    public boolean masked(ProductEntity product) {
        return product != null && product.getCategory() != null && hidden(product.getCategory().getId());
    }

    /** 404 si la categoría está oculta para esta petición: no se confirma que existe. */
    public void exigeVisible(UUID categoryId) {
        if (hidden(categoryId)) {
            throw new NotFoundException(CatalogErrorCode.CATEGORY_NOT_FOUND);
        }
    }

    /** Lo que se enlaza en {@code NOT IN} de las consultas del escaparate: nunca vacío. */
    public List<UUID> idsForQuery() {
        Set<UUID> ids = hiddenOnes();
        return ids.isEmpty() ? List.of(NONE) : List.copyOf(ids);
    }

    /**
     * {@code app} o {@code web}: la parte de toda clave de caché cuya respuesta dependa de esta regla. Estática a
     * propósito: la usa el generador de claves de {@code CacheConfig} y expresiones SpEL de {@code @Cacheable},
     * que no tienen (ni deben tener) una instancia a mano.
     */
    public static String claveDeCacheActual() {
        return RequestClient.clave();
    }

    /** Lo mismo que {@link #claveDeCacheActual()}, para quien ya tiene la instancia. */
    public String claveDeCache() {
        return claveDeCacheActual();
    }

    /** Descarta lo cargado; la siguiente lectura va a la base. */
    public void invalida() {
        snapshot = null;
    }

    private Set<UUID> allOnes() {
        Instantanea actual = snapshot;
        long now = System.nanoTime();
        if (actual == null || now - actual.loadedAt() > TTL.toNanos()) {
            actual = new Instantanea(Set.copyOf(categorias.idsHiddenInApp()), now);
            snapshot = actual;
        }
        return actual.ids();
    }
}
