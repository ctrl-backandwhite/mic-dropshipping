package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.WarehouseServiceSettingEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.WarehouseServiceSettingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_HOME_SECTIONS;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRICING_AMOUNT;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRODUCT_DETAIL;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRODUCT_LIST;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRODUCT_SUMMARY;

/**
 * Importe GLOBAL de los servicios de almacén de YunExpress (etiquetado y reempaquetado), en CNY por
 * unidad vendida. Contrato: {@code docs/precio/CONTRATO-SERVICIOS-DE-ALMACEN-2026-11-27.md}.
 *
 * <p>El precio de CADA producto lo consulta, así que se guarda en memoria y se relee de la base como
 * mucho cada {@link #VIGENCIA_NANOS} ns: sin eso, tarificar un listado serían veinticuatro lecturas de
 * una tabla de una fila. Es una copia local a la réplica: al fijar el importe, la que recibe el PUT la
 * actualiza al instante y AVISA a las demás por Redis ({@link InvalidacionDePreciosEntreReplicas}), que
 * descartan su copia y vacían sus cachés de precio en segundos. Si el aviso falla, la copia caduca sola a
 * los 30 s y el precio ya calculado, con la caducidad de su caché {@code pricing}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WarehouseServiceSettingService {

    /** Cuánto se fía una réplica de lo que leyó: 30 s. */
    static final long VIGENCIA_NANOS = TimeUnit.SECONDS.toNanos(30);

    private final WarehouseServiceSettingRepository repository;
    /** Avisa a las demás réplicas, que tienen su propia copia del importe y su propia caché de precio. */
    private final InvalidacionDePreciosEntreReplicas invalidacion;

    private volatile Leido leido;

    /** Los dos importes globales, en CNY por unidad. */
    public record Importes(BigDecimal etiquetadoCny, BigDecimal reempaquetadoCny) {
    }

    private record Leido(Importes importes, long nanos) {
    }

    /** Los importes globales vigentes. Sin fila (no debería pasar: la migración la siembra) valen cero. */
    public Importes importesCny() {
        Leido actual = leido;
        long ahora = System.nanoTime();
        if (actual != null && ahora - actual.nanos() < VIGENCIA_NANOS) {
            return actual.importes();
        }
        Importes frescos = repository.findById(WarehouseServiceSettingEntity.ID_UNICO)
                .map(e -> new Importes(e.getEtiquetadoCny(), e.getReempaquetadoCny()))
                .orElseGet(() -> new Importes(BigDecimal.ZERO, BigDecimal.ZERO));
        leido = new Leido(frescos, ahora);
        return frescos;
    }

    /** Descarta la copia en memoria: la próxima lectura va a la base. Lo llama el aviso de otra réplica. */
    public void olvidarLoLeido() {
        leido = null;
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
    public Importes actualizar(BigDecimal etiquetadoCny, BigDecimal reempaquetadoCny) {
        WarehouseServiceSettingEntity fila = repository.findById(WarehouseServiceSettingEntity.ID_UNICO)
                .orElseGet(WarehouseServiceSettingEntity::new);
        fila.setEtiquetadoCny(etiquetadoCny);
        fila.setReempaquetadoCny(reempaquetadoCny);
        fila.setUpdatedAt(Instant.now());
        repository.save(fila);
        Importes nuevos = new Importes(etiquetadoCny, reempaquetadoCny);
        leido = new Leido(nuevos, System.nanoTime());
        invalidacion.publicarTrasCommit();
        log.info("::> [PRICING] Servicios de almacén globales: etiquetado={} CNY, reempaquetado={} CNY", etiquetadoCny,
                reempaquetadoCny);
        return nuevos;
    }
}
