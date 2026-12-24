package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ProductSummaryView;
import com.nexaplatform.dropshipping.api.dto.PageResponse;
import com.nexaplatform.dropshipping.api.mapper.CatalogStorefrontReadService;
import com.nexaplatform.dropshipping.api.mapper.ProductListFilters;
import com.nexaplatform.dropshipping.application.service.CatalogDutyBadgeService.DutyBadge;
import com.nexaplatform.dropshipping.domain.enums.ProductStatus;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyHolder;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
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
    public record Sugerencias(List<Sugerencia> items, Integer gramosLibres, String otroBultoFormatted,
            Paquete paquete) {

        static final Sugerencias NINGUNA = new Sugerencias(List.of(), null, null, null);
    }

    /**
     * El paquete tal y como va ahora.
     *
     * @param pesoGramos          lo que FACTURA el transportista por todos los bultos (real o volumétrico)
     * @param gramosLibres        lo que cabe en el bulto con más sitio
     * @param capacidadGramos     lo que admite un bulto
     * @param envioGratis         la bolsa de los productos cubre el envío entero
     * @param envioFormatted      lo que se paga de envío, ya descontada la bolsa
     * @param gramosSinPagarMas   lo que cabe por el MISMO precio; nulo donde cada gramo cuenta o el envío ya es gratis
     */
    public record Paquete(int pesoGramos, int bultos, int gramosLibres, int capacidadGramos, boolean envioGratis,
            String envioFormatted, Integer gramosSinPagarMas) {
    }

    /** Qué pasa con lo que se paga de envío al añadir el producto. */
    public enum EfectoEnElEnvio {
        SIGUE_GRATIS, QUEDA_GRATIS, IGUAL, SUBE, BAJA
    }

    /** Una línea del carrito de quien pregunta. */
    public record Linea(UUID productId, UUID variantId, int quantity) {
    }

    /**
     * Un producto que conviene añadir, con el efecto YA calculado y formateado.
     *
     * @param dutyExtraFormatted     cero cuando comparte línea de aduana con el carrito; nulo si no
     * @param shippingExtraFormatted lo que sube la TARIFA del transportista, sin contar la bolsa
     * @param shippingAloneFormatted lo que costaría enviarlo suelto
     * @param pesoGramos             lo que pesa su variante más pesada
     * @param conVariantes           hay que elegir talla o color antes de añadirlo
     * @param efecto                 qué pasa con lo que PAGA quien compra
     * @param diferenciaFormatted    cuánto sube o baja ese pago; nulo si no cambia
     * @param arancelExtraFormatted  lo que sube el arancel que PAGA quien compra; nulo si no sube
     */
    public record Sugerencia(UUID id, String slug, String title, String image, String dutyExtraFormatted,
            String shippingExtraFormatted, String shippingAloneFormatted, String motivo, int pesoGramos,
            boolean conVariantes, EfectoEnElEnvio efecto, String diferenciaFormatted, String arancelExtraFormatted) {
    }

    /** Por qué merece la pena añadirlo. Decide QUÉ promete el globo del asistente. */
    public static final String POR_ARANCEL = "DUTY";
    public static final String POR_ENVIO = "SHIPPING";

    /**
     * Margen que se deja bajo el umbral de minimis. Sugerir algo que lo cruce sería el peor consejo
     * posible: por encima de ese valor el pedido deja de pagar la tasa fija por línea y pasa a
     * arancel completo sobre todo lo que lleva. Un euro de más ahí cuesta muchísimo más de un euro.
     */
    private static final int COLCHON_MINIMIS_CENTS = 500;
    /**
     * Lo que puede bailar el arancel sin que nadie lo cobre: el pago convierte la subvención producto a producto y el
     * arancel de una vez, y según el cambio del día no casan por un céntimo. Anunciarlo como «+0,01 € de arancel» asusta.
     */
    private static final int REDONDEO_DEL_ARANCEL_CENTS = 1;

    /** Tres. Más no caben en un globo ni se leen antes de seguir comprando. */
    private static final int MAX_SUGERENCIAS = 3;
    /** Cada comprobación es un cálculo entero del pago: seis como mucho por petición. */
    private static final int MAX_COMPROBADOS = 6;
    /** De cada fuente se piden más de los que se comprueban: algunos caen por peso, línea o variante. */
    private static final int CANDIDATOS = 12;
    private static final int CANDIDATOS_POR_PESO = 60;
    /** Un escalón de menos de esto no da para añadir nada y solo sería ruido. */
    private static final int ESCALON_MINIMO_UTIL = 20;

    private final CatalogDutyBadgeService dutyBadges;
    private final CatalogStorefrontReadService storefrontRead;
    private final CustomsValuationService customsValuation;
    private final ShippingQuoteService shippingQuotes;
    private final CurrencyRateService currencyService;
    private final CheckoutPreviewService checkoutPreview;
    private final CarrierRateService tarifas;
    private final CarrierEligibilityService elegibilidad;
    private final FulfillmentRouter router;
    private final ProductRepository productRepository;
    /**
     * Una sola lectura para toda la petición, que SIEMPRE se deshace: así los productos se cargan una vez y no en cada
     * comprobación, y un candidato que el pago rechaza —lanza una excepción, y eso marca la transacción— no tumba a los
     * demás. No hay nada que confirmar: aquí no se escribe.
     */
    private final TransactionTemplate lectura;

    public CartSuggestionService(CatalogDutyBadgeService dutyBadges, CatalogStorefrontReadService storefrontRead,
            CustomsValuationService customsValuation, ShippingQuoteService shippingQuotes,
            CurrencyRateService currencyService, CheckoutPreviewService checkoutPreview, CarrierRateService tarifas,
            CarrierEligibilityService elegibilidad, FulfillmentRouter router, ProductRepository productRepository,
            PlatformTransactionManager transacciones) {
        this.dutyBadges = dutyBadges;
        this.storefrontRead = storefrontRead;
        this.customsValuation = customsValuation;
        this.shippingQuotes = shippingQuotes;
        this.currencyService = currencyService;
        this.checkoutPreview = checkoutPreview;
        this.tarifas = tarifas;
        this.elegibilidad = elegibilidad;
        this.router = router;
        this.productRepository = productRepository;
        this.lectura = new TransactionTemplate(transacciones);
        this.lectura.setReadOnly(true);
    }

    /** El carrito pasado por el cálculo del pago. */
    private record Medida(CheckoutPreviewService.Preview preview, List<ParcelSpec> bultos) {

        CheckoutTotalsService.CheckoutTotals totales() {
            return preview.totals();
        }

        ShippingOption opcion() {
            return preview.shippingOption();
        }

        /** Lo que paga quien compra por la mercancía: es como se miden los 150 EUR (decisión del titular, 19-dic-2026). */
        int valorNeto() {
            return Math.max(0,
                    preview.subtotalUsdCents() - preview.discountUsdCents() - totales().descuentoCompraCents());
        }
    }

    /** Un producto que podría caber, con la variante que MÁS pesa: ninguna talla puede romper lo prometido. */
    private record Candidato(ProductEntity producto, UUID varianteMasPesada, int gramos, boolean conVariantes) {
    }

    /** Un candidato ya comprobado contra el pago. */
    private record Comprobado(Candidato candidato, ProductSummaryView vista, Medida con, int subeArancel,
            int subeEnvio) {
    }

    public Sugerencias para(List<Linea> carrito, String lang) {
        if (carrito == null || carrito.isEmpty()) {
            return Sugerencias.NINGUNA;
        }
        try {
            return lectura.execute(estado -> {
                estado.setRollbackOnly();
                return calcula(carrito, lang);
            });
        } catch (RuntimeException e) {
            // Callarse siempre es mejor que tumbar el carrito.
            log.warn("No se pudieron calcular las sugerencias del carrito: {}", e.getMessage());
            return Sugerencias.NINGUNA;
        }
    }

    private Sugerencias calcula(List<Linea> carrito, String lang) {
        String pais = PricingCountryHolder.get();
        Medida base = mide(carrito, pais);
        if (base == null) {
            return Sugerencias.NINGUNA;
        }
        Paquete paquete = paqueteDe(base, pais);
        int cargoPorPartida = customsValuation.perArticleFeeUsdCents(pais);
        Integer libresDelGlobo = cargoPorPartida > 0 ? paquete.gramosLibres() : null;
        String otroBulto = cargoPorPartida > 0 ? formateado(cargoPorPartida) : null;

        List<UUID> enCarrito = carrito.stream().map(Linea::productId).filter(Objects::nonNull).distinct().toList();
        List<Comprobado> elegidos = losMejores(candidatos(enCarrito, base, paquete, lang, cargoPorPartida > 0), carrito,
                base, pais, lang);
        if (elegidos.isEmpty()) {
            return new Sugerencias(List.of(), libresDelGlobo, otroBulto, paquete);
        }
        Map<UUID, DutyBadge> distintivos = dutyBadges.badgesFor(enCarrito,
                elegidos.stream().map(c -> c.vista().id()).toList(), pais);
        return new Sugerencias(
                elegidos.stream().map(c -> sugerencia(c, base, pais, distintivos.get(c.vista().id()))).toList(),
                libresDelGlobo, otroBulto, paquete);
    }

    /**
     * Comprueba los candidatos por orden y se queda con tres. Para en cuanto hay tres que no suman arancel: cada
     * comprobación es un cálculo entero del pago, y seguir solo haría esperar a quien compra.
     */
    private List<Comprobado> losMejores(List<Candidato> candidatos, List<Linea> carrito, Medida base, String pais,
            String lang) {
        List<Comprobado> buenos = new ArrayList<>();
        int comprobados = 0;
        for (Candidato c : candidatos) {
            if (comprobados == MAX_COMPROBADOS
                    || buenos.stream().filter(b -> b.subeArancel() == 0).count() == MAX_SUGERENCIAS) {
                break;
            }
            ProductSummaryView vista = storefrontRead.summaryFor(c.producto(), lang);
            if (!bajoElUmbral(vista, base, pais)) {
                continue;
            }
            comprobados++;
            Comprobado comprobado = comprueba(c, vista, carrito, base, pais);
            if (comprobado != null) {
                buenos.add(comprobado);
            }
        }
        // Lo que no suma arancel, delante; luego lo que menos encarece el envío; luego lo que mejor llena el hueco.
        buenos.sort(Comparator.comparingInt(Comprobado::subeArancel).thenComparingInt(Comprobado::subeEnvio)
                .thenComparing(c -> c.candidato().gramos(), Comparator.reverseOrder()));
        return buenos.stream().limit(MAX_SUGERENCIAS).toList();
    }

    /**
     * Pasa el carrito por el cálculo del pago. Nulo si no se puede enviar o el pago lo rechazaría: sin esa cuenta no se
     * promete nada.
     */
    private Medida mide(List<Linea> carrito, String pais) {
        return oNada(() -> {
            CheckoutPreviewService.Preview preview = checkoutPreview.compute(pais, null, carrito.stream()
                    .map(l -> new CheckoutPreviewService.Line(l.productId(), l.variantId(), l.quantity())).toList(),
                    null);
            ShippingQuote cotizacion = preview.quote();
            if (cotizacion == null || !cotizacion.supported() || preview.shippingOption() == null
                    || preview.totals().blocked()) {
                return null;
            }
            List<ParcelSpec> bultos = shippingQuotes.bultosDe(carrito.stream()
                    .map(l -> new ShippingQuoteService.Line(l.productId(), l.variantId(), l.quantity())).toList(),
                    preview.shippingOption().esMixta());
            return new Medida(preview, bultos);
        });
    }

    private Paquete paqueteDe(Medida medida, String pais) {
        ParcelAggregator.Topes topes = shippingQuotes.topes();
        int peso = 0;
        int libres = 0;
        int alMismoPrecio = 0;
        for (ParcelSpec bulto : medida.bultos()) {
            ShippingOption linea = lineaDe(medida.opcion(), bulto);
            int facturable = router.pesoFacturable(linea.carrier(), linea.code(), pais, bulto);
            peso = Math.addExact(peso, facturable);
            // El reparto cuenta el volumen aunque la línea no lo cobre: el hueco es el del MÁS exigente de los dos.
            int ocupado = Math.max(facturable, pesoAlRepartir(bulto, topes.divisorVolumetrico()));
            int sitio = Math.max(0, topes.maxPesoGramos() - ocupado);
            if (sitio > libres) {
                libres = sitio;
                alMismoPrecio = Math.min(sitio,
                        tarifas.gramosAlMismoPrecio(linea.carrier(), linea.code(), pais, facturable));
            }
        }
        CheckoutTotalsService.CheckoutTotals totales = medida.totales();
        boolean gratis = totales.freeShipping();
        return new Paquete(peso, medida.bultos().size(), libres, topes.maxPesoGramos(), gratis,
                formateado(totales.shippingNetCents()),
                gratis || alMismoPrecio < ESCALON_MINIMO_UTIL ? null : alMismoPrecio);
    }

    /** La línea por la que sale ESE bulto: en un envío dividido, los de batería van por la suya. */
    private static ShippingOption lineaDe(ShippingOption opcion, ParcelSpec bulto) {
        if (!opcion.esMixta()) {
            return opcion;
        }
        return opcion.componentes().get(bulto.withBattery() ? 1 : 0);
    }

    private static int pesoAlRepartir(ParcelSpec bulto, int divisor) {
        if (divisor <= 0) {
            return bulto.weightGrams();
        }
        return (int) Math.ceil((double) bulto.lengthMm() * bulto.widthMm() * bulto.heightMm() / divisor);
    }

    /**
     * Los que merece la pena comprobar, por orden: hasta tres del mismo grupo de aduana, los que caben sin pagar un céntimo
     * más donde hay escalones, y los más vendidos que caben (en la Unión, antes los que llevan el arancel cubierto
     * en su precio). Todos dentro del hueco y por la MISMA línea de envío.
     */
    private List<Candidato> candidatos(List<UUID> enCarrito, Medida base, Paquete paquete, String lang,
            boolean hayArancelPorPartida) {
        int hueco = paquete.gramosLibres();
        if (hueco <= 0 || enCarrito.isEmpty()) {
            return List.of();
        }
        boolean conBateria = base.bultos().stream().anyMatch(ParcelSpec::withBattery);
        Map<UUID, Candidato> elegidos = new LinkedHashMap<>();
        if (hayArancelPorPartida) {
            mete(elegidos, conLaMismaLineaDeAduana(enCarrito, lang), MAX_SUGERENCIAS, base, hueco, conBateria);
        }
        if (paquete.gramosSinPagarMas() != null) {
            mete(elegidos, queCaben(paquete.gramosSinPagarMas(), conBateria, enCarrito, hayArancelPorPartida),
                    MAX_COMPROBADOS, base, paquete.gramosSinPagarMas(), conBateria);
        }
        mete(elegidos, queCaben(hueco, conBateria, enCarrito, hayArancelPorPartida), CANDIDATOS, base, hueco,
                conBateria);
        return List.copyOf(elegidos.values());
    }

    private List<UUID> conLaMismaLineaDeAduana(List<UUID> enCarrito, String lang) {
        List<ProductListFilters.DutyLine> lineas = dutyBadges.lineasDe(enCarrito).stream()
                .map(l -> new ProductListFilters.DutyLine(l.grupoId(), l.originCountry())).toList();
        if (lineas.isEmpty()) {
            return List.of();
        }
        ProductListFilters filtros = new ProductListFilters(null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, lineas);
        PageResponse<ProductSummaryView> pagina = storefrontRead.productListFull(0, CANDIDATOS, lang, filtros, null);
        return pagina.items().stream().map(ProductSummaryView::id).filter(id -> !enCarrito.contains(id)).toList();
    }

    private List<UUID> queCaben(int gramos, boolean conBateria, Collection<UUID> enCarrito,
            boolean hayArancelPorPartida) {
        return productRepository.findQueCabenEnElPaquete(ProductStatus.ACTIVE, gramos, conBateria, enCarrito,
                hayArancelPorPartida, PageRequest.of(0, CANDIDATOS_POR_PESO)).stream().map(ProductEntity::getId)
                .toList();
    }

    /** Añade a {@code elegidos}, por orden, los que pasan el filtro, hasta llegar a {@code tope} en total. */
    private void mete(Map<UUID, Candidato> elegidos, List<UUID> ids, int tope, Medida base, int hueco,
            boolean conBateria) {
        List<UUID> nuevos = ids.stream().filter(id -> !elegidos.containsKey(id)).toList();
        if (elegidos.size() >= tope || nuevos.isEmpty()) {
            return;
        }
        Map<UUID, ProductEntity> productos = new LinkedHashMap<>();
        productRepository.findAllById(nuevos).forEach(p -> productos.put(p.getId(), p));
        for (UUID id : nuevos) {
            ProductEntity p = productos.get(id);
            if (p == null || p.getMoq() > 1 || !conBateria && ParcelAggregator.hasBattery(p)
                    || !vaPorLaMisma(p, base)) {
                continue;
            }
            List<ProductVariantEntity> variantes = p.getVariants() == null
                    ? List.of()
                    : p.getVariants().stream().filter(ProductVariantEntity::isActive).toList();
            ProductVariantEntity pesada = variantes.stream()
                    .max(Comparator.comparingInt(v -> ParcelAggregator.unitWeightGrams(p, v))).orElse(null);
            int gramos = ParcelAggregator.unitWeightGrams(p, pesada);
            if (gramos > hueco || !cabePorVolumen(p, pesada, base)) {
                continue;
            }
            elegidos.put(id, new Candidato(p, pesada == null ? null : pesada.getId(), gramos, variantes.size() > 1));
            if (elegidos.size() >= tope) {
                return;
            }
        }
    }

    /**
     * ¿Cabe en algún paquete sin pasarse de VOLUMEN? Se juntan como lo hace el reparto: la base mayor y las alturas
     * sumadas. Lo decide el pago; esto solo evita gastar una comprobación en lo que seguro que abre otro paquete.
     */
    private boolean cabePorVolumen(ProductEntity p, ProductVariantEntity v, Medida base) {
        ParcelAggregator.Topes topes = shippingQuotes.topes();
        int largo = ParcelAggregator.dimension(p.getLengthMm(), v == null ? null : v.getLengthMm());
        int ancho = ParcelAggregator.dimension(p.getWidthMm(), v == null ? null : v.getWidthMm());
        int alto = ParcelAggregator.dimension(p.getHeightMm(), v == null ? null : v.getHeightMm());
        if (largo <= 0 || ancho <= 0 || alto <= 0) {
            return true;
        }
        return base.bultos().stream()
                .map(b -> new ParcelSpec(b.weightGrams(), Math.max(b.lengthMm(), largo), Math.max(b.widthMm(), ancho),
                        b.heightMm() + alto, b.withBattery()))
                .anyMatch(b -> pesoAlRepartir(b, topes.divisorVolumetrico()) <= topes.maxPesoGramos());
    }

    /** ¿Lo admite la línea que ya lleva el carrito? En un envío dividido, la de su clase. */
    private boolean vaPorLaMisma(ProductEntity p, Medida base) {
        boolean bateria = ParcelAggregator.hasBattery(p);
        ShippingOption opcion = base.opcion();
        ShippingOption linea = opcion.esMixta() ? opcion.componentes().get(bateria ? 1 : 0) : opcion;
        return elegibilidad.admiteCanal(linea.carrier(), linea.code(), List.of(p), bateria);
    }

    /**
     * Descarta lo que haría cruzar el umbral de minimis del destino: hasta él, añadir sale casi gratis; un céntimo por
     * encima, el pedido entero pasa a pagar arancel sobre su valor. Se deja un colchón, porque el valor declarado se
     * calcula con la tasa del día.
     */
    private boolean bajoElUmbral(ProductSummaryView vista, Medida base, String pais) {
        int umbral = customsValuation.deMinimisUsdCentsFor(pais);
        if (umbral <= 0) {
            return true;
        }
        // En la MONEDA QUE SE MUESTRA, la única en la que el listado trae el precio (`priceUsd` viaja a nulo).
        BigDecimal disponible = enDisplay(umbral - COLCHON_MINIMIS_CENTS).subtract(enDisplay(base.valorNeto()));
        return vista.displayPrice() != null && vista.displayPrice().signum() > 0
                && vista.displayPrice().compareTo(disponible) <= 0;
    }

    /** Vuelve a calcular el pago con el candidato dentro. Nulo si deja peor el pedido o rompe lo prometido. */
    private Comprobado comprueba(Candidato c, ProductSummaryView vista, List<Linea> carrito, Medida base, String pais) {
        List<Linea> conEl = new ArrayList<>(carrito);
        conEl.add(new Linea(vista.id(), c.varianteMasPesada(), 1));
        Medida con = mide(conEl, pais);
        if (con == null || con.bultos().size() > base.bultos().size()
                || base.totales().freeShipping() && !con.totales().freeShipping()) {
            return null;
        }
        int umbral = customsValuation.deMinimisUsdCentsFor(pais);
        if (umbral > 0 && con.valorNeto() > umbral - COLCHON_MINIMIS_CENTS) {
            return null;
        }
        int subeArancel = con.totales().customsNetCents() - base.totales().customsNetCents();
        return new Comprobado(c, vista, con, subeArancel <= REDONDEO_DEL_ARANCEL_CENTS ? 0 : subeArancel,
                con.totales().shippingNetCents() - base.totales().shippingNetCents());
    }

    private Sugerencia sugerencia(Comprobado c, Medida base, String pais, DutyBadge distintivo) {
        ProductSummaryView p = c.vista();
        boolean porArancel = distintivo != null && distintivo.extraDutyCents() != null
                && distintivo.extraDutyCents() == 0;
        String suelto = null;
        if (!porArancel) {
            // Lo que costaría pedirlo aparte: «suma 0,40 €» solo se entiende comparado con el envío suelto.
            // Basta la tarifa: es una referencia, no un importe que se vaya a cobrar.
            ShippingQuote solo = oNada(() -> shippingQuotes.quote(pais,
                    List.of(new ShippingQuoteService.Line(p.id(), c.candidato().varianteMasPesada(), 1))));
            suelto = solo == null || !solo.supported() ? null : formateado(solo.amountUsdCents());
        }
        // La diferencia se saca de los dos importes YA redondeados: es la que verá quien compare antes y después.
        BigDecimal diferencia = enDisplay(c.con().totales().shippingNetCents())
                .subtract(enDisplay(base.totales().shippingNetCents()));
        BigDecimal arancel = enDisplay(c.con().totales().customsNetCents())
                .subtract(enDisplay(base.totales().customsNetCents()));
        return new Sugerencia(p.id(), p.slug(), p.title(), p.mainImage(), porArancel ? formateado(0) : null,
                formateado(Math.max(0, c.con().totales().shippingBaseCents() - base.totales().shippingBaseCents())),
                suelto, porArancel ? POR_ARANCEL : POR_ENVIO, c.candidato().gramos(), c.candidato().conVariantes(),
                efecto(base, c.con(), diferencia), diferencia.signum() == 0 ? null : escrito(diferencia.abs()),
                c.subeArancel() > 0 && arancel.signum() > 0 ? escrito(arancel) : null);
    }

    private static EfectoEnElEnvio efecto(Medida base, Medida con, BigDecimal diferencia) {
        if (base.totales().freeShipping()) {
            return EfectoEnElEnvio.SIGUE_GRATIS;
        }
        if (con.totales().freeShipping()) {
            return EfectoEnElEnvio.QUEDA_GRATIS;
        }
        if (diferencia.signum() == 0) {
            return EfectoEnElEnvio.IGUAL;
        }
        return diferencia.signum() > 0 ? EfectoEnElEnvio.SUBE : EfectoEnElEnvio.BAJA;
    }

    /** Nulo si falla: un carrito o un candidato que el pago rechaza no es un error de quien pregunta. */
    private static <T> T oNada(Supplier<T> paso) {
        try {
            return paso.get();
        } catch (RuntimeException e) {
            log.warn("No se pudo cotizar para las sugerencias del carrito: {}", e.getMessage());
            return null;
        }
    }

    /** Céntimos de dólar llevados a la moneda que ve quien compra. */
    private BigDecimal enDisplay(int usdCents) {
        return currencyService.usdToDisplay(BigDecimal.valueOf(usdCents).movePointLeft(2)).setScale(2,
                RoundingMode.HALF_UP);
    }

    /** El importe ya escrito en la moneda del comprador: el front no calcula ni formatea importes. */
    private String formateado(int usdCents) {
        return escrito(enDisplay(usdCents));
    }

    private String escrito(BigDecimal importe) {
        return currencyService.formatDisplay(importe, CurrencyHolder.get());
    }
}
