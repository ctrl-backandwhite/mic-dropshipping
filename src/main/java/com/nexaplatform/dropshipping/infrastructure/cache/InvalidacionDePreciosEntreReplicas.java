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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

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
 */
@Slf4j
@Component
public class InvalidacionDePreciosEntreReplicas implements MessageListener {

    /** Canal pub/sub de Redis. */
    static final String CANAL = "nexadrop:precio:invalidado";

    /** Las cachés cuyo contenido lleva un precio dentro. */
    static final List<String> CACHES_CON_PRECIO = List.of(CACHE_PRICING_AMOUNT, CACHE_PRODUCT_DETAIL,
            CACHE_PRODUCT_SUMMARY, CACHE_PRODUCT_LIST, CACHE_HOME_SECTIONS);

    /** Quién soy, para no reaccionar a mi propio aviso: mi caché ya la vació el {@code @CacheEvict}. */
    private final String instancia = UUID.randomUUID().toString();

    private final ObjectProvider<StringRedisTemplate> redis;
    private final ObjectProvider<RedisConnectionFactory> conexiones;
    private final CacheManager cacheManager;
    /** Perezoso: el servicio del global depende de esta clase para publicar. */
    private final ObjectProvider<WarehouseServiceSettingService> servicioDeAlmacen;
    /** Perezoso por lo mismo: el ajuste MOQ de {@link MarginService} publica por aquí. */
    private final ObjectProvider<MarginService> margenes;

    /** Hay un precio cambiado por un lote (bus o carga masiva) que las demás réplicas aún no saben. */
    private final AtomicBoolean cambioDePrecioPendiente = new AtomicBoolean();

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
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publicar();
                }
            });
        } else {
            publicar();
        }
    }

    /**
     * Vacía las fichas y listados de ESTE proceso y avisa a los demás. Para quien cambia algo que va dentro de la
     * ficha sin ser un precio —la dirección de una imagen— y no tiene un {@code @CacheEvict} que limpie lo suyo.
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
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidarEnTodas();
                }
            });
        } else {
            invalidarEnTodas();
        }
    }

    /**
     * Para los LOTES (bus, carga masiva): solo anota que el precio cambió. Un lote trae miles de fichas y avisar a
     * las réplicas por cada una las dejaría vaciando la caché sin parar; el aviso sale en
     * {@link #vuelcaLosCambiosDePrecio()}, como mucho cada 15 s (mismo patrón que el espejado de imágenes).
     * Con una transacción en curso la nota espera a su commit: si el volcado corriese antes, las réplicas
     * recargarían el precio viejo y lo volverían a cachear.
     */
    public void anotaCambioDePrecio() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cambioDePrecioPendiente.set(true);
                }
            });
        } else {
            cambioDePrecioPendiente.set(true);
        }
    }

    /** Si hay algo anotado, lo olvida y vacía las cachés de todas las réplicas UNA vez, sea cual sea el número de notas. */
    @Scheduled(fixedDelay = 15_000)
    public void vuelcaLosCambiosDePrecio() {
        if (cambioDePrecioPendiente.getAndSet(false)) {
            invalidarEnTodas();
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
        StringRedisTemplate plantilla = redis.getIfAvailable();
        if (plantilla == null) {
            return;
        }
        try {
            plantilla.convertAndSend(CANAL, instancia);
        } catch (RuntimeException e) {
            log.warn("::> [PRICING] No se pudo avisar a las demás réplicas del cambio de precio: {}", e.toString());
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        recibir(new String(message.getBody(), StandardCharsets.UTF_8));
    }

    /** Vacía las cachés de precio y las reglas de margen de ESTA réplica y recarga el global. Ignora el aviso propio. */
    void recibir(String origen) {
        if (instancia.equals(origen)) {
            return;
        }
        vaciaLasDeAqui();
        WarehouseServiceSettingService servicio = servicioDeAlmacen.getIfAvailable();
        if (servicio != null) {
            servicio.olvidarLoLeido();
        }
        log.info("::> [PRICING] Cambio de precio o de imágenes recibido de otra réplica: cachés vaciadas");
    }

    private void vaciaLasDeAqui() {
        for (String nombre : CACHES_CON_PRECIO) {
            Cache cache = cacheManager.getCache(nombre);
            if (cache != null) {
                cache.clear();
            }
        }
        MarginService margen = margenes.getIfAvailable();
        if (margen != null) {
            margen.invalidateCache();
        }
    }
}
