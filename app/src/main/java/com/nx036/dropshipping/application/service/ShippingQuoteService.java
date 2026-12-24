package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.domain.model.ShippingQuote;
import com.nx036.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Cotización de envío para el checkout: resuelve el peso del carrito —el del paquete de cada producto—
 * y pregunta la tarifa a los transportistas.
 *
 * <p>Desde el 18-ago-2026 no pregunta a uno solo. La cotización pasa por {@link FulfillmentRouter}, que
 * consulta a todos los que puedan llevar ESE pedido y devuelve una única lista ordenada por precio: qué
 * se envía decide quién puede llevarlo, porque la línea de ropa de YunExpress solo admite textil.
 *
 * <p>La lógica vive aquí, en la capa de aplicación, y no en el controlador.
 */
@Service
@RequiredArgsConstructor
public class ShippingQuoteService {

    private final ProductRepository productRepository;
    private final FulfillmentRouter router;

    /**
     * Peso máximo por bulto (y por guía): 2 kg desde el 13-dic-2026, decisión del titular. Propiedad PROPIA y no
     * {@code nexadrop.yunexpress.max-parcel-weight-grams}: esa la fijan los secretos de PRE y PRO a 30.000, y
     * con ella la cotización repartía distinto que la aduana y las guías (que miran la tabla por canal).
     */
    @org.springframework.beans.factory.annotation.Value("${nexadrop.envio.max-peso-por-bulto-gramos:2000}")
    private int maxWeightPerParcel = 2000;
    /** Valor máximo declarado por bulto: el MISMO tope que usan la aduana y la emisión de guías. */
    @org.springframework.beans.factory.annotation.Value("${nexadrop.yunexpress.max-parcel-value-cents:0}")
    private int maxValuePerParcel;

    /**
     * Divisor del peso volumétrico con que se reparte para cotizar (mm³ por gramo). El más restrictivo de las
     * líneas contratadas —8000 en las de carga general—: partir de más se corrige al recotizar con el canal
     * elegido, y partir de menos dejaría un bulto sin tarifa. 0 = sin volumétrico.
     */
    @org.springframework.beans.factory.annotation.Value("${nexadrop.envio.divisor-volumetrico-por-bulto:8000}")
    private int divisorVolumetrico = 8000;

    /** Una línea del carrito a cotizar. {@code variantId} puede ser null (producto sin variantes). */
    public record Line(UUID productId, UUID variantId, int quantity, int unitValueCents) {

        /** Sin valor: el reparto solo parte por peso (cotizaciones sueltas, sin precio a mano). */
        public Line(UUID productId, UUID variantId, int quantity) {
            this(productId, variantId, quantity, 0);
        }
    }

    /** Países cubiertos por CUALQUIER transportista, para el aviso de cobertura del escaparate. */
    public List<FulfillmentProvider.SupportedCountry> supportedCountries() {
        return router.coveredCountries();
    }

    /**
     * Cotiza el envío a {@code country} para las líneas dadas. El bulto (peso, medidas del paquete y
     * batería) se arma con {@link ParcelAggregator}, el mismo que usa el cobro del pedido, para que la
     * vista previa del checkout y el importe cobrado no puedan divergir.
     */
    public ShippingQuote quote(String country, List<Line> lines) {
        List<ProductEntity> products = new ArrayList<>();
        ParcelAggregator parcel = aggregate(lines, products);
        List<FulfillmentProvider.ParcelSpec> parcels = parcel.parcels(caps());
        if (parcel.admiteDivision(caps())) {
            // Carrito con mercancía con batería y sin ella: además del envío junto se ofrece el dividido.
            return router.quoteMixed(country, parcels, parcel.parcelsByClass(caps()), products);
        }
        return quoteWithProducts(country, parcels, products);
    }

