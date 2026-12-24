package com.nx036.dropshipping.storefront.application.service;

import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.storefront.infrastructure.persistence.repository.ProductViewRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Historial de fichas visitadas por el usuario. Alimenta dos cosas: la página «lo que has visto» de su área
 * y el correo recordatorio de cada tres días.
 *
 * <p>Solo se registra con SESIÓN INICIADA — quien llama trae siempre el usuario de la autenticación, nunca
 * del cuerpo de la petición. Anotar una visita es idempotente: repetirla mueve la fecha, no crea otra fila.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProductViewHistoryService {

    /**
     * Cuántas fichas conserva el historial de cada usuario.
     *
     * <p>Es un tope DURO, no solo de lectura: al abrir la ficha número cincuenta y uno se borra la visita
     * más antigua. Antes se guardaban todas y solo se leían las primeras doscientas, de modo que la tabla
     * crecía sin fin con filas que nadie iba a mirar y que únicamente desaparecían al cumplir los noventa
     * días de retención.
     *
     * <p>Cincuenta es lo que se pidió y encaja con para qué sirve esto: recordarle a alguien por dónde ha
     * pasado hace poco. Nadie baja a la visita número doscientos, y guardar el rastro entero de una
     * persona sin que vaya a usarse es acumular dato personal por acumularlo.
     */
    public static final int MAX_HISTORY = 50;

    /** Retención del historial: pasados estos días, la visita se borra. */
    public static final Duration RETENCION = Duration.ofDays(90);

    private final ProductViewRepository viewRepository;
    private final ProductRepository productRepository;
    private final PricingService pricingService;

    /**
     * Una ficha del historial con el precio que vio quien la visitó.
     *
     * <p>El precio va aquí y no se recalcula al pintar la página: rehacerlo son, por cada una de las
     * cincuenta fichas, una conversión de divisa, el margen del país de registro, el IVA, el envío, las dos
     * bolsas de subvención y el recargo fijo. Eso es lo que hacía lento el historial.
     *
     * <p>Puede venir a nulo en las visitas anteriores al 4-sep-2026, que se anotaron sin precio; para esas
     * el listado vuelve al cálculo de siempre.
     */
    public record ViewedProduct(UUID productId, BigDecimal price, String currency, String formateado) {
    }

    /**
     * Anota que el usuario ha abierto la ficha del producto.
     *
     * @throws NotFoundException si el producto no existe: sin esta comprobación, cualquiera podría sembrar
     *         el historial con identificadores inventados que luego nadie sabría pintar.
     */
    @Transactional
    public void record(UUID userId, UUID productId) {
        if (!productRepository.existsById(productId)) {
            throw new NotFoundException(CatalogErrorCode.PRODUCT_NOT_FOUND);
        }
        // El precio se calcula AQUÍ, en el servidor, y con el contexto de quien mira: su país de registro
        // decide el margen y su moneda el importe. Es el mismo que acaba de ver en la ficha. No se acepta
        // del navegador: un importe que viajara desde el cliente lo podría poner cualquiera.
        VisitPrice price = productSheetPrice(productId);
        viewRepository.registerVisit(userId, productId, Instant.now(), price.amount(), price.currency(),
                price.formateado());
        // La ficha recién vista empuja fuera a la más antigua en cuanto se pasa del tope. Se poda aquí y
        // no en un barrido nocturno porque el historial se lee justo después de escribirlo —el usuario
        // vuelve a su página desde la propia ficha— y con la poda diferida vería una lista más larga de
        // lo que promete hasta que el barrido pasara.
        viewRepository.pruneExcess(userId, MAX_HISTORY);
    }

    /** IDs del historial del usuario, del visitado más recientemente al más antiguo. */
    @Transactional(readOnly = true)
    public List<UUID> viewedProductIds(UUID userId) {
        return viewRepository.findProductIdsByUserId(userId, Limit.of(MAX_HISTORY));
    }

    /** El historial con el precio que vio el usuario, del más reciente al más antiguo. */
    @Transactional(readOnly = true)
    public List<ViewedProduct> viewedProducts(UUID userId) {
        return viewRepository.findViewedProductsByUserId(userId, Limit.of(MAX_HISTORY));
    }

    /** Lo que cuesta la ficha para quien la está mirando, ya resuelto. */
    private VisitPrice productSheetPrice(UUID productId) {
        try {
            ProductEntity product = productRepository.findById(productId).orElse(null);
            if (product == null) {
                return VisitPrice.NO_PRICE;
            }
            PricedAmount price = pricingService.priceFor(product);
            return new VisitPrice(price.displayAmount(), price.displayCurrency(), price.displayFormatted());
        } catch (Exception e) {
            // Que no se pueda calcular el precio no puede impedir que quede constancia de la visita: el
            // historial sirve para reencontrar el producto, y el precio es un adorno útil, no el dato.
            log.warn("Historial: no se pudo resolver el precio del producto {}: {}", productId, e.toString());
            return VisitPrice.NO_PRICE;
        }
    }

    private record VisitPrice(BigDecimal amount, String currency, String formateado) {
        static final VisitPrice NO_PRICE = new VisitPrice(null, null, null);
    }

    /**
     * Borra las visitas que superan la retención.
     *
     * @return cuántas filas se han eliminado.
     */
    @Transactional
    public int purgeExpired() {
        Instant limite = Instant.now().minus(RETENCION);
        int deleted = viewRepository.deleteByViewedAtBefore(limite);
        if (deleted > 0) {
            log.info("Historial de visitas: {} filas purgadas por superar los {} días de retención", deleted,
                    RETENCION.toDays());
        }
        return deleted;
    }
}
