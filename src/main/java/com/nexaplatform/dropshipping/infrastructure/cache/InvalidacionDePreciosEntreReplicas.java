package com.nexaplatform.dropshipping.infrastructure.cache;

import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_CUSTOMS_RULE;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_HOME_SECTIONS;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRICING_AMOUNT;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRODUCT_DETAIL;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRODUCT_LIST;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRODUCT_SUMMARY;

/**
 * Hace que un cambio de PRECIO llegue a TODAS las réplicas en segundos (28-nov-2026).
 *
 * <p>Las cachés de precio ({@code pricing}, y las fichas, listados y portada que lo llevan dentro) viven
 * en la JVM de cada réplica, y un {@code @CacheEvict} solo limpia la que atendió la petición. Hasta hoy
 * las demás servían el precio viejo hasta que caducaba la entrada (de 5 a 20 minutos): el administrador
 * fijaba el etiquetado en el panel, la ficha servida por la otra réplica seguía igual y no había ningún
 * error. Medido en PRE con 2 réplicas el 28-nov-2026.
 *
 * <p><b>Por qué Redis pub/sub y no el topic Kafka {@code cache.invalidation}:</b> ese topic ya tenía un
 * consumidor ({@link CacheInvalidationListener}) y ningún productor, pero su grupo de consumo es COMPARTIDO,
 * así que cada mensaje lo recibiría UNA sola réplica, y la invalidación necesita llegar a todas. Redis ya
 * está en el stack (sesiones), y un canal pub/sub sí entrega a cada suscriptor.
 *
 * <p>Quien cambia un precio llama a {@link #publicarTrasCommit()}: el aviso sale DESPUÉS del commit, porque
 * si saliera antes la otra réplica recargaría el valor viejo y lo volvería a cachear. Cada réplica que lo
 * recibe vacía sus cachés de precio y recarga el importe global de almacén. Si Redis falla, el cambio se
 * guarda igual y las otras réplicas caen en la caducidad de siempre.
 *
 * <p>Las REGLAS DE MARGEN viven en otra caché de cada réplica, la de {@link MarginService} (5 minutos). Hasta el
 * 17-dic-2026 el aviso no la tocaba: una regla creada en el panel tardó unos 7 minutos en llegar a la otra
 * réplica de PRE. Ahora quien recibe el aviso la olvida también.
 *
 * <p><b>SOLO SE TIRA LO QUE HA CAMBIADO</b> (23-dic-2026). Rehacer los precios de todo el catálogo cuesta minutos, y
 * hasta hoy se tiraban enteros al editar UN producto o al copiarse UNA foto: con alguien trabajando en el catálogo se
 * vaciaban cada 15-30 s, el precalentado no servía de nada y un filtro de precio tardaba de 54 a 68 s en PRE. Hay
 * tres alcances: todo ({@link #invalidarEnTodas()}: márgenes, rebajas, aduana), unos productos
 * ({@link #invalidarProductoTrasCommit(UUID)}) y solo las fichas, sin tocar precios ({@link #invalidarFichas()}).
 */
@Slf4j
@Component
public class InvalidacionDePreciosEntreReplicas implements MessageListener {

    /** Canal pub/sub de Redis. */
    static final String CANAL = "nexadrop:precio:invalidado";

    /** Fichas, listados y portada: llevan dentro el precio, pero también el texto y las fotos. */
    static final List<String> CACHES_DE_FICHAS = List.of(CACHE_PRODUCT_DETAIL, CACHE_PRODUCT_SUMMARY,
            CACHE_PRODUCT_LIST, CACHE_HOME_SECTIONS);

    /** Más productos que estos de una vez y sale mejor tirar todos los precios que recorrer la caché buscándolos. */
    static final int TOPE_DE_PRODUCTOS_SUELTOS = 200;

    /** El aviso es {@code instancia[|alcance[|ids]]}. Sin alcance es «todo», que es lo que mandan las versiones viejas. */
    private static final String SEPARADOR = "|";
    private static final String SOLO_FICHAS = "fichas";
    private static final String UNOS_PRODUCTOS = "productos";

    /** Quién soy, para no reaccionar a mi propio aviso: mi caché ya la vació el {@code @CacheEvict}. */
    private final String instancia = UUID.randomUUID().toString();

