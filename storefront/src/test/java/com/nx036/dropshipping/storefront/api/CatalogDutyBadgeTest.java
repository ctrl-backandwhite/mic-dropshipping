package com.nx036.dropshipping.storefront.api;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.DeclarationLine;
import com.nx036.dropshipping.customs.application.service.DutyParcel;
import com.nx036.dropshipping.customs.application.service.SaleTaxService;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.CustomsDeclarationGroupEntity;
import com.nx036.dropshipping.customs.infrastructure.persistence.repository.CustomsDeclarationGroupRepository;
import com.nx036.dropshipping.pricing.application.service.ProductSubsidyService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.storefront.application.service.CatalogDutyBadgeService;
import com.nx036.dropshipping.storefront.application.service.CatalogDutyBadgeService.DutyBadge;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * El distintivo de arancel del catálogo: «✓ sin arancel adicional» o «+3,00 €».
 *
 * <p>Es una <b>promesa de precio</b> hecha antes del checkout, así que tiene que calcularse con el mismo
 * repartidor de bultos y el mismo contador de líneas que después cobran. El derecho se cobra por línea de
 * declaración <b>y por bulto</b>: comparar grupos en el navegador daría un ✓ falso en cuanto el carrito
 * se parta en dos, y esos 3 EUR los pondría el comercio al despachar.
 */
class CatalogDutyBadgeTest {

    private static final UUID IN_CART = UUID.randomUUID();
    private static final UUID SAME_GROUP = UUID.randomUUID();
    private static final UUID OTHER_HS_CODE = UUID.randomUUID();
    private static final UUID GROUP = UUID.randomUUID();

    private final ProductRepository productRepository = mock(ProductRepository.class);
    private final CustomsDeclarationGroupRepository groupRepository = mock(CustomsDeclarationGroupRepository.class);
    private final CustomsValuationService customsValuation = mock(CustomsValuationService.class);
    private final CustomsDeclarationGroupService declarationGroups = mock(CustomsDeclarationGroupService.class);
    private final CurrencyRateService currencyService = mock(CurrencyRateService.class);

    private CustomsDutyLinesService dutyLines;
    private CatalogDutyBadgeService service;

    private final SaleTaxService saleTaxes = org.mockito.Mockito.mock(SaleTaxService.class);

