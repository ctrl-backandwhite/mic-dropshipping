package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.mapper.ProductListFilters;
import com.nx036.dropshipping.catalog.application.service.ProductWeight;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.orders.application.service.CartSuggestionService.Line;
import com.nx036.dropshipping.orders.application.service.CartSuggestionService.ShippingEffect;
import com.nx036.dropshipping.orders.application.service.CartSuggestionService.Suggestion;
import com.nx036.dropshipping.orders.application.service.CartSuggestionService.Suggestions;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import com.nx036.dropshipping.shipping.application.service.CarrierEligibilityService;
import com.nx036.dropshipping.shipping.application.service.CarrierRateService;
import com.nx036.dropshipping.shipping.application.service.FulfillmentRouter;
import com.nx036.dropshipping.shipping.application.service.ParcelAggregator;
import com.nx036.dropshipping.shipping.application.service.ShippingQuoteService;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
import com.nx036.dropshipping.storefront.application.service.CatalogDutyBadgeService;
import com.nx036.dropshipping.storefront.application.service.CatalogDutyBadgeService.DeclaredLine;
import com.nx036.dropshipping.storefront.application.service.CatalogDutyBadgeService.DutyBadge;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El motor que decide qué merece la pena añadir. Se prueba con cifras porque son cifras lo que se le promete a quien
 * está a punto de pagar: el pago simulado cobra 3,00 por bulto y un céntimo por gramo, menos la bolsa de cada producto.
 */
class CartSuggestionServiceTest {

    private static final int REGISTRATION = 300;
    private static final int CAP = 2000;

    private CatalogDutyBadgeService dutyBadges;
    private CatalogStorefrontReadService storefrontRead;
    private CustomsValuationService customsValuation;
    private ShippingQuoteService shippingQuotes;
    private CheckoutPreviewService checkoutPreview;
    private CarrierRateService rates;
    private CarrierEligibilityService eligibility;
    private FulfillmentRouter router;
    private ProductRepository productRepository;
    private PlatformTransactionManager transactions;
    private final SimpleTransactionStatus status = new SimpleTransactionStatus();
    private CartSuggestionService service;

    private final UUID inCart = UUID.randomUUID();
    private final UUID group = UUID.randomUUID();

    /** El catálogo de la prueba, en el orden en que lo devolvería la base (más vendidos primero). */
    private final Map<UUID, ProductEntity> catalog = new LinkedHashMap<>();
    private final Map<UUID, Integer> bags = new HashMap<>();
    private final Map<UUID, Integer> prices = new HashMap<>();
    private final Map<UUID, Integer> netDuty = new HashMap<>();
    private final Set<UUID> sameCustomsLine = new HashSet<>();
    private final Set<UUID> thePaymentRejectsIt = new HashSet<>();

