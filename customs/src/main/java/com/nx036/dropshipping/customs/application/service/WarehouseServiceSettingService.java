package com.nx036.dropshipping.customs.application.service;

import com.nx036.dropshipping.catalog.application.port.PriceInvalidation;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.WarehouseServiceSettingEntity;
import com.nx036.dropshipping.customs.infrastructure.persistence.repository.WarehouseServiceSettingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_HOME_SECTIONS;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRICING_AMOUNT;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_DETAIL;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_LIST;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_SUMMARY;

/**
 * Importe GLOBAL de los servicios de almacén de YunExpress (etiquetado y reempaquetado), en CNY por
 * unidad vendida. Contrato: {@code docs/precio/CONTRATO-SERVICIOS-DE-ALMACEN-2026-11-27.md}.
 *
 * <p>El precio de CADA producto lo consulta, así que se guarda en memoria y se relee de la base como
 * mucho cada {@link #VALIDITY_NANOS} ns: sin eso, tarificar un listado serían veinticuatro lecturas de
 * una tabla de una fila. Es una copia local a la réplica: al fijar el importe, la que recibe el PUT la
 * actualiza al instante y AVISA a las demás por Redis ({@link PriceInvalidation}), que
 * descartan su copia y vacían sus cachés de precio en segundos. Si el aviso falla, la copia caduca sola a
 * los 30 s y el precio ya calculado, con la caducidad de su caché {@code pricing}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WarehouseServiceSettingService {

    /** Cuánto se fía una réplica de lo que leyó: 30 s. */
    static final long VALIDITY_NANOS = TimeUnit.SECONDS.toNanos(30);

    private final WarehouseServiceSettingRepository repository;
    /** Avisa a las demás réplicas, que tienen su propia copia del importe y su propia caché de precio. */
    private final PriceInvalidation invalidation;

    private volatile CachedRead readNotice;

    /** Los dos importes globales, en CNY por unidad. */
    public record Amounts(BigDecimal etiquetadoCny, BigDecimal reempaquetadoCny) {
    }

    private record CachedRead(Amounts amounts, long nanos) {
    }

    /** Los importes globales vigentes. Sin fila (no debería pasar: la migración la siembra) valen cero. */
    public Amounts amountsCny() {
        CachedRead actual = readNotice;
        long now = System.nanoTime();
        if (actual != null && now - actual.nanos() < VALIDITY_NANOS) {
            return actual.amounts();
        }
        Amounts frescos = repository.findById(WarehouseServiceSettingEntity.SINGLE_ID)
                .map(e -> new Amounts(e.getLabelingCny(), e.getRepackagingCny()))
                .orElseGet(() -> new Amounts(BigDecimal.ZERO, BigDecimal.ZERO));
        readNotice = new CachedRead(frescos, now);
        return frescos;
    }

    /** Descarta la copia en memoria: la próxima lectura va a la base. Lo llama el aviso de otra réplica. */
    public void forgetRead() {
        readNotice = null;
    }

    /**
     * Fija los dos importes globales. Vacía las cachés que llevan precio: el cambio sube o baja el de todo
     * el catálogo que herede el global.
     */
    @Transactional
    @Caching(evict = {@CacheEvict(value = CACHE_PRICING_AMOUNT, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_DETAIL, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_SUMMARY, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_LIST, allEntries = true),
            @CacheEvict(value = CACHE_HOME_SECTIONS, allEntries = true)})
    public Amounts update(BigDecimal labelingCny, BigDecimal repackagingCny) {
        WarehouseServiceSettingEntity fila = repository.findById(WarehouseServiceSettingEntity.SINGLE_ID)
                .orElseGet(WarehouseServiceSettingEntity::new);
        fila.setLabelingCny(labelingCny);
        fila.setRepackagingCny(repackagingCny);
        fila.setUpdatedAt(Instant.now());
        repository.save(fila);
        Amounts newOnes = new Amounts(labelingCny, repackagingCny);
        readNotice = new CachedRead(newOnes, System.nanoTime());
        invalidation.publishAfterCommit();
        log.info("::> [PRICING] Servicios de almacén globales: etiquetado={} CNY, reempaquetado={} CNY", labelingCny,
                repackagingCny);
        return newOnes;
    }
}