    @BeforeEach
    void setUp() {
        dutyLines = new CustomsDutyLinesService(null);
        // Sin límites: todo el carrito viaja en un bulto, salvo donde una prueba diga lo contrario.
        ReflectionTestUtils.setField(dutyLines, "maxParcelWeightGrams", 0);
        ReflectionTestUtils.setField(dutyLines, "maxParcelValueCents", 0);
        ReflectionTestUtils.setField(dutyLines, "maxParcelUnits", 0);
        // El cambio a dólares se deja uno a uno: estas pruebas hablan de la REGLA, no del tipo del día.
        lenient().when(currencyService.toUsd(any(BigDecimal.class), anyString()))
                .thenAnswer(i -> i.getArgument(0, BigDecimal.class));
        service = new CatalogDutyBadgeService(productRepository, groupRepository, dutyLines, customsValuation,
                declarationGroups, currencyService, new ProductSubsidyService(currencyService, customsValuation),
                saleTaxes);
        lenient().when(saleTaxes.forBuyer(any())).thenReturn(SaleTax.NONE);

        lenient().when(customsValuation.perArticleFeeUsdCents("ES")).thenReturn(300);
        // El derecho real lo cuenta el mismo servicio que cobra: aquí se emula su regla —3 USD por línea
        // y por bulto— para no depender de la tabla de países.
        lenient().when(customsValuation.perLineDutyUsdCents(anyString(), anyList())).thenAnswer(inv -> {
            List<DutyParcel> parcels = inv.getArgument(1);
            return parcels.stream().mapToInt(DutyParcel::tariffLines).sum() * 300;
        });
        lenient().when(currencyService.usdToDisplay(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(currencyService.formatDisplay(any(), anyString()))
                .thenAnswer(inv -> ((BigDecimal) inv.getArgument(0)).toPlainString() + " €");
        lenient().when(declarationGroups.describeFor(any(), anyString()))
                .thenAnswer(inv -> descriptionOf(inv.getArgument(0)));
    }

    @Test
    void aProductOfTheSameGroupAddsNoDuty() {
        // Los dos viajan con la MISMA descripción —la del grupo aprobado—, así que la aduana los cuenta
        // como una sola línea: añadirlo al carrito no cuesta un derecho más.
        catalogWith(product(IN_CART, "620443", "Women's dresses"), product(SAME_GROUP, "620443", "Women's dresses"));

        Map<UUID, DutyBadge> badges = service.badgesFor(List.of(IN_CART), List.of(SAME_GROUP), "ES");

        assertThat(badges.get(SAME_GROUP).extraDutyCents()).isZero();
    }

    @Test
    void aProductOfAnotherHsCodeOpensANewLine() {
        catalogWith(product(IN_CART, "620443", "Women's dresses"), product(OTHER_HS_CODE, "610990", "T-shirts"));

        Map<UUID, DutyBadge> badges = service.badgesFor(List.of(IN_CART), List.of(OTHER_HS_CODE), "ES");

        assertThat(badges.get(OTHER_HS_CODE).extraDutyCents()).isEqualTo(300);
        assertThat(badges.get(OTHER_HS_CODE).extraDutyFormatted()).isEqualTo("3.00 €");
    }

    @Test
    void ifTheCountryDoesNotChargePerItemTheBadgeDISAPPEARS() {
        // Cuando el régimen de 3 EUR termine (1-jul-2028) se pondrá el importe a cero en los 27 países. El
        // distintivo NO lleva interruptor propio: se deriva del importe, para que no haya una segunda
        // fuente de verdad que alguien olvide mover.
        when(customsValuation.perArticleFeeUsdCents("ES")).thenReturn(0);

        assertThat(service.badgesFor(List.of(IN_CART), List.of(SAME_GROUP), "ES")).isEmpty();
    }

    @Test
    void withAnEmptyCartThereIsNoAmountToPromise() {
        // Sin referencia el mensaje no significa nada. El grupo sí se devuelve: el filtro «ver los que no
        // suman arancel» funciona desde la ficha aunque no haya carrito.
        catalogWith(product(SAME_GROUP, "620443", "Women's dresses"));
        approvedGroup();

        Map<UUID, DutyBadge> badges = service.badgesFor(List.of(), List.of(SAME_GROUP), "ES");

        assertThat(badges.get(SAME_GROUP).extraDutyCents()).isNull();
        assertThat(badges.get(SAME_GROUP).dutyGroupId()).isEqualTo(GROUP);
    }

    @Test
    void aCartSplitInTwoParcelsDoesNOTMarkTheSameGroupAsFree() {
        // El derecho se cobra por línea Y POR BULTO: dos productos del mismo grupo en bultos distintos
        // pagan 3 EUR cada uno. Comparar grupos sin repartir en bultos daría una promesa falsa y esos
        // 3 EUR los pondría el comercio al despachar.
        ReflectionTestUtils.setField(dutyLines, "maxParcelWeightGrams", 600);
        catalogWith(product(IN_CART, "620443", "Women's dresses"), product(SAME_GROUP, "620443", "Women's dresses"));

        Map<UUID, DutyBadge> badges = service.badgesFor(List.of(IN_CART), List.of(SAME_GROUP), "ES");

        assertThat(badges.get(SAME_GROUP).extraDutyCents()).isEqualTo(300);
    }

    @Test
    void theFilterIsOfferedOnlyForAnAlreadyAPPROVEDGroup() {
        // Un grupo sin aprobar no agrupa nada: ofrecer «ver los que no suman arancel» sería una promesa
        // que la aduana no va a cumplir.
        catalogWith(product(SAME_GROUP, "620443", "Women's dresses"));
        when(groupRepository.findAllByOrderByProductCountDesc())
                .thenReturn(List.of(CustomsDeclarationGroupEntity.builder().id(GROUP).hs6("620443")
                        .material("POLYESTER").usageCode("DRESS").ename("Women's dresses").approvedAt(null).build()));

        Map<UUID, DutyBadge> badges = service.badgesFor(List.of(), List.of(SAME_GROUP), "ES");

        assertThat(badges.get(SAME_GROUP).dutyGroupId()).isNull();
    }

    /**
     * Quién paga el derecho: el distintivo que la tarjeta enseña junto a la valoración.
     *
     * <p>Es una propiedad del PRODUCTO y no una comparación con el carrito, así que se sabe también con el
     * carrito vacío —al revés que el «sin arancel adicional» de arriba—. Se mide contra el derecho de UNA
     * línea porque el distintivo viaja en la tarjeta, donde todavía no hay pedido.
     */
    @Test
    void anAllowanceCoveringTheDutyIsAdvertised() {
        ProductEntity p = product(SAME_GROUP, "620443", "Dress");
        p.setCurrency("CNY");
        p.setDutyUserEur(new BigDecimal("3.00"));
        catalogWith(p);

        assertThat(service.badgesFor(List.of(), List.of(p.getId()), "ES").get(p.getId()).dutyCovered()).isTrue();
    }

    @Test
    void aShortAllowanceIsNotAdvertised() {
        ProductEntity p = product(SAME_GROUP, "620443", "Dress");
        p.setCurrency("CNY");
        p.setDutyUserEur(new BigDecimal("1.00"));
        catalogWith(p);

        assertThat(service.badgesFor(List.of(), List.of(p.getId()), "ES").get(p.getId()).dutyCovered()).isFalse();
    }

    @Test
    void withoutAllowanceThereIsNoPromise() {
        ProductEntity p = product(SAME_GROUP, "620443", "Dress");
        catalogWith(p);

        assertThat(service.badgesFor(List.of(), List.of(p.getId()), "ES").get(p.getId()).dutyCovered()).isFalse();
    }

    /**
     * Los 3 EUR son del régimen de la Unión: hoy solo los cobran los 27 de la UE. Prometer «aranceles
     * pagados» a quien compra desde un país que no los cobra es anunciar una ventaja que no existe.
     */
    @Test
    void outsideTheUnionNothingIsPromised() {
        ProductEntity p = product(SAME_GROUP, "620443", "Dress");
        p.setCurrency("CNY");
        p.setDutyUserEur(new BigDecimal("50.00"));
        catalogWith(p);
        when(customsValuation.perArticleFeeUsdCents("US")).thenReturn(0);

        assertThat(service.badgesFor(List.of(), List.of(p.getId()), "US")).isEmpty();
    }

    private void catalogWith(ProductEntity... products) {
        List<ProductEntity> allOnes = List.of(products);
        lenient().when(productRepository.findAllById(anyList())).thenAnswer(inv -> {
            List<UUID> ids = inv.getArgument(0);
            return allOnes.stream().filter(p -> ids.contains(p.getId())).toList();
        });
        lenient().when(groupRepository.findAllByOrderByProductCountDesc()).thenReturn(List.of());
    }

    private void approvedGroup() {
        when(groupRepository.findAllByOrderByProductCountDesc()).thenReturn(
                List.of(CustomsDeclarationGroupEntity.builder().id(GROUP).hs6("620443").material("POLYESTER")
                        .usageCode("DRESS").ename("Women's dresses").approvedAt(Instant.now()).build()));
    }

    private static ProductEntity product(UUID id, String hs, String description) {
        ProductEntity p = new ProductEntity();
        p.setId(id);
        p.setHsCode(hs);
        p.setCountryOfOrigin("CN");
        p.setCustomsMaterial("Polyester");
        p.setCustomsUsage("Dress");
        p.setPackageWeightGrams(500);
        ProductTranslationEntity en = new ProductTranslationEntity();
        en.setLanguage("en");
        en.setTitle(description);
        p.setTranslations(List.of(en));
        return p;
    }

    private static String descriptionOf(Object product) {
        return Optional.ofNullable(DeclarationLine.descriptionOf((ProductEntity) product)).orElse("");
    }
}
