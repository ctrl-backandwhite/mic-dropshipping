package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.domain.enums.PaymentClientTarget;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentClientHolder;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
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
 * TODAS sus peticiones y que lee {@code PaymentClientFilter} → {@link PaymentClientHolder}. Sin cabecera (o con
 * una desconocida) todo es como siempre. Falsificarla no da nada: solo recorta el catálogo a quien la pone.
 *
 * <p><b>Qué es «oculta».</b> Las categorías con {@code category.oculta_en_app = true} y TODAS sus descendientes
 * (recursivo por {@code parent_id}, expandido en SQL: una subcategoría nueva hereda sin que nadie la marque).
 *
 * <p><b>Dónde se usa — y qué se rompe en la tienda si se olvida uno:</b>
 * <ul>
 *   <li>Consultas del escaparate de {@code ProductRepository} / {@code ProductJpaRepositoryAdapter}, por SpEL
 *       ({@code :#{@categoriasOcultasEnLaApp.idsParaConsulta()}}): listado, búsqueda por BD y por OpenSearch
 *       (el buscador solo devuelve ids y la BD decide), más vendidos, portada, sugerencias. Quitar una cláusula
 *       deja productos prohibidos en la lista de la app.</li>
 *   <li>El buscador {@code /api/search} (OpenSearch devuelve el documento entero): {@code must_not} por
 *       {@code categoryId} con {@link #ocultas()}.</li>
 *   <li>Árbol y listados de categorías, ficha por slug/id/externo, relacionados, por etiqueta, favoritos e
 *       historial: {@link #oculta}, {@link #oculto} y {@link #exigeVisible}.</li>
 *   <li><b>Cachés</b>: la respuesta de la app y la de la web NO pueden compartir entrada. {@link #claveDeCache()}
 *       entra en {@code currencyAwareKeyGenerator} y en la clave de {@code searchTyped}; y {@code HttpCacheFilter}
 *       añade {@code X-Client} a {@code Vary}. Olvidarlo hace que la web reciba la lista recortada de la app —o,
 *       peor, que la app reciba de la caché de la web lo que Google prohíbe.</li>
 * </ul>
 *
 * <p>El conjunto se cachea 5 minutos por réplica (como el resto de cachés de catálogo; no hay invalidación entre
 * réplicas). Nada edita la marca en caliente: solo una migración.
 */
// Nombre EXPLÍCITO: las consultas la citan por SpEL (@categoriasOcultasEnLaApp) y un @Import (los @DataJpaTest)
// registra el bean con el nombre completo de la clase, no con este.
@Service("categoriasOcultasEnLaApp")
@RequiredArgsConstructor
public class CategoriasOcultasEnLaApp {

    /** Un id que no existe: {@code NOT IN ()} no es válido en SQL, así que «ninguna» se pasa como este. */
    private static final UUID NINGUNA = new UUID(0, 0);
    private static final Duration TTL = Duration.ofMinutes(5);

    private final CategoryRepository categorias;

    private record Instantanea(Set<UUID> ids, long cargadaEn) {
    }

    private volatile Instantanea instantanea;

    /** ¿La petición en curso viene de la app móvil? */
    public boolean activa() {
        return deLaApp();
    }

    private static boolean deLaApp() {
        return PaymentClientHolder.get() == PaymentClientTarget.MOBILE;
    }

    /** Las categorías ocultas para ESTA petición: vacío para la web. */
    public Set<UUID> ocultas() {
        return activa() ? todas() : Set.of();
    }

    public boolean oculta(UUID categoryId) {
        return categoryId != null && ocultas().contains(categoryId);
    }

    public boolean oculto(ProductEntity producto) {
        return producto != null && producto.getCategory() != null && oculta(producto.getCategory().getId());
    }

    /** 404 si la categoría está oculta para esta petición: no se confirma que existe. */
    public void exigeVisible(UUID categoryId) {
        if (oculta(categoryId)) {
            throw new NotFoundException("Category");
        }
    }

    /** Lo que se enlaza en {@code NOT IN} de las consultas del escaparate: nunca vacío. */
    public List<UUID> idsParaConsulta() {
        Set<UUID> ids = ocultas();
        return ids.isEmpty() ? List.of(NINGUNA) : List.copyOf(ids);
    }

    /**
     * {@code app} o {@code web}: la parte de toda clave de caché cuya respuesta dependa de esta regla. Estática a
     * propósito: la usa el generador de claves de {@code CacheConfig} y expresiones SpEL de {@code @Cacheable},
     * que no tienen (ni deben tener) una instancia a mano.
     */
    public static String claveDeCacheActual() {
        return deLaApp() ? "app" : "web";
    }

    /** Lo mismo que {@link #claveDeCacheActual()}, para quien ya tiene la instancia. */
    public String claveDeCache() {
        return claveDeCacheActual();
    }

    /** Descarta lo cargado; la siguiente lectura va a la base. */
    public void invalida() {
        instantanea = null;
    }

    private Set<UUID> todas() {
        Instantanea actual = instantanea;
        long ahora = System.nanoTime();
        if (actual == null || ahora - actual.cargadaEn() > TTL.toNanos()) {
            actual = new Instantanea(Set.copyOf(categorias.idsOcultosEnLaApp()), ahora);
            instantanea = actual;
        }
        return actual.ids();
    }
}
