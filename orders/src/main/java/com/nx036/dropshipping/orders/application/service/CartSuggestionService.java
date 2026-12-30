package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.mapper.ProductListFilters;
import com.nx036.dropshipping.catalog.application.service.ProductWeight;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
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
import com.nx036.dropshipping.storefront.application.service.CatalogDutyBadgeService.DutyBadge;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Cuánto pesa el paquete del carrito y qué se le puede añadir, con lo que pasaría DE VERDAD con el envío.
 *
 * <p>
 * No hay modelo de lenguaje aquí, y es deliberado: esto es aritmética sobre datos propios, así que la respuesta es
 * exacta, repetible y gratis de calcular. Una sugerencia sobre dinero que un modelo pudiera inventarse no vale nada:
 * quien está a punto de pagar comprueba la cifra.
 *
 * <p>
 * <b>Ninguna cifra se calcula aquí.</b> Cada sugerencia se comprueba volviendo a pasar el carrito, con ella dentro, por
 * {@link CheckoutPreviewService}, que es el cálculo del pago. Una segunda cuenta prometería importes que luego no
 * coinciden: el producto trae su propia bolsa de envío, puede cambiar la línea o abrir otro bulto.
 *
 * <p>
 * En la Unión, además, el derecho se cobra <b>por línea de declaración</b>: dos artículos de la misma terna —partida,
 * material y uso— viajan en una sola línea y el segundo entra sin sumar arancel. Esos van primero.
 */
@Slf4j
@Service
public class CartSuggestionService {

    /**
     * Lo que se le devuelve al escaparate.
     *
     * @param gramosLibres       lo que todavía cabe sin abrir otro bulto; nulo donde no hay arancel por partida (es el
     *                           dato del globo del asistente, que habla de aduana). El general va en {@code paquete}
     * @param otroBultoFormatted lo que costaría de aduana abrir ese segundo bulto
     * @param paquete            cómo va el paquete; nulo si no se puede cotizar
     */
    public record Suggestions(List<Suggestion> items, Integer freeGrams, String extraParcelFormatted,
            PackageBox packageBox) {

        static final Suggestions NONE = new Suggestions(List.of(), null, null, null);
    }

    /**
     * El paquete tal y como va ahora.
     *
     * @param pesoGramos          lo que pesan los artículos de todos los bultos
     * @param gramosLibres        lo que cabe en el bulto con más sitio
     * @param capacidadGramos     lo que admite un bulto
     * @param freeShipping         la bolsa de los productos cubre el envío entero
     * @param shippingFormatted      lo que se paga de envío, ya descontada la bolsa
     * @param gramosSinPagarMas   lo que cabe por el MISMO precio; nulo donde cada gramo cuenta o el envío ya es gratis
     */
    public record PackageBox(int weightGrams, int parcels, int freeGrams, int capacityGrams, boolean freeShipping,
            String shippingFormatted, Integer gramsWithoutPayingMore) {
    }

    /** Qué pasa con lo que se paga de envío al añadir el producto. */
    public enum ShippingEffect {
        SIGUE_GRATIS,
        QUEDA_GRATIS,
        IGUAL,
        SUBE,
        BAJA
    }

    /** Una línea del carrito de quien pregunta. */
    public record Line(UUID productId, UUID variantId, int quantity) {
    }

    /**
     * Un producto que conviene añadir, con el efecto YA calculado y formateado.
     *
     * @param dutyExtraFormatted     cero cuando comparte línea de aduana con el carrito; nulo si no
     * @param shippingExtraFormatted lo que sube la TARIFA del transportista, sin contar la bolsa
     * @param shippingAloneFormatted lo que costaría enviarlo suelto; nulo si no es más caro que juntarlo
     * @param pesoGramos             lo que pesa su variante más pesada
     * @param conVariantes           hay que elegir talla o color antes de añadirlo
     * @param efecto                 qué pasa con lo que PAGA quien compra
     * @param diferenciaFormatted    cuánto sube o baja ese pago; nulo si no cambia
     * @param arancelExtraFormatted  lo que sube el arancel que PAGA quien compra; nulo si no sube
     */
    public record Suggestion(UUID id, String slug, String title, String image, String dutyExtraFormatted,
            String shippingExtraFormatted, String shippingAloneFormatted, String reason, int weightGrams,
            boolean withVariants, ShippingEffect effect, String differenceFormatted, String extraDutyFormatted) {
    }

