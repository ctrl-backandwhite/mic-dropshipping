package com.nx036.dropshipping.catalog.infrastructure.integration.storage;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * El encargo de la tienda al trabajador que espeja: «copia YA las imágenes de estos productos».
 *
 * <p>Desde que el espejado vive en su propio despliegue, la tienda tiene {@code mirror-enabled=false} y la
 * copia inmediata al importar no hacía nada: un producto recién llegado esperaba al barrido con las fotos
 * del proveedor, que responde 403 a quien las enlaza desde otra web (medido en PRO el 10-dic-2026).
 *
 * <p>Va por Redis pub/sub, que ya está en el stack. Si Redis falla no se pierde nada: las imágenes siguen
 * PENDING y las recoge el barrido.
 */
@Slf4j
@Component
public class OnDemandMirroring implements MessageListener {

    static final String CHANNEL = "nexadrop:imagenes:espejar";
    /** Ids por mensaje: una carga masiva no viaja en uno solo. */
    static final int IDS_PER_MESSAGE = 200;

    private final ObjectProvider<StringRedisTemplate> redis;
    private final ObjectProvider<RedisConnectionFactory> connections;
    /** Perezoso: el espejado depende de esta clase para encargar. */
    private final ObjectProvider<ImageMirrorService> mirroring;
    private final boolean thisProcessMirrors;

    private RedisMessageListenerContainer container;

    public OnDemandMirroring(ObjectProvider<StringRedisTemplate> redis,
            ObjectProvider<RedisConnectionFactory> connections, ObjectProvider<ImageMirrorService> mirroring,
            @Value("${nexadrop.storage.mirror-enabled:true}") boolean thisProcessMirrors) {
        this.redis = redis;
        this.connections = connections;
        this.mirroring = mirroring;
        this.thisProcessMirrors = thisProcessMirrors;
    }

    /** Solo escucha quien espeja; la tienda solo encarga. */
    @PostConstruct
    void subscribe() {
        RedisConnectionFactory factory = thisProcessMirrors ? connections.getIfAvailable() : null;
        if (factory == null) {
            return;
        }
        try {
            container = new RedisMessageListenerContainer();
            container.setConnectionFactory(factory);
            container.addMessageListener(this, new ChannelTopic(CHANNEL));
            container.afterPropertiesSet();
            container.start();
        } catch (Exception e) {
            log.warn("Espejado: no se pudo suscribir a {}; las imágenes nuevas esperarán al barrido ({})", CHANNEL,
                    e.toString());
            container = null;
        }
    }

    @PreDestroy
    void close() {
        if (container != null) {
            try {
                container.destroy();
            } catch (Exception e) {
                log.debug("Espejado: cierre de la suscripción a {}: {}", CHANNEL, e.toString());
            }
        }
    }

    /** Pide al trabajador que espeje estos productos. Nunca lanza. */
    public void request(List<UUID> productIds) {
        StringRedisTemplate template = redis.getIfAvailable();
        if (template == null) {
            return;
        }
        try {
            for (int i = 0; i < productIds.size(); i += IDS_PER_MESSAGE) {
                List<UUID> batchRun = productIds.subList(i, Math.min(productIds.size(), i + IDS_PER_MESSAGE));
                template.convertAndSend(CHANNEL,
                        batchRun.stream().map(UUID::toString).collect(Collectors.joining(",")));
            }
        } catch (RuntimeException e) {
            log.warn("Espejado: no se pudo encargar; las imágenes esperarán al barrido: {}", e.toString());
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        receive(new String(message.getBody(), StandardCharsets.UTF_8));
    }

    /** Lo ilegible se ignora: un encargo perdido solo retrasa, porque queda el barrido. */
    void receive(String body) {
        List<UUID> ids = new ArrayList<>();
        for (String id : body.split(",")) {
            try {
                ids.add(UUID.fromString(id.trim()));
            } catch (IllegalArgumentException e) {
                log.debug("Espejado: encargo ilegible «{}»", id);
            }
        }
        ImageMirrorService service = mirroring.getIfAvailable();
        if (service != null && !ids.isEmpty()) {
            service.mirrorProductsAsync(ids);
        }
    }
}