    @BeforeEach
    void setUp() {
        PricingCountryHolder.set("ES");
        dutyBadges = Mockito.mock(CatalogDutyBadgeService.class);
        storefrontRead = Mockito.mock(CatalogStorefrontReadService.class);
        customsValuation = Mockito.mock(CustomsValuationService.class);
        shippingQuotes = Mockito.mock(ShippingQuoteService.class);
        checkoutPreview = Mockito.mock(CheckoutPreviewService.class);
        rates = Mockito.mock(CarrierRateService.class);
        eligibility = Mockito.mock(CarrierEligibilityService.class);
        router = Mockito.mock(FulfillmentRouter.class);
        productRepository = Mockito.mock(ProductRepository.class);
        CurrencyRateService currencyService = Mockito.mock(CurrencyRateService.class);
        transactions = Mockito.mock(PlatformTransactionManager.class);
        Mockito.when(transactions.getTransaction(Mockito.any())).thenReturn(status);
        service = new CartSuggestionService(dutyBadges, storefrontRead, customsValuation, shippingQuotes,
                currencyService, checkoutPreview, rates, eligibility, router, productRepository, transactions);

        Mockito.when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(i -> i.getArgument(0));
        Mockito.when(currencyService.formatDisplay(Mockito.any(), Mockito.any()))
                .thenAnswer(i -> i.getArgument(0).toString() + " €");
        Mockito.when(customsValuation.perArticleFeeUsdCents(Mockito.any())).thenReturn(330);
        Mockito.when(customsValuation.deMinimisUsdCentsFor(Mockito.any())).thenReturn(15_000);
        Mockito.when(eligibility.acceptsChannel(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean()))
                .thenReturn(true);
        Mockito.when(shippingQuotes.caps(Mockito.any())).thenReturn(new ParcelAggregator.Limits(CAP, 0, 8000));
        Mockito.when(shippingQuotes.quote(Mockito.any(), Mockito.any())).thenAnswer(i -> {
            int grams = i.<List<ShippingQuoteService.Line>>getArgument(1).stream()
                    .mapToInt(l -> weight(l.productId(), l.variantId()) * l.quantity()).sum();
            return new ShippingQuote(true, "ES", REGISTRATION + grams, "YUNEXPRESS", "Ropa", 5, 9, "EU", List.of());
        });
        Mockito.when(router.billableWeight(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(i -> i.<ParcelSpec>getArgument(3).weightGrams());
        Mockito.when(checkoutPreview.compute(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(i -> charges(i.getArgument(2)));

        Mockito.when(dutyBadges.linesOf(Mockito.any())).thenReturn(List.of(new DeclaredLine(group, "CN")));
        Mockito.when(dutyBadges.badgesFor(Mockito.any(), Mockito.any(), Mockito.any())).thenAnswer(i -> {
            Map<UUID, DutyBadge> output = new HashMap<>();
            for (UUID id : i.<List<UUID>>getArgument(1)) {
                output.put(id, new DutyBadge(sameCustomsLine.contains(id) ? 0 : 330, "", group, false));
            }
            return output;
        });
        Mockito.when(storefrontRead.productListFull(Mockito.anyInt(), Mockito.anyInt(), Mockito.any(),
                Mockito.any(ProductListFilters.class), Mockito.any())).thenAnswer(i -> {
                    List<ProductSummaryView> views = catalog.keySet().stream().filter(sameCustomsLine::contains)
                            .map(this::view).toList();
                    return new PageResponse<>(views, 0, 12, views.size(), 1);
                });
        Mockito.when(storefrontRead.summaryFor(Mockito.any(), Mockito.any()))
                .thenAnswer(i -> view(i.<ProductEntity>getArgument(0).getId()));
        Mockito.when(productRepository.findAllById(Mockito.any())).thenAnswer(i -> {
            List<ProductEntity> output = new ArrayList<>();
            i.<Iterable<UUID>>getArgument(0).forEach(id -> output.add(catalog.get(id)));
            return output;
        });
        Mockito.when(productRepository.findFittingInPackage(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean(),
                Mockito.any(), Mockito.anyBoolean(), Mockito.any())).thenAnswer(i -> {
                    int grams = i.getArgument(1);
                    Collection<UUID> outside = i.getArgument(3);
                    return catalog.values().stream()
                            .filter(p -> p.getWeightGrams() <= grams && !outside.contains(p.getId())).toList();
                });
    }

    @AfterEach
    void clean() {
        PricingCountryHolder.clear();
    }

    private static List<ParcelSpec> parcels(int grams) {
        List<ParcelSpec> output = new ArrayList<>();
        for (int rest = grams; rest > 0; rest -= CAP) {
            output.add(ParcelSpec.ofWeight(Math.min(rest, CAP)));
        }
        return output;
    }

    private int weight(UUID id, UUID variant) {
        ProductEntity p = catalog.get(id);
        ProductVariantEntity v = p.getVariants().stream().filter(x -> x.getId().equals(variant)).findFirst()
                .orElse(null);
        return ProductWeight.unitGrams(p, v);
    }

    /** Los bultos que dice el pago cuando no salen solo del peso. */
    private List<ParcelSpec> bulkyParcels;

    /** El pago simulado: registro por bulto + 1 céntimo por gramo, menos las bolsas. */
    private CheckoutPreviewService.Preview charges(List<CheckoutPreviewService.Line> lines) {
        if (lines.stream().anyMatch(l -> thePaymentRejectsIt.contains(l.productId()))) {
            throw new IllegalStateException("el pago no admite este carrito");
        }
        int grams = lines.stream().mapToInt(l -> weight(l.productId(), l.variantId()) * l.quantity()).sum();
        int rate = REGISTRATION * parcels(grams).size() + grams;
        int bag = lines.stream().mapToInt(l -> bags.getOrDefault(l.productId(), 0) * l.quantity()).sum();
        int covered = Math.min(bag, rate);
        int duty = lines.stream().mapToInt(l -> netDuty.getOrDefault(l.productId(), 0)).sum();
        int subtotal = lines.stream().mapToInt(l -> prices.get(l.productId()) * l.quantity()).sum();
        CustomsValuationService.CustomsValuation customs = Mockito.mock(CustomsValuationService.CustomsValuation.class);
        CheckoutTotalsService.CheckoutTotals totals = new CheckoutTotalsService.CheckoutTotals(rate, duty,
                rate - covered + duty, 0, 0, customs, covered, 0);
        ShippingOption option = new ShippingOption("FZZXR", "Ropa", rate, 5, 9, "YUNEXPRESS");
        return new CheckoutPreviewService.Preview(
                new ShippingQuote(true, "ES", rate, "YUNEXPRESS", "Ropa", 5, 9, "EU", List.of(option)), subtotal, 0, 0,
                0, 0, null, null, null, null, null, totals, null, null, null, List.of(), option, bag, BigDecimal.ZERO,
                BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, bulkyParcels != null ? bulkyParcels : parcels(grams));
    }

    private UUID product(UUID id, int grams, int bag) {
        ProductEntity p = new ProductEntity();
        p.setId(id);
        p.setWeightGrams(grams);
        p.setMoq(1);
        p.setBatteryType("NONE");
        p.setHsCode("611595");
        p.setVariants(new ArrayList<>());
        catalog.put(id, p);
        bags.put(id, bag);
        prices.put(id, 1_000);
        return id;
    }

    private UUID product(int grams, int bag) {
        return product(UUID.randomUUID(), grams, bag);
    }

    private UUID variant(UUID product, int grams) {
        ProductVariantEntity v = new ProductVariantEntity();
        v.setId(UUID.randomUUID());
        v.setWeightGrams(grams);
        v.setActive(true);
        catalog.get(product).getVariants().add(v);
        return v.getId();
    }

    private ProductSummaryView view(UUID id) {
        return new ProductSummaryView(id, id.toString(), "Producto", "http://img", null, null, null, 0, 0, null, null,
                null, BigDecimal.valueOf(prices.get(id)).movePointLeft(2), null, null, null, null, null, false, null,
                null, null, null, null, null, false, false);
    }

    private Suggestions query() {
        return service.forTarget(List.of(new Line(inCart, null, 1)), "es");
    }

    private static List<UUID> ids(Suggestions s) {
        return s.items().stream().map(Suggestion::id).toList();
    }

    @Test
    @DisplayName("Con el carrito vacío no hay paquete ni sugerencias")
    void emptyCart() {
        assertTrue(service.forTarget(List.of(), "es").items().isEmpty());
        assertNull(service.forTarget(null, "es").packageBox());
    }

    @Test
    @DisplayName("Pagando el envío: 70 g cuestan 3,70 y añadir 30 g suma exactamente 0,30")
    void payingShipping() {
        product(inCart, 70, 0);
        UUID light = product(30, 0);

        Suggestions output = query();

        assertEquals(70, output.packageBox().weightGrams());
        assertEquals(1_930, output.packageBox().freeGrams());
        assertEquals(1, output.packageBox().parcels());
        assertFalse(output.packageBox().freeShipping());
        assertEquals("3.70 €", output.packageBox().shippingFormatted());
        // En España cada gramo cuenta: prometer «sin pagar más» sería falso.
        assertNull(output.packageBox().gramsWithoutPayingMore());
        Suggestion s = output.items().getFirst();
        assertEquals(light, s.id());
        assertEquals(30, s.weightGrams());
        assertEquals(ShippingEffect.SUBE, s.effect());
        assertEquals("0.30 €", s.differenceFormatted());
        // Por separado pagaría otra vez el cargo fijo.
        assertEquals("3.30 €", s.shippingAloneFormatted());
    }

    @Test
    @DisplayName("Si enviarlo suelto no es más caro, no se dice «en vez de»")
    void doesNotCompareWhenTogetherIsNotCheaper() {
        product(inCart, 70, 0);
        product(30, 0);
        // El paquete lleva pilas y va por la línea cara; suelto iría por la general y costaría 0,20.
        Mockito.doReturn(new ShippingQuote(true, "ES", 20, "YUNEXPRESS", "Ropa", 5, 9, "EU", List.of()))
                .when(shippingQuotes).quote(Mockito.any(), Mockito.any());

        Suggestion s = query().items().getFirst();

        assertEquals("0.30 €", s.shippingExtraFormatted());
        assertNull(s.shippingAloneFormatted());
    }

    @Test
    @DisplayName("Con el envío cubierto, lo sugerido sigue gratis y no enseña ningún importe")
    void coveredShipping() {
        product(inCart, 70, 400);
        product(30, 330);

        Suggestions output = query();

        assertTrue(output.packageBox().freeShipping());
        assertEquals("0.00 €", output.packageBox().shippingFormatted());
        assertEquals(ShippingEffect.SIGUE_GRATIS, output.items().getFirst().effect());
        assertNull(output.items().getFirst().differenceFormatted());
    }

    @Test
    @DisplayName("Con el envío gratis, lo que lo quitaría no se sugiere")
    void doesNotRemoveFreeShipping() {
        product(inCart, 70, 400);
        // Pesa 900 g y no trae bolsa: el pedido pasaría a pagar envío.
        product(900, 0);

        assertTrue(query().items().isEmpty());
    }

    @Test
    @DisplayName("Un producto con su propia bolsa puede bajar el envío, o dejarlo gratis")
    void dropsOrBecomesFree() {
        product(inCart, 70, 0);
        UUID unsubscribed = product(30, 100);
        UUID free = product(40, 900);

        Suggestions output = query();

        assertEquals(List.of(free, unsubscribed), ids(output));
        assertEquals(ShippingEffect.QUEDA_GRATIS, output.items().get(0).effect());
        assertEquals(ShippingEffect.BAJA, output.items().get(1).effect());
        assertEquals("0.70 €", output.items().get(1).differenceFormatted());
    }

    @Test
    @DisplayName("Donde hay escalones dice cuánto cabe sin pagar más y busca primero lo que cabe ahí")
    void destinationWithSteps() {
        product(inCart, 170, 0);
        UUID heavy = product(500, 0);
        UUID fits = product(25, 0);
        Mockito.when(rates.gramsAtSamePrice("YUNEXPRESS", "FZZXR", "ES", 170)).thenReturn(30);

        Suggestions output = query();

        assertEquals(30, output.packageBox().gramsWithoutPayingMore());
        assertEquals(List.of(fits, heavy), ids(output));
    }

    @Test
    @DisplayName("Un escalón de diez gramos no se anuncia: no hay nada que quepa ahí")
    void uselessStep() {
        product(inCart, 105, 0);
        Mockito.when(rates.gramsAtSamePrice(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt()))
                .thenReturn(5);

        assertNull(query().packageBox().gramsWithoutPayingMore());
    }

    @Test
    @DisplayName("Cuenta la variante MÁS pesada: una talla grande no puede abrir otro paquete")
    void theHeaviestVariantRules() {
        product(inCart, 1_800, 0);
        UUID coat = product(150, 0);
        variant(coat, 150);
        variant(coat, 350);
        UUID sock = product(100, 0);
        variant(sock, 90);
        variant(sock, 100);

        Suggestions output = query();

        assertEquals(200, output.packageBox().freeGrams());
        assertEquals(List.of(sock), ids(output));
        assertTrue(output.items().getFirst().withVariants());
        assertEquals(100, output.items().getFirst().weightGrams());
    }

    @Test
    @DisplayName("Más de un bulto: dice cuántos y el hueco del que tiene más sitio")
    void severalParcels() {
        product(inCart, 1_500, 0);

        Suggestions output = service.forTarget(List.of(new Line(inCart, null, 2)), "es");

        assertEquals(2, output.packageBox().parcels());
        assertEquals(3_000, output.packageBox().weightGrams());
        assertEquals(1_000, output.packageBox().freeGrams());
    }

    @Test
    @DisplayName("El hueco cuenta el volumen: un bulto grande y ligero no está medio vacío")
    void volumeTakesUpSpace() {
        product(inCart, 500, 0);
        bulkyParcels = List.of(new ParcelSpec(500, 280, 200, 200, false));

        // 280 x 200 x 200 / 8000 = 1.400 g ocupados, aunque pese 500.
        assertEquals(600, query().packageBox().freeGrams());
        assertEquals(500, query().packageBox().weightGrams());
    }

    /** Una chaqueta de 300 g en un paquete ya abultado abre otro: seis así seguidas dejaban la cesta sin sugerencias. */
    @Test
    @DisplayName("Lo que no cabe por volumen no gasta comprobaciones: se llega a lo que sí cabe")
    void bulkyItemsDoNotWasteChecks() {
        product(inCart, 500, 0);
        bulkyParcels = List.of(new ParcelSpec(500, 280, 200, 200, false));
        for (int i = 0; i < 8; i++) {
            ProductEntity bulksUp = catalog.get(product(300 - i, 0));
            bulksUp.setLengthMm(300);
            bulksUp.setWidthMm(250);
            bulksUp.setHeightMm(100);
        }
        ProductEntity thin = catalog.get(product(20, 0));
        thin.setLengthMm(200);
        thin.setWidthMm(150);
        thin.setHeightMm(20);

        assertEquals(List.of(thin.getId()), ids(query()));
        Mockito.verify(checkoutPreview, Mockito.times(2)).compute(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
    }

    @Test
    @DisplayName("Lo que no suma arancel va delante, y se dice lo que suma el que sí")
    void itemsAddingNoDutyFirst() {
        product(inCart, 70, 0);
        UUID otherHsCode = product(20, 0);
        netDuty.put(otherHsCode, 500);
        UUID same = product(60, 0);
        sameCustomsLine.add(same);

        Suggestions output = query();

        assertEquals(List.of(same, otherHsCode), ids(output));
        assertEquals(CartSuggestionService.BY_DUTY, output.items().get(0).reason());
        assertEquals("0.00 €", output.items().get(0).dutyExtraFormatted());
        assertNull(output.items().get(0).extraDutyFormatted());
        assertEquals(CartSuggestionService.BY_SHIPPING, output.items().get(1).reason());
        assertEquals("5.00 €", output.items().get(1).extraDutyFormatted());
    }

    @Test
    @DisplayName("Sin arancel por partida o sin grupo aprobado, también dice el peso y sugiere")
    void outsideTheUnion() {
        product(inCart, 70, 0);
        product(30, 0);
        Mockito.when(customsValuation.perArticleFeeUsdCents(Mockito.any())).thenReturn(0);

        Suggestions output = query();

        assertEquals(1, output.items().size());
        assertNotNull(output.packageBox());
        // El dato del globo del asistente habla de aduana: ahí no se rellena.
        assertNull(output.freeGrams());
        assertNull(output.extraParcelFormatted());
    }

    @Test
    @DisplayName("No propone batería, ni pedido mínimo, ni lo que no admite la línea del carrito")
    void doesNotSuggestWhatChangesShipping() {
        product(inCart, 70, 0);
        catalog.get(product(20, 0)).setBatteryType("BUILT_IN");
        catalog.get(product(21, 0)).setMoq(3);
        ProductEntity mug = catalog.get(product(22, 0));
        Mockito.when(eligibility.acceptsChannel(Mockito.any(), Mockito.any(), Mockito.eq(List.of(mug)),
                Mockito.anyBoolean())).thenReturn(false);

        assertTrue(query().items().isEmpty());
    }

    @Test
    @DisplayName("Nunca sugiere algo que acerque el pedido a los 150 EUR, contando lo que se paga de verdad")
    void neverCrossesTheThreshold() {
        product(inCart, 70, 0);
        prices.put(inCart, 14_000);
        UUID fits = product(30, 0);
        prices.put(fits, 400);
        UUID crosses = product(30, 0);
        prices.put(crosses, 1_000);

        assertEquals(List.of(fits), ids(query()));
    }

    @Test
    @DisplayName("Si el pago rechaza a un candidato, cae ese y no los demás")
    void aRejectedCandidateDoesNotBreakTheRest() {
        product(inCart, 70, 0);
        thePaymentRejectsIt.add(product(20, 0));
        UUID goodCode = product(30, 0);

        assertEquals(List.of(goodCode), ids(query()));
    }

    @Test
    @DisplayName("Si el carrito no se puede cotizar no se enseña nada: sin cuenta no hay promesa")
    void cartWithoutQuote() {
        product(inCart, 70, 0);
        thePaymentRejectsIt.add(inCart);

        Suggestions output = query();

        assertNull(output.packageBox());
        assertTrue(output.items().isEmpty());
    }

    @Test
    @DisplayName("Para en cuanto tiene tres que no suman arancel: cada comprobación hace esperar a quien compra")
    void stopsAtThreeGoodOnes() {
        product(inCart, 70, 0);
        for (int i = 0; i < 20; i++) {
            product(10 + i, 0);
        }

        assertEquals(3, query().items().size());
        // El carrito y los tres elegidos.
        Mockito.verify(checkoutPreview, Mockito.times(4)).compute(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
    }

    /** En PRO, con el cambio del 24-dic, 5 EUR de arancel y 5 de subvención no casaban por un céntimo. */
    @Test
    @DisplayName("Un céntimo de redondeo no es arancel: ni se anuncia ni hace seguir buscando")
    void oneCentIsNotDuty() {
        product(inCart, 70, 0);
        for (int i = 0; i < 6; i++) {
            netDuty.put(product(10 + i, 0), 1);
        }

        Suggestions output = query();

        assertEquals(3, output.items().size());
        output.items().forEach(s -> assertNull(s.extraDutyFormatted()));
        Mockito.verify(checkoutPreview, Mockito.times(4)).compute(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
    }

    @Test
    @DisplayName("Si todos suman arancel busca algo mejor, pero nunca con más de seis comprobaciones")
    void neverMoreThanSix() {
        product(inCart, 70, 0);
        for (int i = 0; i < 20; i++) {
            netDuty.put(product(10 + i, 0), 500);
        }

        assertEquals(3, query().items().size());
        Mockito.verify(checkoutPreview, Mockito.times(7)).compute(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
    }

    @Test
    @DisplayName("Donde se cobra arancel por partida pide antes lo que lo lleva cubierto; donde no, los más vendidos")
    void itemsWithCoveredDutyFirst() {
        product(inCart, 70, 0);

        query();
        Mockito.when(customsValuation.perArticleFeeUsdCents(Mockito.any())).thenReturn(0);
        query();

        InOrder order = Mockito.inOrder(productRepository);
        order.verify(productRepository).findFittingInPackage(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean(),
                Mockito.any(), Mockito.eq(true), Mockito.any());
        order.verify(productRepository).findFittingInPackage(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean(),
                Mockito.any(), Mockito.eq(false), Mockito.any());
    }

    @Test
    @DisplayName("Solo lee: la transacción se deshace siempre, y así un candidato rechazado no la hace fallar al cerrar")
    void neverConfirms() {
        product(inCart, 70, 0);

        query();

        assertTrue(status.isRollbackOnly());
    }

    @Test
    @DisplayName("Lo que ya está en el carrito no se sugiere, ni por aduana ni por peso")
    void doesNotRepeatWhatIsAlreadyInCart() {
        product(inCart, 70, 0);
        sameCustomsLine.add(inCart);

        assertTrue(query().items().isEmpty());
    }
}