    /** Por qué merece la pena añadirlo. Decide QUÉ promete el globo del asistente. */
    public static final String BY_DUTY = "DUTY";
    public static final String BY_SHIPPING = "SHIPPING";

    /**
     * Margen que se deja bajo el umbral de minimis. Sugerir algo que lo cruce sería el peor consejo
     * posible: por encima de ese valor el pedido deja de pagar la tasa fija por línea y pasa a
     * arancel completo sobre todo lo que lleva. Un euro de más ahí cuesta muchísimo más de un euro.
     */
    private static final int DE_MINIMIS_CUSHION_CENTS = 500;
    /**
     * Lo que puede bailar el arancel sin que nadie lo cobre: el pago convierte la subvención producto a producto y el
     * arancel de una vez, y según el cambio del día no casan por un céntimo. Anunciarlo como «+0,01 € de arancel» asusta.
     */
    private static final int DUTY_ROUNDING_CENTS = 1;

    /** Tres. Más no caben en un globo ni se leen antes de seguir comprando. */
    private static final int MAX_SUGGESTIONS = 3;
    /** Cada comprobación es un cálculo entero del pago: seis como mucho por petición. */
    private static final int MAX_CHECKED = 6;
    /** De cada fuente se piden más de los que se comprueban: algunos caen por peso, línea o variante. */
    private static final int CANDIDATES = 12;
    private static final int CANDIDATES_BY_WEIGHT = 60;
    /** Un escalón de menos de esto no da para añadir nada y solo sería ruido. */
    private static final int MIN_USEFUL_STEP = 20;

    private final CatalogDutyBadgeService dutyBadges;
    private final CatalogStorefrontReadService storefrontRead;
    private final CustomsValuationService customsValuation;
    private final ShippingQuoteService shippingQuotes;
    private final CurrencyRateService currencyService;
    private final CheckoutPreviewService checkoutPreview;
    private final CarrierRateService rates;
    private final CarrierEligibilityService eligibility;
    private final FulfillmentRouter router;
    private final ProductRepository productRepository;
    /**
     * Una sola lectura para toda la petición, que SIEMPRE se deshace: así los productos se cargan una vez y no en cada
     * comprobación, y un candidato que el pago rechaza —lanza una excepción, y eso marca la transacción— no tumba a los
     * demás. No hay nada que confirmar: aquí no se escribe.
     */
    private final TransactionTemplate reading;

    public CartSuggestionService(CatalogDutyBadgeService dutyBadges, CatalogStorefrontReadService storefrontRead,
            CustomsValuationService customsValuation, ShippingQuoteService shippingQuotes,
            CurrencyRateService currencyService, CheckoutPreviewService checkoutPreview, CarrierRateService rates,
            CarrierEligibilityService eligibility, FulfillmentRouter router, ProductRepository productRepository,
            PlatformTransactionManager transactions) {
        this.dutyBadges = dutyBadges;
        this.storefrontRead = storefrontRead;
        this.customsValuation = customsValuation;
        this.shippingQuotes = shippingQuotes;
        this.currencyService = currencyService;
        this.checkoutPreview = checkoutPreview;
        this.rates = rates;
        this.eligibility = eligibility;
        this.router = router;
        this.productRepository = productRepository;
        this.reading = new TransactionTemplate(transactions);
        this.reading.setReadOnly(true);
    }

    /** El carrito pasado por el cálculo del pago. */
    private record Measure(CheckoutPreviewService.Preview preview, List<ParcelSpec> parcels) {

        CheckoutTotalsService.CheckoutTotals totals() {
            return preview.totals();
        }

        ShippingOption option() {
            return preview.shippingOption();
        }

        /** Lo que paga quien compra por la mercancía: es como se miden los 150 EUR (decisión del titular, 19-dic-2026). */
        int netValue() {
            return Math.max(0,
                    preview.subtotalUsdCents() - preview.discountUsdCents() - totals().purchaseDiscountCents());
        }
    }

    /** Un producto que podría caber, con la variante que MÁS pesa: ninguna talla puede romper lo prometido. */
    private record Candidate(ProductEntity product, UUID heaviestVariant, int grams, boolean withVariants) {
    }

    /** Un candidato ya comprobado contra el pago. */
    private record Checked(Candidate candidate, ProductSummaryView view, Measure withIt, int raisesDuty,
            int raisesShipping) {
    }

