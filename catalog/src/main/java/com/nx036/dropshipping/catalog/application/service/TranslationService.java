package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.infrastructure.integration.translation.TranslationProvider;
import com.nx036.dropshipping.catalog.infrastructure.messaging.ProductIngestedEvent;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@ConditionalOnProperty(prefix = "nexadrop.translation", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class TranslationService {

    private final TranslationProvider provider;
    private final StringRedisTemplate redis;
    private final ProductRepository productRepository;

    @Value("${nexadrop.translation.default-source:zh}")
    private String defaultSource;

    @Value("${nexadrop.translation.target-languages:es,en,pt}")
    private String targetLanguagesRaw;

    private List<String> targetLanguages() {
        return Arrays.stream(targetLanguagesRaw.split(",")).map(String::trim).toList();
    }

    // Map y no ProductIngestedEvent: el consumidor deserializa siempre a mapa, así que con el tipo
    // declarado este listener no llegaba a ejecutarse nunca —fallaba la conversión con cada mensaje—.
    @KafkaListener(topics = "product.ingested", groupId = "nexadrop-translation")
    @Transactional
    public void onProductIngested(Map<String, Object> message) {
        ProductIngestedEvent event = ProductIngestedEvent.from(message);
        if (event == null) {
            log.warn("Traducción: mensaje de product.ingested sin identificador utilizable, se ignora");
            return;
        }
        doTranslateProduct(event.productId());
    }

    @Transactional
    public void translateProduct(UUID productId) {
        doTranslateProduct(productId);
    }

    /**
     * El listener de Kafka llamaba a {@code translateProduct} con {@code this}, así que el
     * {@code @Transactional} de ese método no se aplicaba (la transacción la abría ya el listener).
     * El trabajo vive aquí sin anotar y cada entrada pública abre su propia transacción por proxy.
     */
    private void doTranslateProduct(UUID productId) {
        Optional<ProductEntity> opt = productRepository.findById(productId);
        if (opt.isEmpty())
            return;
        ProductEntity p = opt.get();
        for (String lang : targetLanguages()) {
            try {
                String title = translateCached(p.getTitleZh(), defaultSource, lang);
                String shortDesc = translateCached(p.getShortDescriptionZh(), defaultSource, lang);
                String desc = translateCached(p.getDescriptionZh(), defaultSource, lang);
                upsertTranslation(p, lang, title, shortDesc, desc);
            } catch (Exception e) {
                log.warn("Translation failed for product {} -> {}: {}", productId, lang, e.getMessage());
            }
        }
        productRepository.save(p);
    }

    private void upsertTranslation(ProductEntity p, String lang, String title, String shortDesc, String desc) {
        Optional<ProductTranslationEntity> existing = p.getTranslations().stream()
                .filter(t -> lang.equalsIgnoreCase(t.getLanguage())).findFirst();
        ProductTranslationEntity tr = existing.orElseGet(() -> {
            ProductTranslationEntity n = ProductTranslationEntity.builder().product(p).language(lang)
                    .provider(provider.name()).build();
            p.getTranslations().add(n);
            return n;
        });
        tr.setTitle(title);
        tr.setShortDescription(shortDesc);
        tr.setDescription(desc);
        tr.setProvider(provider.name());
    }

    private String translateCached(String text, String src, String tgt) {
        if (text == null || text.isBlank())
            return text;
        String key = "tr:" + tgt + ":" + cacheKey(text);
        String hit = redis.opsForValue().get(key);
        if (hit != null)
            return hit;
        String translated = provider.translate(text, src, tgt);
        if (translated != null)
            redis.opsForValue().set(key, translated, Duration.ofDays(90));
        return translated;
    }

    private static String cacheKey(String s) {
        try {
            // SHA-256 como CLAVE DE CACHÉ de una traducción; no protege nada (una colisión solo
            // devolvería otra traducción cacheada). Era SHA-1; se sube a SHA-256 para no arrastrar un
            // hash débil ni aunque el uso sea inofensivo —así el escáner tampoco lo señala—.
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(s.getBytes()));
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