    /** Los topes por bulto con que se reparte para cotizar (los mismos que usa el cobro del pedido). */
    public ParcelAggregator.Limits caps() {
        return new ParcelAggregator.Limits(maxWeightPerParcel, maxValuePerParcel, divisorVolumetrico);
    }

    /**
     * Los bultos con que se cotiza un carrito: 2 kg como máximo cada uno, y cada uno con su tarifa (es lo que
     * se emite y lo que se cobra).
     */
    public List<FulfillmentProvider.ParcelSpec> parcelsOf(List<Line> lines) {
        return parcelsOf(lines, new ArrayList<>());
    }

    /**
     * Los bultos de un carrito para el plan que se cobra: el JUNTO de siempre o el DIVIDIDO por clase (primero
     * los generales, luego los de batería), que es el que emite la guía.
     */
    public List<FulfillmentProvider.ParcelSpec> parcelsOf(List<Line> lines, boolean dividido) {
        ParcelAggregator parcel = aggregate(lines, new ArrayList<>());
        return dividido ? parcel.parcelsByClass(caps()).all() : parcel.parcels(caps());
    }

    private List<FulfillmentProvider.ParcelSpec> parcelsOf(List<Line> lines, List<ProductEntity> products) {
        return aggregate(lines, products).parcels(caps());
    }

    private ParcelAggregator aggregate(List<Line> lines, List<ProductEntity> products) {
        ParcelAggregator parcel = new ParcelAggregator();
        // Los productos del carrito se guardan además de pesarlos: desde que hay dos transportistas, QUÉ
        // se envía decide QUIÉN puede llevarlo. La línea de ropa de YunExpress solo admite textil, así
        // que sin esta lista se ofrecerían formas de envío que el transportista rechaza al despachar.
        if (lines != null) {
            for (Line line : lines) {
                ProductEntity product = productRepository.findById(line.productId()).orElse(null);
                if (product != null) {
                    products.add(product);
                    parcel.add(product, variantOf(product, line.variantId()), line.quantity(), line.unitValueCents());
                } else {
                    parcel.addUnknown(line.quantity());
                }
            }
        }
        return parcel;
    }

    /** Cotiza ESOS bultos (el reparto final, tras el tope de valor declarado) para las líneas del carrito. */
    public ShippingQuote quoteParcels(String country, List<FulfillmentProvider.ParcelSpec> parcels, List<Line> lines) {
        List<ProductEntity> products = new ArrayList<>();
        if (lines != null) {
            for (Line line : lines) {
                productRepository.findById(line.productId()).ifPresent(products::add);
            }
        }
        return quoteWithProducts(country, parcels, products);
    }

    /**
     * Recotiza el plan DIVIDIDO con esos bultos (ya repartidos por clase): lo que hace el cobro cuando el tope
     * de valor declarado parte un bulto. Se ofrecen solo las opciones combinadas; el junto no pinta aquí.
     */
    public ShippingQuote quoteSplitParcels(String country, List<FulfillmentProvider.ParcelSpec> parcels,
            List<Line> lines) {
        List<ProductEntity> products = new ArrayList<>();
        if (lines != null) {
            for (Line line : lines) {
                productRepository.findById(line.productId()).ifPresent(products::add);
            }
        }
        return router.quoteMixed(country, null, ParcelAggregator.ByClass.de(parcels), products);
    }

    private ShippingQuote quoteWithProducts(String country, List<FulfillmentProvider.ParcelSpec> parcels,
            List<ProductEntity> products) {
        return parcels.size() == 1
                ? router.quote(country, parcels.get(0), products)
                : router.quoteAllParcels(country, parcels, products);
    }

    /** La variante seleccionada de la línea, o {@code null} si el producto no tiene variantes. */
    private ProductVariantEntity variantOf(ProductEntity product, UUID variantId) {
        if (variantId == null || product.getVariants() == null) {
            return null;
        }
        return product.getVariants().stream().filter(v -> variantId.equals(v.getId())).findFirst().orElse(null);
    }
}