    public Suggestions forTarget(List<Line> cart, String lang) {
        if (cart == null || cart.isEmpty()) {
            return Suggestions.NONE;
        }
        try {
            return reading.execute(status -> {
                status.setRollbackOnly();
                return compute(cart, lang);
            });
        } catch (RuntimeException e) {
            // Callarse siempre es mejor que tumbar el carrito.
            log.warn("No se pudieron calcular las sugerencias del carrito: {}", e.getMessage());
            return Suggestions.NONE;
        }
    }

    private Suggestions compute(List<Line> cart, String lang) {
        String country = PricingCountryHolder.get();
        Measure base = measure(cart, country);
        if (base == null) {
            return Suggestions.NONE;
        }
        PackageBox packageBox = packageOf(base, country);
        int chargePerTariffLine = customsValuation.perArticleFeeUsdCents(country);
        Integer freeFromGlobal = chargePerTariffLine > 0 ? packageBox.freeGrams() : null;
        String extraParcel = chargePerTariffLine > 0 ? formatted(chargePerTariffLine, SaleTax.NONE) : null;

        List<UUID> inCart = cart.stream().map(Line::productId).filter(Objects::nonNull).distinct().toList();
        List<Checked> chosenOnes = best(candidates(inCart, base, packageBox, lang, chargePerTariffLine > 0), cart, base,
                country, lang);
        if (chosenOnes.isEmpty()) {
            return new Suggestions(List.of(), freeFromGlobal, extraParcel, packageBox);
        }
        Map<UUID, DutyBadge> badges = dutyBadges.badgesFor(inCart, chosenOnes.stream().map(c -> c.view().id()).toList(),
                country);
        return new Suggestions(
                chosenOnes.stream().map(c -> suggestion(c, base, country, badges.get(c.view().id()))).toList(),
                freeFromGlobal, extraParcel, packageBox);
    }

    /**
     * Comprueba los candidatos por orden y se queda con tres. Para en cuanto hay tres que no suman arancel: cada
     * comprobación es un cálculo entero del pago, y seguir solo haría esperar a quien compra.
     */
    private List<Checked> best(List<Candidate> candidates, List<Line> cart, Measure base, String country, String lang) {
        List<Checked> validOnes = new ArrayList<>();
        int checkedCount = 0;
        for (Candidate c : candidates) {
            if (checkedCount == MAX_CHECKED
                    || validOnes.stream().filter(b -> b.raisesDuty() == 0).count() == MAX_SUGGESTIONS) {
                break;
            }
            ProductSummaryView view = storefrontRead.summaryFor(c.product(), lang);
            if (!belowThreshold(view, base, country)) {
                continue;
            }
            checkedCount++;
            Checked checked = check(c, view, cart, base, country);
            if (checked != null) {
                validOnes.add(checked);
            }
        }
        // Lo que no suma arancel, delante; luego lo que menos encarece el envío; luego lo que mejor llena el hueco.
        validOnes.sort(Comparator.comparingInt(Checked::raisesDuty).thenComparingInt(Checked::raisesShipping)
                .thenComparing(c -> c.candidate().grams(), Comparator.reverseOrder()));
        return validOnes.stream().limit(MAX_SUGGESTIONS).toList();
    }

    /**
     * Pasa el carrito por el cálculo del pago. Nulo si no se puede enviar o el pago lo rechazaría: sin esa cuenta no se
     * promete nada.
     */
    private Measure measure(List<Line> cart, String country) {
        return orNothing(() -> {
            CheckoutPreviewService.Preview preview = checkoutPreview.compute(country, null, cart.stream()
                    .map(l -> new CheckoutPreviewService.Line(l.productId(), l.variantId(), l.quantity())).toList(),
                    null);
            ShippingQuote quote = preview.quote();
            if (quote == null || !quote.supported() || preview.shippingOption() == null || preview.totals().blocked()) {
                return null;
            }
            return new Measure(preview, preview.parcels());
        });
    }

    private PackageBox packageOf(Measure measure, String country) {
        ParcelAggregator.Limits caps = shippingQuotes.caps(country);
        int measuredWeight = 0;
        int freeOnes = 0;
        int atSamePrice = 0;
        for (ParcelSpec parcel : measure.parcels()) {
            ShippingOption line = lineOf(measure.option(), parcel);
            int billable = router.billableWeight(line.carrier(), line.code(), country, parcel);
            measuredWeight = Math.addExact(measuredWeight, parcel.weightGrams());
            int site = freeGrams(parcel, caps);
            if (site > freeOnes) {
                freeOnes = site;
                atSamePrice = Math.min(site, rates.gramsAtSamePrice(line.carrier(), line.code(), country, billable));
            }
        }
        CheckoutTotalsService.CheckoutTotals totals = measure.totals();
        boolean free = totals.freeShipping();
        return new PackageBox(measuredWeight, measure.parcels().size(), freeOnes, caps.maxWeightGrams(), free,
                formatted(totals.shippingNetCents(), totals.saleTax()),
                free || atSamePrice < MIN_USEFUL_STEP ? null : atSamePrice);
    }

