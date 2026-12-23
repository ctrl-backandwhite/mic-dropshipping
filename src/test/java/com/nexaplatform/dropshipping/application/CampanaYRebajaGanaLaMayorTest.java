package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.PromotionService;
import com.nexaplatform.dropshipping.application.service.PromotionService.Discounted;
import com.nexaplatform.dropshipping.domain.enums.PromotionKind;
import com.nexaplatform.dropshipping.domain.enums.PromotionScope;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CategoryEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PromotionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PromotionTargetEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRedemptionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionTargetRepository;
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
class CampanaYRebajaGanaLaMayorTest {

    /** Precio con margen 30 sobre un precio base de 100: cada punto de campaña resta 1,00. */
    private static final BigDecimal PRECIO = new BigDecimal("130.00");
    private static final BigDecimal SUELO = new BigDecimal("100.00");

    private final PromotionRepository promotionRepository = mock(PromotionRepository.class);
    private final PromotionTargetRepository targetRepository = mock(PromotionTargetRepository.class);
    private final CategoryRepository categoryRepository = mock(CategoryRepository.class);
    private final UUID categoriaId = UUID.randomUUID();
    private ProductEntity producto;
    private PromotionService servicio;

    @BeforeEach
    void preparar() {
        CategoryEntity categoria = new CategoryEntity();
        categoria.setId(categoriaId);
        producto = new ProductEntity();
        producto.setId(UUID.randomUUID());
        producto.setCategory(categoria);
        when(categoryRepository.findById(categoriaId)).thenReturn(Optional.of(categoria));
        servicio = new PromotionService(promotionRepository, targetRepository, categoryRepository,
                mock(PromotionRedemptionRepository.class), null);
    }

    private PromotionEntity campana(UUID id, String nombre, String puntos, PromotionScope ambito, int prioridad) {
        PromotionEntity p = PromotionEntity.builder().id(id).name(nombre).kind(PromotionKind.SEASONAL).scope(ambito)
                .percentOff(new BigDecimal(puntos)).priority(prioridad).active(true).createdAt(Instant.now()).build();
        if (ambito == PromotionScope.CATEGORY) {
            when(targetRepository.findByPromotionId(id)).thenReturn(
                    List.of(PromotionTargetEntity.builder().promotionId(id).categoryId(categoriaId).build()));
        } else if (ambito == PromotionScope.PRODUCT) {
            when(targetRepository.findByPromotionId(id)).thenReturn(
                    List.of(PromotionTargetEntity.builder().promotionId(id).productId(producto.getId()).build()));
        }
        return p;
    }

    private Discounted aplicar(PromotionEntity... vivas) {
        when(promotionRepository.findLive(any())).thenReturn(List.of(vivas));
        return servicio.applyAutomatic(producto, PRECIO, SUELO);
    }

    @Test
    @DisplayName("campaña global, de categoría y rebaja de producto: gana la mayor sin importar el ámbito")
    void ganaLaMayorSinImportarElAmbito() {
        PromotionEntity global = campana(UUID.randomUUID(), "Global", "10", PromotionScope.ALL, 0);
        PromotionEntity deCategoria = campana(UUID.randomUUID(), "Categoría", "25", PromotionScope.CATEGORY, 0);
        PromotionEntity deProducto = campana(UUID.randomUUID(), "Producto", "15", PromotionScope.PRODUCT, 0);

        Discounted d = aplicar(global, deCategoria, deProducto);

        // 25 puntos de margen sobre el base 100: 130 - 25 = 105. NO 130-10-25-15 ni encadenado.
        assertThat(d.promotionName()).isEqualTo("Categoría");
        assertThat(d.finalAmount()).isEqualByComparingTo("105.00");
    }

    @Test
    @DisplayName("la rebaja de producto gana si es la mayor, aunque haya una global y una de categoría")
    void ganaLaDeProductoSiEsLaMayor() {
        Discounted d = aplicar(campana(UUID.randomUUID(), "Global", "10", PromotionScope.ALL, 0),
                campana(UUID.randomUUID(), "Categoría", "20", PromotionScope.CATEGORY, 0),
                campana(UUID.randomUUID(), "Producto", "28", PromotionScope.PRODUCT, 0));

        assertThat(d.promotionName()).isEqualTo("Producto");
        assertThat(d.finalAmount()).isEqualByComparingTo("102.00");
    }

    @Test
    @DisplayName("el suelo recorta: una campaña de más puntos que el margen se queda en el precio base")
    void sueloRecorta() {
        Discounted d = aplicar(campana(UUID.randomUUID(), "Loca", "60", PromotionScope.ALL, 0),
                campana(UUID.randomUUID(), "Normal", "20", PromotionScope.PRODUCT, 0));

        assertThat(d.promotionName()).isEqualTo("Loca");
        assertThat(d.finalAmount()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("en un empate de descuento manda la prioridad")
    void empateLoDecideLaPrioridad() {
        Discounted d = aplicar(campana(UUID.randomUUID(), "Baja", "20", PromotionScope.ALL, 1),
                campana(UUID.randomUUID(), "Alta", "20", PromotionScope.CATEGORY, 5));

        assertThat(d.promotionName()).isEqualTo("Alta");
    }

    @Test
    @DisplayName("en un empate total gana la de menor id, venga la lista en el orden que venga")
    void empateTotalEsDeterminista() {
        UUID menor = new UUID(0, 1);
        UUID mayor = new UUID(0, 2);
        PromotionEntity a = campana(menor, "Menor", "20", PromotionScope.ALL, 3);
        PromotionEntity b = campana(mayor, "Mayor", "20", PromotionScope.CATEGORY, 3);

        assertThat(aplicar(a, b).promotionName()).isEqualTo("Menor");
        assertThat(aplicar(b, a).promotionName()).isEqualTo("Menor");
    }

    /** El precalentado preguntaba por cada producto: 1.041 millones de lecturas de una tabla vacía en PRE. */
    @Test
    @DisplayName("una tanda de precios sin petición consulta las rebajas una vez, y la siguiente vuelve a preguntar")
    void unaTandaConsultaLasRebajasUnaVez() {
        PromotionEntity global = campana(UUID.randomUUID(), "Global", "10", PromotionScope.ALL, 0);
        when(promotionRepository.findLive(any())).thenReturn(List.of(global));

        List<Discounted> tanda = PromotionService
                .enUnaTanda(() -> List.of(servicio.applyAutomatic(producto, PRECIO, SUELO),
                        servicio.applyAutomatic(producto, PRECIO, SUELO)));
        assertThat(tanda).allSatisfy(d -> assertThat(d.finalAmount()).isEqualByComparingTo("120.00"));
        verify(promotionRepository, times(1)).findLive(any());

        PromotionService.enUnaTanda(() -> servicio.applyAutomatic(producto, PRECIO, SUELO));
        servicio.applyAutomatic(producto, PRECIO, SUELO);
        verify(promotionRepository, times(3)).findLive(any());
    }
}