    private final ObjectProvider<StringRedisTemplate> redis;
    private final ObjectProvider<RedisConnectionFactory> conexiones;
    private final CacheManager cacheManager;
    /** Perezoso: el servicio del global depende de esta clase para publicar. */
    private final ObjectProvider<WarehouseServiceSettingService> servicioDeAlmacen;
    /** Perezoso por lo mismo: el ajuste MOQ de {@link MarginService} publica por aquí. */
    private final ObjectProvider<MarginService> margenes;

    /** Productos cambiados por un lote (bus o carga masiva) que las demás réplicas aún no saben. */
    private final Set<UUID> productosPendientes = ConcurrentHashMap.newKeySet();

    private RedisMessageListenerContainer contenedor;

    public InvalidacionDePreciosEntreReplicas(ObjectProvider<StringRedisTemplate> redis,
            ObjectProvider<RedisConnectionFactory> conexiones, CacheManager cacheManager,
            ObjectProvider<WarehouseServiceSettingService> servicioDeAlmacen, ObjectProvider<MarginService> margenes) {
        this.redis = redis;
        this.conexiones = conexiones;
        this.cacheManager = cacheManager;
        this.servicioDeAlmacen = servicioDeAlmacen;
        this.margenes = margenes;
    }

    /** Se suscribe al canal. Sin Redis no hace nada: la caducidad sigue valiendo. */
    @PostConstruct
    void suscribirse() {
        RedisConnectionFactory fabrica = conexiones.getIfAvailable();
        if (fabrica == null) {
            return;
        }
        try {
            contenedor = new RedisMessageListenerContainer();
            contenedor.setConnectionFactory(fabrica);
            contenedor.addMessageListener(this, new ChannelTopic(CANAL));
            contenedor.afterPropertiesSet();
            contenedor.start();
        } catch (Exception e) {
            log.warn("::> [PRICING] No se pudo suscribir a {}: los cambios de precio tardarán la caducidad en "
                    + "llegar a las demás réplicas ({})", CANAL, e.toString());
            contenedor = null;
        }
    }

    @PreDestroy
    void cerrar() {
        if (contenedor != null) {
            try {
                contenedor.destroy();
            } catch (Exception e) {
                log.debug("::> [PRICING] Cierre de la suscripción a {}: {}", CANAL, e.toString());
            }
        }
    }

    /**
     * Avisa a las demás réplicas de que el precio cambió. Con una transacción en curso espera a su commit;
     * sin ella, avisa en el acto.
     */
    public void publicarTrasCommit() {
        trasCommit(this::publicar);
    }

    /**
     * Tira TODOS los precios, fichas y listados, aquí y en las demás réplicas. Solo para lo que mueve el precio de
     * medio catálogo; para un producto está {@link #invalidarProductoTrasCommit(UUID)}.
     */
    public void invalidarEnTodas() {
        vaciaLasDeAqui();
        publicar();
    }

    /**
     * Para quien cambia el MARGEN (reglas o ajuste MOQ): tras el commit vacía las cachés con precio de ESTE proceso,
     * olvida las reglas de margen y avisa a los demás. Tras el commit y no antes: si esta réplica recargase las
     * reglas entre el cambio y el commit, leería las viejas y las daría por buenas cinco minutos más.
     */
    public void invalidarEnTodasTrasCommit() {
        trasCommit(this::invalidarEnTodas);
    }

    /**
     * Para quien edita UN producto: tras el commit tira sus precios y las fichas y listados, aquí y en las demás
     * réplicas. Los precios de los demás productos no dependen de él y se conservan.
     */
    public void invalidarProductoTrasCommit(UUID productId) {
        trasCommit(() -> invalidarProductos(Set.of(productId)));
    }

    /**
     * Para quien cambia algo que va dentro de la ficha SIN ser un precio, como la dirección de una imagen: tira
     * fichas y listados en todas las réplicas y deja los precios donde están.
     */
    public void invalidarFichas() {
        vacia(CACHES_DE_FICHAS);
        envia(instancia + SEPARADOR + SOLO_FICHAS);
    }

    private void invalidarProductos(Set<UUID> ids) {
        olvidaProductos(ids);
        envia(instancia + SEPARADOR + UNOS_PRODUCTOS + SEPARADOR
                + ids.stream().map(UUID::toString).collect(Collectors.joining(",")));
    }