    /** La línea por la que sale ESE bulto: en un envío dividido, los de batería van por la suya. */
    private static ShippingOption lineOf(ShippingOption option, ParcelSpec parcel) {
        if (!option.isMixed()) {
            return option;
        }
        return option.components().get(parcel.withBattery() ? 1 : 0);
    }

    /** Lo que cabe todavía en el bulto: lo que falta para el peso máximo o, si abulta mucho, para llenar el volumen. */
    private static int freeGrams(ParcelSpec parcel, ParcelAggregator.Limits caps) {
        int byWeight = caps.maxWeightGrams() - parcel.weightGrams();
        long byVolume = maxBillable(caps) - volumetricGrams(volumeOf(parcel), caps);
        return (int) Math.max(0, Math.min(byWeight, byVolume));
    }

    private static int maxBillable(ParcelAggregator.Limits caps) {
        return Math.max(caps.maxWeightGrams(), caps.maxBillableGrams());
    }

    private static long volumeOf(ParcelSpec parcel) {
        return (long) parcel.lengthMm() * parcel.widthMm() * parcel.heightMm();
    }

    private static long volumetricGrams(long volumeMm3, ParcelAggregator.Limits caps) {
        return caps.volumetricDivisor() <= 0 ? 0 : Math.ceilDiv(volumeMm3, caps.volumetricDivisor());
    }

    /**
     * Los que merece la pena comprobar, por orden: hasta tres del mismo grupo de aduana, los que caben sin pagar un céntimo
     * más donde hay escalones, y los más vendidos que caben (en la Unión, antes los que llevan el arancel cubierto
     * en su precio). Todos dentro del hueco y por la MISMA línea de envío.
     */
    private List<Candidate> candidates(List<UUID> inCart, Measure base, PackageBox packageBox, String lang,
            boolean hasDutyPerTariffLine) {
        int gap = packageBox.freeGrams();
        if (gap <= 0 || inCart.isEmpty()) {
            return List.of();
        }
        boolean withBattery = base.parcels().stream().anyMatch(ParcelSpec::withBattery);
        Map<UUID, Candidate> chosenOnes = new LinkedHashMap<>();
        if (hasDutyPerTariffLine) {
            put(chosenOnes, withSameCustomsLine(inCart, lang), MAX_SUGGESTIONS, base, gap, withBattery);
        }
        if (packageBox.gramsWithoutPayingMore() != null) {
            put(chosenOnes, thatFit(packageBox.gramsWithoutPayingMore(), withBattery, inCart, hasDutyPerTariffLine),
                    MAX_CHECKED, base, packageBox.gramsWithoutPayingMore(), withBattery);
        }
        put(chosenOnes, thatFit(gap, withBattery, inCart, hasDutyPerTariffLine), CANDIDATES, base, gap, withBattery);
        return List.copyOf(chosenOnes.values());
    }

    private List<UUID> withSameCustomsLine(List<UUID> inCart, String lang) {
        List<ProductListFilters.DutyLine> lines = dutyBadges.linesOf(inCart).stream()
                .map(l -> new ProductListFilters.DutyLine(l.groupId(), l.originCountry())).toList();
        if (lines.isEmpty()) {
            return List.of();
        }
        ProductListFilters filters = new ProductListFilters(null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, lines);
        PageResponse<ProductSummaryView> currentPage = storefrontRead.productListFull(0, CANDIDATES, lang, filters,
                null);
        return currentPage.items().stream().map(ProductSummaryView::id).filter(id -> !inCart.contains(id)).toList();
    }

    private List<UUID> thatFit(int grams, boolean withBattery, Collection<UUID> inCart, boolean hasDutyPerTariffLine) {
        return productRepository.findFittingInPackage(ProductStatus.ACTIVE, grams, withBattery, inCart,
                hasDutyPerTariffLine, PageRequest.of(0, CANDIDATES_BY_WEIGHT)).stream().map(ProductEntity::getId)
                .toList();
    }

