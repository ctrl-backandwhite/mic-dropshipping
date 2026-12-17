package com.nexaplatform.dropshipping.infrastructure.cache;

import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/**
 * Hace que una rebaja que empieza o acaba SOLA a su hora cambie el precio que se enseña (17-dic-2026).
 *
 * <p>Los precios cacheados dependen de qué promociones están vivas, pero a las 00:00 en que arranca una campaña
 * nadie edita nada, así que ningún {@code @CacheEvict} salta: catálogo, favoritos y ficha seguían con el precio
 * anterior hasta que caducaba la caché (hasta 20 min), mientras el cobro —que no usa caché— aplicaba el nuevo.
 *
 * <p>Cada minuto, CADA réplica pregunta a la base si alguna promoción cruzó su inicio o su fin desde la última
 * vez y, si es así, vacía sus propias cachés. No publica: todas las réplicas ven el mismo reloj y hacen la misma
 * pregunta, así que no hace falta avisarse entre ellas (y no hay cerrojo, porque cada una limpia lo suyo).
 */
@Slf4j
@Component
public class VigilanteDeRebajas {

    private final PromotionRepository promociones;
    private final InvalidacionDePreciosEntreReplicas invalidacion;
    private final Clock reloj;

    /** Hasta dónde se ha mirado. La primera vez es el arranque: lo anterior ya se cargó con la caché vacía. */
    private Instant ultimaRevision;

    public VigilanteDeRebajas(PromotionRepository promociones, InvalidacionDePreciosEntreReplicas invalidacion,
            Clock reloj) {
        this.promociones = promociones;
        this.invalidacion = invalidacion;
        this.reloj = reloj;
        this.ultimaRevision = reloj.instant();
    }

    @Scheduled(fixedDelay = 60_000)
    public void revisa() {
        Instant ahora = reloj.instant();
        try {
            if (promociones.countConCambioDeVigencia(ultimaRevision, ahora) > 0) {
                invalidacion.vaciaSoloLasDeAqui();
                log.info("::> [PRICING] Una rebaja empezó o acabó: cachés de precio de esta réplica vaciadas");
            }
            ultimaRevision = ahora;
        } catch (RuntimeException e) {
            // La ventana no avanza: se reintenta entera en la vuelta siguiente y ninguna frontera se pierde.
            log.warn("::> [PRICING] No se pudo comprobar el inicio/fin de rebajas: {}", e.toString());
        }
    }
}