    /** Con una transacción en curso espera a su commit; sin ella, en el acto. */
    private static void trasCommit(Runnable accion) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            accion.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                accion.run();
            }
        });
    }

    /**
     * Para los LOTES (bus, carga masiva): solo anota qué productos cambiaron. Un lote trae miles de fichas y avisar a
     * las réplicas por cada una las dejaría vaciando la caché sin parar; el aviso sale en
     * {@link #vuelcaLosCambiosDePrecio()}, como mucho cada 15 s (mismo patrón que el espejado de imágenes).
     * Con una transacción en curso la nota espera a su commit: si el volcado corriese antes, las réplicas
     * recargarían el precio viejo y lo volverían a cachear.
     */
    public void anotaCambioDePrecio(Collection<UUID> productos) {
        List<UUID> cambiados = productos.stream().filter(Objects::nonNull).toList();
        if (!cambiados.isEmpty()) {
            trasCommit(() -> productosPendientes.addAll(cambiados));
        }
    }

    /** Si hay algo anotado, lo olvida y avisa a todas las réplicas UNA vez, sea cual sea el número de notas. */
    @Scheduled(fixedDelay = 15_000)
    public void vuelcaLosCambiosDePrecio() {
        Set<UUID> cambiados = Set.copyOf(productosPendientes);
        if (cambiados.isEmpty()) {
            return;
        }
        productosPendientes.removeAll(cambiados);
        if (cambiados.size() > TOPE_DE_PRODUCTOS_SUELTOS) {
            invalidarEnTodas();
        } else {
            invalidarProductos(cambiados);
        }
    }

    /**
     * Vacía solo las cachés de ESTE proceso, sin avisar a nadie. Para lo que cada réplica puede decidir sola, como
     * una rebaja que llega a su hora de inicio o de fin.
     */
    public void vaciaSoloLasDeAqui() {
        vaciaLasDeAqui();
    }

    void publicar() {
        envia(instancia);
    }

    private void envia(String aviso) {
        StringRedisTemplate plantilla = redis.getIfAvailable();
        if (plantilla == null) {
            return;
        }
        try {
            plantilla.convertAndSend(CANAL, aviso);
        } catch (RuntimeException e) {
            log.warn("::> [PRICING] No se pudo avisar a las demás réplicas del cambio de precio: {}", e.toString());
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        recibir(new String(message.getBody(), StandardCharsets.UTF_8));
    }

    /** Tira en ESTA réplica lo que diga el aviso. El propio se ignora. */
    void recibir(String aviso) {
        String[] partes = aviso.split("\\" + SEPARADOR, 3);
        if (instancia.equals(partes[0])) {
            return;
        }
        String alcance = partes.length > 1 ? partes[1] : "";
        if (SOLO_FICHAS.equals(alcance)) {
            vacia(CACHES_DE_FICHAS);
            return;
        }
        if (UNOS_PRODUCTOS.equals(alcance) && partes.length == 3) {
            olvidaProductos(Arrays.stream(partes[2].split(",")).map(UUID::fromString).collect(Collectors.toSet()));
            return;
        }
        vaciaLasDeAqui();
        WarehouseServiceSettingService servicio = servicioDeAlmacen.getIfAvailable();
        if (servicio != null) {
            servicio.olvidarLoLeido();
        }
        log.info("::> [PRICING] Cambio de precio general recibido de otra réplica: cachés vaciadas");
    }

    private void vaciaLasDeAqui() {
        vacia(List.of(CACHE_PRICING_AMOUNT, CACHE_CUSTOMS_RULE));
        vacia(CACHES_DE_FICHAS);
        MarginService margen = margenes.getIfAvailable();
        if (margen != null) {
            margen.invalidateCache();
        }
    }

    private void vacia(List<String> nombres) {
        for (String nombre : nombres) {
            Cache cache = cacheManager.getCache(nombre);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    /** Las claves de los precios empiezan por el id del producto: divisa, país, canal y cliente van detrás. */
    private void olvidaProductos(Set<UUID> ids) {
        Cache precios = cacheManager.getCache(CACHE_PRICING_AMOUNT);
        if (precios != null) {
            if (precios.getNativeCache() instanceof com.github.benmanes.caffeine.cache.Cache<?, ?> enMemoria) {
                Set<String> suyos = ids.stream().map(UUID::toString).collect(Collectors.toSet());
                enMemoria.asMap().keySet().removeIf(clave -> suyos.contains(clave.toString().split(":", 2)[0]));
            } else {
                precios.clear();
            }
        }
        vacia(CACHES_DE_FICHAS);
    }
}