    /** Añade a {@code chosenOnes}, por orden, los que pasan el filtro, hasta llegar a {@code cap} en total. */
    private void put(Map<UUID, Candidate> chosenOnes, List<UUID> ids, int cap, Measure base, int gap,
            boolean withBattery) {
        ParcelAggregator.Limits caps = shippingQuotes.caps(PricingCountryHolder.get());
        List<UUID> newOnes = ids.stream().filter(id -> !chosenOnes.containsKey(id)).toList();
        if (chosenOnes.size() >= cap || newOnes.isEmpty()) {
            return;
        }
        Map<UUID, ProductEntity> products = new LinkedHashMap<>();
        productRepository.findAllById(newOnes).forEach(p -> products.put(p.getId(), p));
        for (UUID id : newOnes) {
            ProductEntity p = products.get(id);
            if (p == null || p.getMoq() > 1 || !withBattery && ParcelAggregator.hasBattery(p)
                    || !goesByTheSame(p, base)) {
                continue;
            }
            List<ProductVariantEntity> variants = p.getVariants() == null
                    ? List.of()
                    : p.getVariants().stream().filter(ProductVariantEntity::isActive).toList();
            ProductVariantEntity heavy = variants.stream()
                    .max(Comparator.comparingInt(v -> ProductWeight.unitGrams(p, v))).orElse(null);
            int grams = ProductWeight.unitGrams(p, heavy);
            if (grams > gap || !fitsByVolume(p, heavy, base, caps)) {
                continue;
            }
            chosenOnes.put(id, new Candidate(p, heavy == null ? null : heavy.getId(), grams, variants.size() > 1));
            if (chosenOnes.size() >= cap) {
                return;
            }
        }
    }

    /**
     * ¿Cabe en algún paquete sin pasarse de VOLUMEN? Se juntan como lo hace el reparto: los volúmenes se suman. Lo
     * decide el pago; esto solo evita gastar una comprobación en lo que seguro que abre otro paquete.
     */
    private static boolean fitsByVolume(ProductEntity p, ProductVariantEntity v, Measure base,
            ParcelAggregator.Limits caps) {
        int length = ParcelAggregator.dimension(p.getLengthMm(), v == null ? null : v.getLengthMm());
        int width = ParcelAggregator.dimension(p.getWidthMm(), v == null ? null : v.getWidthMm());
        int height = ParcelAggregator.dimension(p.getHeightMm(), v == null ? null : v.getHeightMm());
        if (length <= 0 || width <= 0 || height <= 0) {
            return true;
        }
        long added = (long) length * width * height;
        return base.parcels().stream().anyMatch(b -> volumetricGrams(volumeOf(b) + added, caps) <= maxBillable(caps));
    }

    /** ¿Lo admite la línea que ya lleva el carrito? En un envío dividido, la de su clase. */
    private boolean goesByTheSame(ProductEntity p, Measure base) {
        boolean battery = ParcelAggregator.hasBattery(p);
        ShippingOption option = base.option();
        ShippingOption line = option.isMixed() ? option.components().get(battery ? 1 : 0) : option;
        return eligibility.acceptsChannel(line.carrier(), line.code(), List.of(p), battery);
    }

    /**
     * Descarta lo que haría cruzar el umbral de minimis del destino: hasta él, añadir sale casi gratis; un céntimo por
     * encima, el pedido entero pasa a pagar arancel sobre su valor. Se deja un colchón, porque el valor declarado se
     * calcula con la tasa del día.
     */
    private boolean belowThreshold(ProductSummaryView view, Measure base, String country) {
        int threshold = customsValuation.deMinimisUsdCentsFor(country);
        if (threshold <= 0) {
            return true;
        }
        // En la MONEDA QUE SE MUESTRA y con el IVA dentro, que es como trae el precio el listado (`priceUsd` viaja a nulo).
        SaleTax saleTax = base.totals().saleTax();
        BigDecimal available = enDisplay(threshold - DE_MINIMIS_CUSHION_CENTS, saleTax)
                .subtract(enDisplay(base.netValue(), saleTax));
        return view.displayPrice() != null && view.displayPrice().signum() > 0
                && view.displayPrice().compareTo(available) <= 0;
    }

