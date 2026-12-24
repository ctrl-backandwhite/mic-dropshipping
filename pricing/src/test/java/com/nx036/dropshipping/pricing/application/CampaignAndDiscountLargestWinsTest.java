package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.pricing.application.service.PromotionService.Discounted;
import com.nx036.dropshipping.pricing.domain.enums.PromotionKind;
import com.nx036.dropshipping.pricing.domain.enums.PromotionScope;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionTargetEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRedemptionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionTargetRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Entre promociones automáticas gana la que más descuenta, sea cual sea su ámbito; nunca se suman y nunca bajan
 * del precio base.
 *
 * <p>Qué se rompería en producción: una campaña global de 10 puntos tapando una rebaja de producto de 15 (el
 * cliente pagaría más de lo anunciado), o dos campañas sumándose y vendiendo por debajo del precio base.
 */
class CampaignAndDiscountLargestWinsTest {

    /** Precio con margen 30 sobre un precio base de 100: cada punto de campaña resta 1,00. */
    private static final BigDecimal PRICE = new BigDecimal("130.00");
    private static final BigDecimal FLOOR = new BigDecimal("100.00");

    private final PromotionRepository promotionRepository = mock(PromotionRepository.class);
    private final PromotionTargetRepository targetRepository = mock(PromotionTargetRepository.class);
    private final CategoryRepository categoryRepository = mock(CategoryRepository.class);
    private final UUID categoryId = UUID.randomUUID();
    private ProductEntity product;
    private PromotionService service;

    @BeforeEach
    void prepare() {
        CategoryEntity category = new CategoryEntity();
        category.setId(categoryId);
        product = new ProductEntity();
        product.setId(UUID.randomUUID());
        product.setCategory(category);
        when(categoryRepository.findById(categoryId)).thenReturn(Optional.of(category));
        service = new PromotionService(promotionRepository, targetRepository, categoryRepository,
                mock(PromotionRedemptionRepository.class), null);
    }

    private PromotionEntity campaign(UUID id, String name, String points, PromotionScope scope, int priority) {
        PromotionEntity p = PromotionEntity.builder().id(id).name(name).kind(PromotionKind.SEASONAL).scope(scope)
                .percentOff(new BigDecimal(points)).priority(priority).active(true).createdAt(Instant.now()).build();
        if (scope == PromotionScope.CATEGORY) {
            when(targetRepository.findByPromotionId(id)).thenReturn(
                    List.of(PromotionTargetEntity.builder().promotionId(id).categoryId(categoryId).build()));
        } else if (scope == PromotionScope.PRODUCT) {
            when(targetRepository.findByPromotionId(id)).thenReturn(
                    List.of(PromotionTargetEntity.builder().promotionId(id).productId(product.getId()).build()));
        }
        return p;
    }

    private Discounted apply(PromotionEntity... live) {
        when(promotionRepository.findLive(any())).thenReturn(List.of(live));
        return service.applyAutomatic(product, PRICE, FLOOR);
    }

    @Test
    @DisplayName("campaña global, de categoría y rebaja de producto: gana la mayor sin importar el ámbito")
    void theLargestWinsRegardlessOfScope() {
        PromotionEntity global = campaign(UUID.randomUUID(), "Global", "10", PromotionScope.ALL, 0);
        PromotionEntity fromCategory = campaign(UUID.randomUUID(), "Categoría", "25", PromotionScope.CATEGORY, 0);
        PromotionEntity fromProduct = campaign(UUID.randomUUID(), "Producto", "15", PromotionScope.PRODUCT, 0);

        Discounted d = apply(global, fromCategory, fromProduct);

        // 25 puntos de margen sobre el base 100: 130 - 25 = 105. NO 130-10-25-15 ni encadenado.
        assertThat(d.promotionName()).isEqualTo("Categoría");
        assertThat(d.finalAmount()).isEqualByComparingTo("105.00");
    }

    @Test
    @DisplayName("la rebaja de producto gana si es la mayor, aunque haya una global y una de categoría")
    void theProductOneWinsIfItIsLargest() {
        Discounted d = apply(campaign(UUID.randomUUID(), "Global", "10", PromotionScope.ALL, 0),
                campaign(UUID.randomUUID(), "Categoría", "20", PromotionScope.CATEGORY, 0),
                campaign(UUID.randomUUID(), "Producto", "28", PromotionScope.PRODUCT, 0));

        assertThat(d.promotionName()).isEqualTo("Producto");
        assertThat(d.finalAmount()).isEqualByComparingTo("102.00");
    }

    @Test
    @DisplayName("el suelo recorta: una campaña de más puntos que el margen se queda en el precio base")
    void theFloorCaps() {
        Discounted d = apply(campaign(UUID.randomUUID(), "Loca", "60", PromotionScope.ALL, 0),
                campaign(UUID.randomUUID(), "Normal", "20", PromotionScope.PRODUCT, 0));

        assertThat(d.promotionName()).isEqualTo("Loca");
        assertThat(d.finalAmount()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("en un empate de descuento manda la prioridad")
    void aTieIsDecidedByPriority() {
        Discounted d = apply(campaign(UUID.randomUUID(), "Baja", "20", PromotionScope.ALL, 1),
                campaign(UUID.randomUUID(), "Alta", "20", PromotionScope.CATEGORY, 5));

        assertThat(d.promotionName()).isEqualTo("Alta");
    }

    @Test
    @DisplayName("en un empate total gana la de menor id, venga la lista en el orden que venga")
    void aTotalTieIsDeterministic() {
        UUID lowest = new UUID(0, 1);
        UUID largest = new UUID(0, 2);
        PromotionEntity a = campaign(lowest, "Menor", "20", PromotionScope.ALL, 3);
        PromotionEntity b = campaign(largest, "Mayor", "20", PromotionScope.CATEGORY, 3);

        assertThat(apply(a, b).promotionName()).isEqualTo("Menor");
        assertThat(apply(b, a).promotionName()).isEqualTo("Menor");
    }

    /** El precalentado preguntaba por cada producto: 1.041 millones de lecturas de una tabla vacía en PRE. */
    @Test
    @DisplayName("una tanda de precios sin petición consulta las rebajas una vez, y la siguiente vuelve a preguntar")
    void oneBatchQueriesDiscountsOnce() {
        PromotionEntity global = campaign(UUID.randomUUID(), "Global", "10", PromotionScope.ALL, 0);
        when(promotionRepository.findLive(any())).thenReturn(List.of(global));

        List<Discounted> batchRun = PromotionService.inOneBatch(() -> List
                .of(service.applyAutomatic(product, PRICE, FLOOR), service.applyAutomatic(product, PRICE, FLOOR)));
        assertThat(batchRun).allSatisfy(d -> assertThat(d.finalAmount()).isEqualByComparingTo("120.00"));
        verify(promotionRepository, times(1)).findLive(any());

        PromotionService.inOneBatch(() -> service.applyAutomatic(product, PRICE, FLOOR));
        service.applyAutomatic(product, PRICE, FLOOR);
        verify(promotionRepository, times(3)).findLive(any());
    }
}
