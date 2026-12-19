package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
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
    private int maxPesoPorBulto = 2000;
    /** Valor máximo declarado por bulto: el MISMO tope que usan la aduana y la emisión de guías. */
    @org.springframework.beans.factory.annotation.Value("${nexadrop.yunexpress.max-parcel-value-cents:0}")
    private int maxValorPorBulto;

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
        return router.paisesCubiertos();
    }

    /**
     * Cotiza el envío a {@code country} para las líneas dadas. El bulto (peso, medidas del paquete y
     * batería) se arma con {@link ParcelAggregator}, el mismo que usa el cobro del pedido, para que la
     * vista previa del checkout y el importe cobrado no puedan divergir.
     */
    public ShippingQuote quote(String country, List<Line> lines) {
        List<ProductEntity> productos = new ArrayList<>();
        ParcelAggregator parcel = agregar(lines, productos);
        List<FulfillmentProvider.ParcelSpec> bultos = parcel.bultos(topes());
        if (parcel.admiteDivision(topes())) {
            // Carrito con mercancía con batería y sin ella: además del envío junto se ofrece el dividido.
            return router.cotizarMixto(country, bultos, parcel.bultosPorClase(topes()), productos);
        }
        return cotizaConProductos(country, bultos, productos);
    }

    /** Los topes por bulto con que se reparte para cotizar (los mismos que usa el cobro del pedido). */
    public ParcelAggregator.Topes topes() {
        return new ParcelAggregator.Topes(maxPesoPorBulto, maxValorPorBulto, divisorVolumetrico);
    }

    /**
     * Los bultos con que se cotiza un carrito: 2 kg como máximo cada uno, y cada uno con su tarifa (es lo que
     * se emite y lo que se cobra).
     */
    public List<FulfillmentProvider.ParcelSpec> bultosDe(List<Line> lines) {
        return bultosDe(lines, new ArrayList<>());
    }

    /**
     * Los bultos de un carrito para el plan que se cobra: el JUNTO de siempre o el DIVIDIDO por clase (primero
     * los generales, luego los de batería), que es el que emite la guía.
     */
    public List<FulfillmentProvider.ParcelSpec> bultosDe(List<Line> lines, boolean dividido) {
        ParcelAggregator parcel = agregar(lines, new ArrayList<>());
        return dividido ? parcel.bultosPorClase(topes()).todos() : parcel.bultos(topes());
    }

    private List<FulfillmentProvider.ParcelSpec> bultosDe(List<Line> lines, List<ProductEntity> productos) {
        return agregar(lines, productos).bultos(topes());
    }

    private ParcelAggregator agregar(List<Line> lines, List<ProductEntity> productos) {
        ParcelAggregator parcel = new ParcelAggregator();
        // Los productos del carrito se guardan además de pesarlos: desde que hay dos transportistas, QUÉ
        // se envía decide QUIÉN puede llevarlo. La línea de ropa de YunExpress solo admite textil, así
        // que sin esta lista se ofrecerían formas de envío que el transportista rechaza al despachar.
        if (lines != null) {
            for (Line line : lines) {
                ProductEntity product = productRepository.findById(line.productId()).orElse(null);
                if (product != null) {
                    productos.add(product);
                    parcel.add(product, variantOf(product, line.variantId()), line.quantity(), line.unitValueCents());
                } else {
                    parcel.addUnknown(line.quantity());
                }
            }
        }
        return parcel;
    }

    /** Cotiza ESOS bultos (el reparto final, tras el tope de valor declarado) para las líneas del carrito. */
    public ShippingQuote cotizaBultos(String country, List<FulfillmentProvider.ParcelSpec> bultos, List<Line> lines) {
        List<ProductEntity> productos = new ArrayList<>();
        if (lines != null) {
            for (Line line : lines) {
                productRepository.findById(line.productId()).ifPresent(productos::add);
            }
        }
        return cotizaConProductos(country, bultos, productos);
    }

    /**
     * Recotiza el plan DIVIDIDO con esos bultos (ya repartidos por clase): lo que hace el cobro cuando el tope
     * de valor declarado parte un bulto. Se ofrecen solo las opciones combinadas; el junto no pinta aquí.
     */
    public ShippingQuote cotizaBultosDivididos(String country, List<FulfillmentProvider.ParcelSpec> bultos,
            List<Line> lines) {
        List<ProductEntity> productos = new ArrayList<>();
        if (lines != null) {
            for (Line line : lines) {
                productRepository.findById(line.productId()).ifPresent(productos::add);
            }
        }
        return router.cotizarMixto(country, null, ParcelAggregator.PorClase.de(bultos), productos);
    }

    private ShippingQuote cotizaConProductos(String country, List<FulfillmentProvider.ParcelSpec> bultos,
            List<ProductEntity> productos) {
        return bultos.size() == 1
                ? router.cotizar(country, bultos.get(0), productos)
                : router.cotizarBultos(country, bultos, productos);
    }

    /** La variante seleccionada de la línea, o {@code null} si el producto no tiene variantes. */
    private ProductVariantEntity variantOf(ProductEntity product, UUID variantId) {
        if (variantId == null || product.getVariants() == null) {
            return null;
        }
        return product.getVariants().stream().filter(v -> variantId.equals(v.getId())).findFirst().orElse(null);
    }
}