    /** Vuelve a calcular el pago con el candidato dentro. Nulo si deja peor el pedido o rompe lo prometido. */
    private Checked check(Candidate c, ProductSummaryView view, List<Line> cart, Measure base, String country) {
        List<Line> withCandidate = new ArrayList<>(cart);
        withCandidate.add(new Line(view.id(), c.heaviestVariant(), 1));
        Measure withIt = measure(withCandidate, country);
        if (withIt == null || withIt.parcels().size() > base.parcels().size()
                || base.totals().freeShipping() && !withIt.totals().freeShipping()) {
            return null;
        }
        int threshold = customsValuation.deMinimisUsdCentsFor(country);
        if (threshold > 0 && withIt.netValue() > threshold - DE_MINIMIS_CUSHION_CENTS) {
            return null;
        }
        int raisesDuty = withIt.totals().customsNetCents() - base.totals().customsNetCents();
        return new Checked(c, view, withIt, raisesDuty <= DUTY_ROUNDING_CENTS ? 0 : raisesDuty,
                withIt.totals().shippingNetCents() - base.totals().shippingNetCents());
    }

    private Suggestion suggestion(Checked c, Measure base, String country, DutyBadge badge) {
        ProductSummaryView p = c.view();
        boolean byDuty = badge != null && badge.extraDutyCents() != null && badge.extraDutyCents() == 0;
        SaleTax saleTax = base.totals().saleTax();
        int extraShipping = Math.max(0, c.withIt().totals().shippingBaseCents() - base.totals().shippingBaseCents());
        String loose = null;
        if (!byDuty) {
            // Lo que costaría pedirlo aparte: «suma 0,40 €» solo se entiende comparado con el envío suelto.
            // Basta la tarifa: es una referencia, no un importe que se vaya a cobrar.
            ShippingQuote only = orNothing(() -> shippingQuotes.quote(country,
                    List.of(new ShippingQuoteService.Line(p.id(), c.candidate().heaviestVariant(), 1))));
            // Solo se compara si juntarlo sale más barato: con baterías en el paquete, su línea cuesta más por kilo y
            // «+14,32 € en vez de 13,65 €» sería anunciar un ahorro que no existe.
            loose = only == null || !only.supported() || only.amountUsdCents() <= extraShipping
                    ? null
                    : formatted(only.amountUsdCents(), saleTax);
        }
        // La diferencia se saca de los dos importes YA redondeados: es la que verá quien compare antes y después.
        BigDecimal difference = enDisplay(c.withIt().totals().shippingNetCents(), saleTax)
                .subtract(enDisplay(base.totals().shippingNetCents(), saleTax));
        // El arancel, a su importe oficial: su IVA va en el precio del producto.
        BigDecimal duty = enDisplay(c.withIt().totals().customsNetCents(), SaleTax.NONE)
                .subtract(enDisplay(base.totals().customsNetCents(), SaleTax.NONE));
        return new Suggestion(p.id(), p.slug(), p.title(), p.mainImage(), byDuty ? formatted(0, saleTax) : null,
                formatted(extraShipping, saleTax), loose, byDuty ? BY_DUTY : BY_SHIPPING, c.candidate().grams(),
                c.candidate().withVariants(), effect(base, c.withIt(), difference),
                difference.signum() == 0 ? null : written(difference.abs()),
                c.raisesDuty() > 0 && duty.signum() > 0 ? written(duty) : null);
    }

    private static ShippingEffect effect(Measure base, Measure withIt, BigDecimal difference) {
        if (base.totals().freeShipping()) {
            return ShippingEffect.SIGUE_GRATIS;
        }
        if (withIt.totals().freeShipping()) {
            return ShippingEffect.QUEDA_GRATIS;
        }
        if (difference.signum() == 0) {
            return ShippingEffect.IGUAL;
        }
        return difference.signum() > 0 ? ShippingEffect.SUBE : ShippingEffect.BAJA;
    }

    /** Nulo si falla: un carrito o un candidato que el pago rechaza no es un error de quien pregunta. */
    private static <T> T orNothing(Supplier<T> step) {
        try {
            return step.get();
        } catch (RuntimeException e) {
            log.warn("No se pudo cotizar para las sugerencias del carrito: {}", e.getMessage());
            return null;
        }
    }

    /** Céntimos de dólar llevados a la moneda que ve quien compra, con el IVA dentro si le toca. */
    private BigDecimal enDisplay(int usdCents, SaleTax saleTax) {
        return currencyService.usdToDisplay(BigDecimal.valueOf(saleTax.grossCents(usdCents), 2)).setScale(2,
                RoundingMode.HALF_UP);
    }

    /** El importe ya escrito en la moneda del comprador: el front no calcula ni formatea importes. */
    private String formatted(int usdCents, SaleTax saleTax) {
        return written(enDisplay(usdCents, saleTax));
    }

    private String written(BigDecimal amount) {
        return currencyService.formatDisplay(amount, CurrencyHolder.get());
    }
}
