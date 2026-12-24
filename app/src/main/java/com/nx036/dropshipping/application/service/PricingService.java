package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.application.service.MarginService.PriceWithMargin;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.infrastructure.cache.CacheConfig;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.infrastructure.persistence.entity.ProductPriceTierEntity;
import com.nx036.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Canonical pricing pipeline:
 *
 * <pre>
 *   supplierPrice (in product.currency, e.g. CNY)
 *      → costUsd        (CurrencyRateService.toUsd)
 *      → retailUsd      (MarginService.apply: rule-resolved markup)
 *      → displayPrice   (CurrencyRateService.usdToDisplay: convert to user's currency via X-Currency header)
 * </pre>
 *
 * Stripe always charges in USD using {@code retailUsd}; the display number is purely
 * presentational on the store / partner API.
 */
@Service
@RequiredArgsConstructor
public class PricingService {

    private final CurrencyRateService currencyService;
    /** Rebajas vigentes: el precio de escaparate sale ya descontado. */
    private final PromotionService promotionService;
    private final MarginService marginService;
    /** Solo para saber si el destino del comprador cobra derecho por artículo. */
    private final CustomsValuationService customsValuation;
    /** Importe global de etiquetado y reempaquetado; el del producto, si lo tiene, manda sobre él. */
    private final WarehouseServiceSettingService servicioDeAlmacen;

    private static final BigDecimal CIEN = new BigDecimal("100");

    /**
     * El precio de una CANTIDAD concreta: aplica el tramo por cantidad que le toca (23-sep-2026).
     *
     * <p>Hasta esta fecha la tabla de cantidades de la ficha era pura decoracion. Anunciaba «1000+ ->
     * 5,14 EUR», el cliente metia mil unidades en la cesta y se le cobraban 5,78 EUR cada una, porque
     * ni la cesta, ni la vista previa, ni el pedido consultaban los tramos. La promesa que hace vender
     * mas unidades no se cumplia en la unica pantalla donde importa: la del pago.
     *
     * <p><b>El tramo se aplica como PROPORCION sobre el precio de la variante, no como importe
     * absoluto.</b> Los tramos son del PRODUCTO —las 19.568 filas del catalogo tienen la variante a
     * nulo— mientras que cada variante tiene su propio coste, y en 713 productos hay una variante mas
     * cara que el primer tramo, hasta 300 CNY por encima. Cobrar a esa variante el importe literal del
     * tramo seria venderla por debajo de coste justo en los pedidos grandes, que es donde mas duele.
     * Con la proporcion, el descuento por volumen que declara el proveedor se respeta y el sobreprecio
     * de la variante tambien.
     *
     * <p>La proporcion se mide contra el PRIMER tramo, que es el precio de una unidad. Asi el tramo
     * inicial vale exactamente lo mismo que el precio de portada —factor 1— y la tabla de cantidades
     * deja de contradecir a la cifra grande de la ficha, cosa que hoy hace en esos mismos 713.
     *
     * @param quantity unidades de ESTE producto en todo el pedido, no solo en esta linea: el pedido
     *                 minimo ya se cuenta asi, y a quien se lleva cien unidades repartidas en dos
     *                 tallas hay que hacerle el mismo precio que a quien se lleva cien de una.
     */
    public PricedAmount priceFor(ProductEntity product, ProductVariantEntity variant, int quantity,
            List<ProductPriceTierEntity> tiers) {
        BigDecimal factor = factorDelTramo(tiers, quantity);
        ProductPriceTierEntity aplicable = tramoAplicable(tiers, quantity);
        // El recargo del tramo manda sobre el del producto; nulo = el tramo no tiene uno propio.
        //
        // PORCENTAJE desde el 25-sep-2026, igual que el margen interno: como importe fijo no seguía al
        // coste del proveedor, así que al subir el coste el recargo se quedaba donde estaba y había que
        // rehacerlo a mano producto a producto.
        BigDecimal recargoDelTramo = aplicable != null ? aplicable.getSurchargePct() : null;
        // LA REBAJA ALCANZA TAMBIÉN AL MAYOREO (27-sep-2026, corrección del titular).
        //
        // El 25-sep se decidió lo contrario —«el descuento es del precio unitario, no del de mayoreo»—
        // y la consecuencia se vio en pantalla: con una campaña del 30 % activa, una ficha de botas
        // mostraba 7,40 € para 1-99 unidades y 10,32 € para 100-299. Comprar más salía más caro, que
        // es exactamente lo contrario de lo que promete una tabla de cantidades.
        //
        // El ahorro que concede el proveedor por volumen (35 → 34 → 32 CNY) no da para compensar un 30
        // %, así que la regla anterior solo se sostenía sin campañas. Ahora los tres tramos se componen
        // igual y la escalera vuelve a bajar.
        //
        // `esPrecioDeMayoreo` SIGUE en pie y la usan el checkout y el pedido: los CUPONES y el
        // descuento de referido continúan sin aplicarse a una línea de mayoreo. Son otra cosa —se
        // aplican al pedido entero, no al precio de la ficha— y esa exclusión no la tocó el titular.

        // Sin descuento que aplicar Y sin recargo propio no hay nada que cambiar.
        //
        // Las dos condiciones, y la segunda faltaba: `factorDelTramo` devuelve nulo cuando el tramo
        // ES el primero —no hay proporcion que medir contra si mismo— y por ahi se salia al precio
        // normal, que usa el recargo del PRODUCTO. Resultado: un recargo escrito para 1-9 unidades
        // se guardaba en `product_price_tier.surcharge_pct` y no se cobraba nunca, sin un solo
        // error. Y el primer tramo lo tienen TODOS los productos, asi que era justo el caso mas
        // comun del cambio del 23-sep-2026.
        if (factor == null && recargoDelTramo == null) {
            return priceFor(product, variant);
        }
        ProductVariantEntity effective = variant != null ? variant : representativeVariant(product);
        BigDecimal base = effective != null && effective.getPrice() != null
                ? effective.getPrice()
                : product.getBasePrice();
        if (base == null) {
            return priceFor(product, variant);
        }
        // Sin proporcion se cobra la base tal cual: el primer escalon no descuenta nada, pero su
        // recargo si cuenta.
        BigDecimal proporcion = factor != null ? factor : BigDecimal.ONE;
        return priceForSupplierAmount(product, effective, base.multiply(proporcion), recargoDelTramo);
    }

    /**
     * Si esta cantidad se esta cobrando a precio de MAYOREO, es decir, con un escalon de la tabla de
     * cantidades que no es el primero.
     *
     * <p><b>Por qué existe (regla del titular, 25-sep-2026):</b> las rebajas y los cupones son del
     * precio unitario. El precio de mayoreo ya ES el descuento —lo concede el proveedor por volumen— y
     * encadenar encima una promoción del escaparate descuenta dos veces sobre el mismo margen, que en
     * los tramos altos es justo el más estrecho. Un −30 % sobre el tramo de 1.000 unidades no es una
     * campaña: es vender por debajo de coste mil veces.
     *
     * <p>El PRIMER escalón no cuenta como mayoreo: vale exactamente lo mismo que la cifra grande de la
     * ficha —factor 1— y es el precio por unidad de toda la vida. Ahí la rebaja se aplica igual que
     * siempre, que es lo que sostiene las campañas del escaparate.
     *
     * <p>Basta con que el escalón aplicado no sea el primero, sin mirar si de verdad baja el precio: un
     * tramo que solo cambia el recargo sigue siendo una venta al por mayor, y la regla se escribió sobre
     * la tabla de cantidades, no sobre la proporción.
     */
    /**
     * Si esta cantidad de este producto se cobra a precio de mayoreo.
     *
     * <p>Lo necesitan el checkout y el pedido para dejar las líneas de mayoreo FUERA del alcance de los
     * cupones y del descuento de referido. La rebaja automática se corta antes, dentro del propio
     * cálculo del precio; estos dos no, porque se aplican al pedido entero y no a un precio suelto.
     */
    public boolean esPrecioDeMayoreo(List<ProductPriceTierEntity> tiers, int quantity) {
        return esMayoreo(tiers, tramoAplicable(tiers, quantity));
    }

    private boolean esMayoreo(List<ProductPriceTierEntity> tiers, ProductPriceTierEntity aplicable) {
        if (aplicable == null || tiers == null || tiers.isEmpty()) {
            return false;
        }
        ProductPriceTierEntity primero = tiers.stream().min(Comparator.comparingInt(ProductPriceTierEntity::getMinQty))
                .orElse(null);
        return primero != null && aplicable != primero;
    }

    /**
     * Cuanto multiplica al precio el tramo que corresponde a esta cantidad, o nulo si no hay descuento
     * que aplicar (sin tramos, cantidad en el primer escalon, o datos que no permiten dividir).
     */
    private BigDecimal factorDelTramo(List<ProductPriceTierEntity> tiers, int quantity) {
        ProductPriceTierEntity tramo = tramoAplicable(tiers, quantity);
        if (tramo == null || tramo.getUnitPrice() == null) {
            return null;
        }
        ProductPriceTierEntity primero = tiers.stream().min(Comparator.comparingInt(ProductPriceTierEntity::getMinQty))
                .orElse(null);
        // Sin un primer tramo utilizable no hay contra que medir la proporcion. Se deja el precio como
        // esta en vez de inventar una referencia: un factor mal calculado se cobra.
        if (primero == null || primero.getUnitPrice() == null || primero.getUnitPrice().signum() <= 0) {
            return null;
        }
        if (tramo == primero) {
            return null;
        }
        return tramo.getUnitPrice().divide(primero.getUnitPrice(), 10, RoundingMode.HALF_UP);
    }

    /**
     * El tramo cuyo rango [minQty, maxQty] contiene la cantidad.
     *
     * <p>Gana el de mayor minQty de los que la cantidad alcanza: son escalones «a partir de N», no
     * franjas sueltas, y el proveedor no siempre cierra el maximo del ultimo.
     */
    private ProductPriceTierEntity tramoAplicable(List<ProductPriceTierEntity> tiers, int quantity) {
        if (tiers == null || tiers.isEmpty()) {
            return null;
        }
        ProductPriceTierEntity mejor = null;
        for (ProductPriceTierEntity t : tiers) {
            Integer max = t.getMaxQty();
            boolean cabe = quantity >= t.getMinQty() && (max == null || quantity <= max);
            if (cabe && (mejor == null || t.getMinQty() > mejor.getMinQty())) {
                mejor = t;
            }
        }
        return mejor;
    }

    public PricedAmount priceFor(ProductEntity product, ProductVariantEntity variant) {
        // DROP-629: the product's headline price must be traceable to a real, purchasable
        // variant — not the disconnected base_price. When no specific variant is requested
        // (catalog list / detail headline) and the product has active variants, derive the
        // price from the representative (cheapest active) variant. A single-variant product
        // therefore prices exactly as its variant (delta 0%), and multi-variant products show
        // the "from" price that the customer can actually pay.
        if (product == null) {
            // representativeVariant ya contempla que el producto falte y devuelve null, pero tres líneas
            // más abajo se leía product.getBasePrice() sin comprobarlo. Sin producto no hay nada que
            // tarificar: se devuelve el mismo "sin precio" que un producto sin base_price, que las vistas
            // ya saben pintar (nunca 0, que se leería como gratis).
            return unpriced();
        }
        ProductVariantEntity effective = variant != null ? variant : representativeVariant(product);
        BigDecimal supplierAmount = effective != null && effective.getPrice() != null
                ? effective.getPrice()
                : product.getBasePrice();
        return priceForSupplierAmount(product, effective, supplierAmount, null);
    }

    /**
     * Tarifica un importe de proveedor concreto con las reglas del producto: el margen se aplica sobre el
     * COSTE COMPLETO del proveedor —base + IVA chino + porte—, no solo sobre la base.
     *
     * <p>Existe para que los tramos por cantidad pasen por AQUÍ y no por su propia cuenta. Los tramos
     * calculaban coste → USD → margen y se quedaban ahí, sin IVA ni envío: la ficha anunciaba «2+ →
     * 1,99 $» y al pagar se cobraban 3,57 $ por unidad. Con una sola fórmula, lo que se enseña y lo que
     * se cobra no pueden separarse otra vez.
     *
     * <p><b>Sobre qué se aplica el margen (25-ago-2026).</b> Hasta esta fecha el margen gravaba solo la
     * base y el IVA y el porte se sumaban en crudo, de modo que dos tercios del desembolso real —el porte
     * de 16 CNY pesa más que muchos artículos— viajaban sin un céntimo de margen. Ahora el porcentaje se
     * aplica al desembolso entero: {@code (base + IVA + porte) × (1 + margen)}. Se implementa como un
     * FACTOR derivado de {@code retail / coste} en vez de releer el porcentaje, para que un margen de tipo
     * FIXED —que suma dólares en vez de multiplicar— reparta su parte proporcional igual que uno
     * porcentual, sin una segunda rama que mantener.
     */
    public PricedAmount priceForSupplierAmount(ProductEntity product, ProductVariantEntity effective,
            BigDecimal supplierAmount) {
        return priceForSupplierAmount(product, effective, supplierAmount, null);
    }

    /**
     * Lo mismo, con el porcentaje propio de un TRAMO concreto.
     *
     * <p><b>MANDA EL PORCENTAJE MÁS INMEDIATO</b> (28-sep-2026, regla del titular). Si el tramo trae
     * el suyo, ese es EL porcentaje de ese tramo y sustituye a los del producto —margen interno y
     * recargo—; no se acumula a ellos. «En los rangos no es la suma de los dos porcentajes, es el que
     * yo aplique.»
     *
     * <p>Antes se sumaba, y el resultado era del revés: una ficha con el margen interno al 300 % y un
     * tramo escrito al 200 % cobraba los dos, y el tramo de 300 unidades salía a 19,69 € cuando una
     * sola costaba 14,82 €. Escribir un porcentaje MENOR encarecía el precio.
     *
     * <p>{@code porcentajeDelTramo} nulo significa «este tramo no declara el suyo», y entonces se
     * heredan los del producto. Nulo y cero son cosas distintas a propósito: cero es un porcentaje de
     * cero que alguien ha escrito, y tiene que poder escribirse.
     *
     * <p>El envío y las bolsas de subvención NO se tocan: esos escalan con el bulto y siguen siendo
     * uno por producto.
     */
    public PricedAmount priceForSupplierAmount(ProductEntity product, ProductVariantEntity effective,
            BigDecimal supplierAmount, BigDecimal porcentajeDelTramo) {
        if (product == null) {
            return unpriced();
        }
        String sourceCurrency = product.getCurrency() != null ? product.getCurrency() : "CNY";
        BigDecimal costUsd = supplierAmount != null ? currencyService.toUsd(supplierAmount, sourceCurrency) : null;
        PriceWithMargin withMargin = marginService.apply(costUsd, product, effective);
        BigDecimal retailBaseUsd = withMargin.retailUsd();
        // Lo que se le debe al PROVEEDOR, sin margen. Se conserva porque son dos cosas distintas de las que
        // dependen cálculos distintos: la subvención por porte repetido devuelve el porte que de verdad no
        // se gasta (estos 16 CNY), mientras que el cliente paga ese porte ya con margen.
        // MARGEN INTERNO (25-sep-2026): lo que antes viajaba como «IVA chino» y nunca lo fue.
        //
        // Valía siempre el 50 % exacto de la base —el IVA de China es el 13 %—, o sea que era margen
        // nuestro con el nombre de otra cosa, y guardado como importe fijo en yuanes: al cambiar el
        // coste del proveedor había que rehacerlo a mano o se quedaba desfasado en silencio. Ahora es
        // un PORCENTAJE sobre el coste, así que sigue al coste sin que nadie lo toque.
        //
        // Se calcula sobre `costUsd`, que es el importe que se está tarificando: con la tabla de
        // cantidades, eso significa que el margen baja con el tramo en la misma proporción que el
        // coste, que es justo lo que se espera de un porcentaje.
        //
        // Nulo aporta CERO, exactamente igual que aportaba el importe nulo de antes. No se inventa un
        // porcentaje por defecto: eso encarecería en silencio cualquier producto al que le falte el
        // dato, y la regla de este cambio es que renombrar un concepto no mueva el precio de nadie. La
        // carga masiva exige el campo, así que un producto real siempre lo trae.
        // MANDA EL PORCENTAJE MÁS INMEDIATO: el del tramo sustituye al del producto, no se suma.
        BigDecimal margenPct = porcentajeDelTramo != null ? porcentajeDelTramo : product.getMargenInternoPct();
        BigDecimal margenInternoBaseUsd = costUsd != null && margenPct != null && margenPct.signum() != 0
                ? costUsd.multiply(margenPct).divide(CIEN, 10, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        // El envío de la VARIANTE manda sobre el del producto (23-sep-2026).
        //
        // El envío nacional chino se calcula por tramos de PESO, y en una misma ficha una talla
        // pesa 800 g y otra 1,2 kg: 10 CNY y 16. Con un único importe por producto había que
        // elegir entre cobrar de menos en la pesada o de más en la ligera.
        //
        // Mismo criterio que el recargo del tramo, y por el mismo motivo: nulo = esta variante no
        // declara envío propio y hereda el del producto. Las 225.959 variantes ya cargadas tienen
        // la columna vacía, así que tratar el nulo como cero las pondría a portes gratis.
        BigDecimal envioCny = effective != null && effective.getShippingCny() != null
                ? effective.getShippingCny()
                : product.getShippingCny();
        BigDecimal supplierShippingUsd = envioCny != null
                ? currencyService.toUsd(envioCny, sourceCurrency)
                : BigDecimal.ZERO;
        // RECARGO, en PORCENTAJE sobre el coste del proveedor (25-sep-2026). Lo fija el admin y se suma
        // al precio de venta tal cual, SIN margen: es un cargo directo que él decide, no un coste de
        // proveedor. Por eso NO se multiplica por marginFactor, al revés que la base y el envío.
        //
        // Antes era un importe fijo en yuanes y no seguía al coste: si el proveedor subía el precio, el
        // recargo se quedaba donde estaba y había que rehacerlo a mano producto a producto, o se
        // desfasaba en silencio. Mismo arreglo que se le hizo al margen interno.
        //
        // EL RECARGO DEL TRAMO MANDA SOBRE TODO LO DEMÁS, que es lo que pidió el titular: si el tramo
        // declara el suyo, se aplica ese y no se mira nada más; si no declara nada —nulo—, se hereda el
        // global del producto. Nulo y cero no son lo mismo, y confundirlos pondría a cero los 3.240
        // tramos que hoy heredan.
        //
        // Se calcula sobre `costUsd`, el importe que se está tarificando, así que con la tabla de
        // cantidades el recargo baja con el tramo en la misma proporción que el coste. Nulo aporta CERO:
        // no se inventa un porcentaje por defecto, que encarecería en silencio lo que no traiga el dato.
        // Y el recargo del producto tampoco se suma cuando el tramo trae su porcentaje: ese es EL
        // porcentaje del tramo, no uno más que se acumula a los de arriba.
        BigDecimal surchargePct = porcentajeDelTramo != null ? BigDecimal.ZERO : product.getSurchargePct();
        BigDecimal surchargeUsd = costUsd != null && surchargePct != null && surchargePct.signum() != 0
                ? costUsd.multiply(surchargePct).divide(CIEN, 10, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        // Bolsas de subvención (1-sep-2026): igual que el recargo, se suman al precio de venta SIN margen.
        // El cliente las paga aquí y se le descuentan después del envío y del arancel del pedido, que es
        // lo que permite anunciar el envío cubierto sin regalar margen.
        BigDecimal shippingUserUsd = product.getShippingUserCny() != null && product.getShippingUserCny().signum() > 0
                ? currencyService.toUsd(product.getShippingUserCny(), sourceCurrency)
                : BigDecimal.ZERO;
        // La bolsa de ARANCEL solo se cobra donde hay un arancel del que descontarla.
        //
        // El subsidio de arancel no es un descuento: es un importe que el comprador PAGA por adelantado y
        // que luego se le descuenta del derecho de aduana de su pedido. En los destinos que no cobran
        // derecho por artículo —Latinoamérica, Estados Unidos y los otros cincuenta y nueve países con el
        // importe a cero en `country_customs_rule`— no hay nada que descontar, así que cobrarlo era cobrar
        // de más por un concepto que ese comprador no llega a pagar nunca. Los veintisiete de la Unión
        // Europea sí lo llevan (5 EUR por línea de declaración: 3 de derecho y 2 de tasa de gestión) y ahí se cobra
        // íntegro. Lo que sobre tras pagar el arancel real del pedido vuelve al comprador como descuento
        // (CheckoutTotalsService, 19-dic-2026).
        //
        // El país es el del COMPRADOR, no el del envío: es la misma regla que ya gobierna el margen.
        // Sin país conocido no se cobra, por el mismo criterio que el resto de esta zona —un dato que falta
        // no encarece a nadie—; en cuanto se resuelve el país, el precio ya lo refleja.
        //
        // Se consulta por producto, de ahí que la lectura esté cacheada: sin eso, un listado de veinticuatro
        // fichas serían veinticuatro consultas.
        //
        // El importe está en EUROS, no en la moneda del producto (v198, 13-dic-2026): cubre un cargo fijo
        // en euros, y en yuanes lo que cubría cambiaba con el tipo de cambio.
        // LA MISMA condición con la que ProductSubsidyService cuenta la bolsa del arancel: si no coincidieran, el
        // comprador pagaría en el precio una bolsa que el checkout no descuenta, o al revés.
        boolean elDestinoCobraArancel = customsValuation.perArticleFeeUsdCents(PricingCountryHolder.get()) > 0;
        BigDecimal dutyUserUsd = elDestinoCobraArancel && product.getDutyUserEur() != null
                && product.getDutyUserEur().signum() > 0
                        ? currencyService.toUsd(product.getDutyUserEur(), ProductSubsidyService.MONEDA_DEL_ARANCEL)
                        : BigDecimal.ZERO;
        // SERVICIOS DE ALMACÉN (27-nov-2026): etiquetado y reempaquetado de YunExpress. Importe fijo en CNY
        // por unidad vendida: el del PRODUCTO manda si lo tiene (nulo = hereda el global; cero es un cero
        // propio). Como el recargo, se suman SIN factor de margen —es lo que cobra el almacén— y no los
        // escala el tramo de cantidad: valen lo mismo en todos los tramos, porque se pagan por unidad.
        WarehouseServiceSettingService.Importes global = servicioDeAlmacen.importesCny();
        BigDecimal etiquetadoUsd = cnyAUsd(
                importeDeAlmacen(product.getEtiquetadoCny(), global == null ? null : global.etiquetadoCny()));
        BigDecimal reempaquetadoUsd = cnyAUsd(
                importeDeAlmacen(product.getReempaquetadoCny(), global == null ? null : global.reempaquetadoCny()));
        BigDecimal marginFactor = marginFactor(costUsd, retailBaseUsd);
        BigDecimal margenInternoUsd = margenInternoBaseUsd.multiply(marginFactor);
        BigDecimal shippingUsd = supplierShippingUsd.multiply(marginFactor);
        String displayCode = CurrencyHolder.get();
        // Sin precio base (producto sin precio) → todo null (no se puede tarificar); no forzar 0.
        BigDecimal baseUsd = retailBaseUsd;
        // Cada componente se convierte con PRECISIÓN COMPLETA en USD y se redondea a 2 decimales SOLO al
        // pasar a la moneda mostrada (usdToDisplay, HALF_UP). Así un monto exacto de origen sale exacto
        // (30 CNY → ¥30.00). El TOTAL = suma de los componentes YA redondeados en la moneda mostrada, de
        // modo que el desglose SIEMPRE cuadra (base+IVA+envío+recargo = total) en cualquier divisa.
        //
        // EL DESGLOSE SE ABRE EN CINCO LÍNEAS (27-sep-2026, decisión del titular). Hasta hoy el margen
        // comercial venía multiplicado DENTRO de la base, del porte y del margen interno, así que no
        // se veía por ninguna parte: en el vestido de ¥199, la línea «Base» decía 33,67 € cuando al
        // proveedor se le pagan 25,89 €, y los 7,78 € de diferencia eran el margen, invisible.
        //
        // Eso hacía imposible lo que pidió el titular —«de esa línea base partimos para aplicar margen
        // de ganancia y campañas de promociones, no podemos irnos por debajo de esa línea base»—,
        // porque el margen que quería poner ENCIMA del precio base ya estaba DENTRO de él. Poner el
        // suelo en las cuatro líneas dejaba el suelo igual al precio rebajable y ninguna campaña
        // descontaba nada: el escaparate se quedaba sin rebajas en todo el catálogo.
        //
        // Ahora las cuatro primeras líneas van SIN margen —son lo que de verdad cuesta servir el
        // producto— y el margen sale aparte, en su propia línea, encima del precio base:
        //
        //     Base + Envío + Margen interno + Recargo = PRECIO BASE  (el suelo)
        //                                 + Margen de ganancia
        //                                 = precio de venta
        //
        // EL PRECIO FINAL NO SE MUEVE UN CÉNTIMO: `retailUsd` se compone exactamente igual que antes.
        // Lo único que cambia es cómo se reparte en el desglose y dónde queda el suelo.
        BigDecimal margenGananciaUsd = baseUsd == null
                ? BigDecimal.ZERO
                : baseUsd.subtract(costUsd).add(shippingUsd.subtract(supplierShippingUsd))
                        .add(margenInternoUsd.subtract(margenInternoBaseUsd));
        BigDecimal displayBase = currencyService.usdToDisplay(costUsd);
        BigDecimal displayIva = currencyService.usdToDisplay(margenInternoBaseUsd);
        BigDecimal displayShip = currencyService.usdToDisplay(supplierShippingUsd);
        BigDecimal displayMargen = currencyService.usdToDisplay(margenGananciaUsd);
        BigDecimal displaySurcharge = currencyService.usdToDisplay(surchargeUsd);
        BigDecimal displayShippingUser = currencyService.usdToDisplay(shippingUserUsd);
        BigDecimal displayDutyUser = currencyService.usdToDisplay(dutyUserUsd);
        BigDecimal displayEtiquetado = currencyService.usdToDisplay(etiquetadoUsd);
        BigDecimal displayReempaquetado = currencyService.usdToDisplay(reempaquetadoUsd);
        // Cobro canónico en dólares: base, IVA, envío y recargo redondeados al céntimo y sumados. Es la
        // cifra que guarda el pedido y con la que se cobra.
        BigDecimal retailUsd = baseUsd == null
                ? null
                : baseUsd.setScale(2, RoundingMode.HALF_UP).add(margenInternoUsd.setScale(2, RoundingMode.HALF_UP))
                        .add(shippingUsd.setScale(2, RoundingMode.HALF_UP))
                        .add(surchargeUsd.setScale(2, RoundingMode.HALF_UP))
                        .add(shippingUserUsd.setScale(2, RoundingMode.HALF_UP))
                        .add(dutyUserUsd.setScale(2, RoundingMode.HALF_UP))
                        .add(etiquetadoUsd.setScale(2, RoundingMode.HALF_UP))
                        .add(reempaquetadoUsd.setScale(2, RoundingMode.HALF_UP));
        // Y el precio que se ENSEÑA es ese mismo importe convertido, no la suma de los tres componentes
        // convertidos por separado. Parece equivalente y no lo es: componer en euros y componer en
        // dólares dan resultados que difieren en un céntimo, y con eso el escaparate anunciaba 14,79 €
        // mientras el pedido se cobraba a 14,78 €. Derivándolo del canónico, lo que se enseña ES lo que
        // se cobra, en cualquier moneda y sin más cuentas de por medio.
        BigDecimal displayTotal = currencyService.usdToDisplay(retailUsd);
        // Y aquí se cierra el círculo: el desglose tiene que SUMAR ese total, o el administrador ve seis
        // líneas que no dan la cifra de abajo y deja de fiarse de las seis.
        //
        // No se pueden tener las tres cosas a la vez —total igual a lo que se cobra, cada línea redondeada
        // al céntimo, y las líneas sumando el total—: convertir y redondear seis importes por separado
        // deja un residuo de céntimos que no está en ninguna parte. Sumar sin redondear y redondear al
        // final tampoco vale: entonces el total no coincide con las líneas que se enseñan, que es
        // exactamente el problema que se quería evitar.
        //
        // Así que se redondea cada línea y el residuo lo absorbe la BASE, que es la partida mayor: un
        // céntimo sobre el precio del producto no se nota, mientras que colocarlo en el recargo o en una
        // bolsa a cero haría aparecer un «0,01 €» donde el administrador ha escrito 0.
        BigDecimal ivaR = redondea(displayIva);
        BigDecimal shipR = redondea(displayShip);
        BigDecimal surchargeR = redondea(displaySurcharge);
        BigDecimal margenR = redondea(displayMargen);
        BigDecimal shippingUserR = redondea(displayShippingUser);
        BigDecimal dutyUserR = redondea(displayDutyUser);
        BigDecimal etiquetadoR = redondea(displayEtiquetado);
        BigDecimal reempaquetadoR = redondea(displayReempaquetado);
        BigDecimal baseR = displayTotal == null
                ? displayBase
                : displayTotal.setScale(2, RoundingMode.HALF_UP).subtract(ivaR).subtract(shipR).subtract(surchargeR)
                        .subtract(margenR).subtract(shippingUserR).subtract(dutyUserR).subtract(etiquetadoR)
                        .subtract(reempaquetadoR);
        // Rebaja. Se aplica sobre el precio YA compuesto y en la moneda que se enseña, para que el
        // porcentaje anunciado sea el que el cliente ve descontado y no difiera por redondeos.
        // EL SUELO ES EL PRECIO BASE: base + envío + margen interno + recargo, las cuatro líneas que
        // NO llevan margen. Regla del titular del 27-sep-2026: «de esa línea base partimos para aplicar
        // margen de ganancia y campañas de promociones, no podemos irnos por debajo de esa línea base».
        //
        // Así, lo único que una campaña puede llegar a regalar es el MARGEN DE GANANCIA, y por debajo
        // del coste de servir el producto no se baja nunca. De ahí sale la garantía que pidió: ninguna
        // promoción puede dejar una venta a pérdida, y no hace falta validarlo al crearla —una
        // validación mira el catálogo de ese instante y no protege de que después entre un producto
        // con menos margen o suba el coste del proveedor; el suelo protege siempre—.
        //
        // Antes de hoy el suelo era solo la base, y con la base llevando el margen dentro eso permitía
        // que una campaña se comiera el porte del proveedor: ahí sí se vendía a pérdida.
        //
        // Se suma `baseR` y no `displayBase` porque `baseR` es el que absorbe el residuo de céntimos
        // del desglose. Con `displayBase` el suelo no coincidía con las líneas que el administrador ve
        // —medido en pesos colombianos, treinta pesos de diferencia—, y un desglose que no explica el
        // precio que hay debajo es lo que hace que se deje de mirar el desglose.
        BigDecimal floorDisplay = redondea(baseR).add(shipR).add(surchargeR).add(ivaR).add(etiquetadoR)
                .add(reempaquetadoR);
        // REGLA ESTRICTA: las rebajas y promociones son SOLO del escaparate propio (web/app NX036). El
        // canal de integración (Shopify/WooCommerce/API de partners) vende con su propio margen y NUNCA
        // se le aplica un descuento: si un partner revende, la promoción es decisión suya, no nuestra, y
        // regalársela le comería el margen que paga por integrarse. Ver [[price-rule-channel]].
        //
        // (La regla del 25-sep que dejaba el MAYOREO fuera de las rebajas se retiró el 27-sep: producía
        // tramos más caros que el precio unitario en cuanto había campaña. Ver priceFor con tramos.)
        //
        // Y TERCERA REGLA (27-sep-2026, del titular): el porcentaje se calcula sobre el PRECIO BASE DEL
        // PRODUCTO —base + envío + margen interno—, nunca sobre las dos BOLSAS DE SUBVENCIÓN ni sobre
        // el RECARGO.
        //
        // Las bolsas no son margen: son dinero que el comprador adelanta y que se gasta íntegro en el
        // porte y en el arancel de SU pedido. Rebajarlas es cobrar menos de lo que después hay que
        // pagar, y eso no adelgaza el beneficio: lo pone en negativo. Con las 28 fichas que hoy llevan
        // bolsa en preproducción —hasta 40 CNY cada una— una campaña del 30 % se llevaba 12 CNY por
        // unidad vendida de dinero que no era nuestro.
        //
        // EL RECARGO SÍ ENTRA en el importe sobre el que se calcula el porcentaje. Lo fijó el titular
        // por escrito el 27-sep-2026, con la cuenta hecha:
        //
        //     Base            20,00
        //     Envío china      1,00
        //     Margen interno   5,20
        //     Recargo          1,72
        //     -------------------------
        //                     27,92   «precio base al cual aplicar los descuentos, campañas y
        //                              cualquier rebaja»
        //
        // Quien protege al recargo de la campaña es el SUELO, no esta resta: ahí está metido, así que
        // subir el recargo sube el precio aunque la rebaja llegue al tope. Sacarlo de aquí también lo
        // habría protegido, pero entonces el porcentaje se calcularía sobre 26,20 y no sobre los 27,92
        // de la hoja, y el descuento anunciado dejaría de ser el que el titular escribió.
        //
        // Consecuencia que hay que conocer: un tramo con recargo propio puede salir MÁS CARO que el
        // unitario. Es exactamente lo que se pide al escribir un 15 % en el tramo de diez unidades.
        BigDecimal subsidios = shippingUserR.add(dutyUserR);
        BigDecimal rebajable = displayTotal == null ? null : displayTotal.subtract(subsidios);
        PromotionService.Discounted deal = PricingChannelHolder.get() == PriceRuleChannel.STOREFRONT
                ? promotionService.applyAutomatic(product, rebajable, floorDisplay)
                : PromotionService.Discounted.none(rebajable);
        String originalFormatted = null;
        Integer discountPercent = null;
        String promotionName = null;
        BigDecimal originalRetailUsd = retailUsd;
        if (deal.applies()) {
            originalFormatted = currencyService.formatDisplay(displayTotal, displayCode);
            discountPercent = deal.percentOff().intValue();
            promotionName = deal.promotionName();
            displayTotal = deal.finalAmount().add(subsidios);
            // El cobro real también baja: si solo cambiara el escaparate, se anunciaría una rebaja que
            // el cliente no llega a pagar. Se aplica el MISMO porcentaje al importe en dólares en vez
            // de reconvertir desde la moneda mostrada: ida y vuelta por el tipo de cambio introduce un
            // céntimo de deriva, y ahí es donde el precio anunciado deja de coincidir con el cobrado.
            // El factor se mide sobre el TOTAL, bolsas incluidas: son parte de lo que se cobra aunque
            // no se rebajen, y medirlo solo sobre lo rebajable haría bajar el importe en dólares más de
            // lo que baja el precio que se enseña.
            BigDecimal factor = displayTotal.divide(deal.original().add(subsidios), 8, RoundingMode.HALF_UP);
            retailUsd = retailUsd == null ? null : retailUsd.multiply(factor).setScale(2, RoundingMode.HALF_UP);
        }
        // El string formateado lo produce el BACKEND (locale de la moneda en BD); el frontend solo pinta.
        String displayFormatted = currencyService.formatDisplay(displayTotal, displayCode);
        String baseFormatted = currencyService.formatDisplay(baseR, displayCode);
        String margenInternoFormatted = currencyService.formatDisplay(ivaR, displayCode);
        String shippingFormatted = currencyService.formatDisplay(shipR, displayCode);
        String surchargeFormatted = currencyService.formatDisplay(surchargeR, displayCode);
        String shippingUserFormatted = currencyService.formatDisplay(shippingUserR, displayCode);
        String dutyUserFormatted = currencyService.formatDisplay(dutyUserR, displayCode);
        String etiquetadoFormatted = currencyService.formatDisplay(etiquetadoR, displayCode);
        String reempaquetadoFormatted = currencyService.formatDisplay(reempaquetadoR, displayCode);
        // El margen de ganancia, ya como línea propia: es lo ÚNICO que una campaña puede recortar, así
        // que verlo aparte dice de un vistazo cuánto recorrido tiene una rebaja en esta ficha.
        String margenGananciaFormatted = currencyService.formatDisplay(margenR, displayCode);
        // Y EL PRECIO BASE, la suma de las cuatro líneas que no llevan margen. Se envía compuesto desde
        // aquí en vez de dejar que el front sume cuatro cifras: sumar en el cliente es la forma clásica
        // de que el desglose diga una cosa y el cobro otra en cuanto una línea cambie de redondeo.
        String precioBaseFormatted = currencyService.formatDisplay(
                redondea(baseR).add(shipR).add(ivaR).add(surchargeR).add(etiquetadoR).add(reempaquetadoR), displayCode);
        // LA GANANCIA: lo cobrado menos lo que cuesta servirlo. Se compone aquí, que es donde están a
        // la vez el precio ya rebajado, las bolsas y lo que se le paga al proveedor.
        //
        // Con el desglose abierto en cinco líneas, `baseR` y `shipR` YA son lo que se paga en China
        // —sin margen—, así que la cuenta sale de las mismas cifras que el administrador está viendo y
        // no de una conversión aparte. Antes se reconvertían desde USD y podían diferir en un céntimo
        // de las líneas de encima, que es justo lo que hace dudar de un desglose.
        String gananciaFormatted = null;
        if (displayTotal != null && costUsd != null) {
            BigDecimal ganancia = displayTotal.setScale(2, RoundingMode.HALF_UP).subtract(shippingUserR)
                    .subtract(dutyUserR).subtract(redondea(baseR)).subtract(shipR).subtract(etiquetadoR)
                    .subtract(reempaquetadoR);
            gananciaFormatted = currencyService.formatDisplay(ganancia, displayCode);
        }
        return new PricedAmount(costUsd, retailUsd, displayTotal, displayCode, currencyService.symbolOf(displayCode),
                displayFormatted, withMargin.appliedRule() != null ? withMargin.appliedRule().getId() : null,
                withMargin.appliedPercentage(), baseUsd, margenInternoUsd, shippingUsd, baseFormatted,
                margenInternoFormatted, shippingFormatted, surchargeUsd, surchargeFormatted, shippingUserFormatted,
                dutyUserFormatted, originalFormatted, discountPercent, promotionName, originalRetailUsd,
                supplierShippingUsd, gananciaFormatted, margenGananciaFormatted, margenGananciaUsd, precioBaseFormatted,
                etiquetadoFormatted, reempaquetadoFormatted);
    }

    /** Un servicio de almacén (siempre en CNY) a USD; cero no se convierte, como las bolsas de subvención. */
    private BigDecimal cnyAUsd(BigDecimal importeCny) {
        return importeCny.signum() > 0 ? currencyService.toUsd(importeCny, "CNY") : BigDecimal.ZERO;
    }

    /**
     * El importe de un servicio de almacén que se cobra: el propio del producto si lo tiene, y si no el
     * global. Nulo en el producto es «hereda»; cero es un cero propio. Sin ninguno de los dos, cero.
     */
    private static BigDecimal importeDeAlmacen(BigDecimal delProducto, BigDecimal global) {
        if (delProducto != null) {
            return delProducto;
        }
        return global != null ? global : BigDecimal.ZERO;
    }

    /**
     * Cuánto multiplica el margen al coste, para repartirlo también sobre el IVA y el porte del proveedor.
     *
     * <p>Sin coste no hay proporción que calcular —dividir daría ArithmeticException— así que se devuelve
     * 1: el IVA y el porte se cobran tal cual. Es el caso del producto sin precio, que no se tarifica.
     */
    private static BigDecimal marginFactor(BigDecimal costUsd, BigDecimal retailBaseUsd) {
        if (costUsd == null || costUsd.signum() <= 0 || retailBaseUsd == null) {
            return BigDecimal.ONE;
        }
        return retailBaseUsd.divide(costUsd, 8, RoundingMode.HALF_UP);
    }

    /** Cero cuando falta el importe: sumar null en una cadena de BigDecimal revienta con NullPointerException. */
    private static BigDecimal nvl(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /** Resultado "no se puede tarificar": todos los importes a null, nunca 0. */
    /**
     * Un precio que ya se resolvió antes y solo hay que enseñar.
     *
     * <p>Lo usa el historial de visitas: el importe se calculó cuando la persona abrió la ficha y se guardó
     * entonces, así que al listar no se vuelve a pasar por la conversión de divisa, el margen, el IVA, el
     * envío, las bolsas de subvención y el recargo. Solo se rellena lo que se pinta; el desglose para el
     * administrador no se guarda porque el historial no lo enseña.
     */
    public PricedAmount precioYaVisto(BigDecimal importe, String moneda, String formateado) {
        String codigo = moneda != null ? moneda : CurrencyHolder.get();
        return new PricedAmount(null, null, importe, codigo, currencyService.symbolOf(codigo), formateado, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null);
    }

    private PricedAmount unpriced() {
        String displayCode = CurrencyHolder.get();
        return new PricedAmount(null, null, null, displayCode, currencyService.symbolOf(displayCode), null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null);
    }

    /** Un importe de la moneda mostrada al céntimo. Nulo cuenta como cero: no hay línea que enseñar. */
    private static BigDecimal redondea(BigDecimal importe) {
        return importe == null ? BigDecimal.ZERO.setScale(2) : importe.setScale(2, RoundingMode.HALF_UP);
    }

    /** null → 0 (para sumar componentes de desglose cuando IVA/envío son 0 y la conversión devuelve null). */
    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /**
     * El precio de cabecera de un producto, CACHEADO.
     *
     * <p>La cache `pricing` existia desde el principio —esta configurada y se invalida en cinco
     * sitios— y <b>nadie escribia nunca en ella</b>. El diseno estaba pensado y quedo sin conectar.
     *
     * <p>Lo que cuesta no conectarla: el filtro de precio del escaparate no se puede resolver en SQL
     * —el numero que se ve sale de coste → margen → recargo → subvenciones → divisa, y la base solo
     * guarda el coste en CNY— asi que se barren hasta 5.000 productos y se tarifican en memoria. Sin
     * cache, <b>cada valor distinto de {@code maxPrice} vuelve a pagar el barrido entero</b>: medido
     * en preproduccion con 11.963 referencias, de 21 a 27 s en frio contra 0,9 s sin filtro. Y como
     * cada tope de precio es una clave nueva de la cache de LISTADO, en la practica casi nadie
     * acertaba con una ya calentada.
     *
     * <p>La clave es el PRODUCTO, no el filtro, que es justo lo que arregla eso: el segundo tope de
     * precio ya encuentra tarificados los mismos productos que calculo el primero.
     *
     * <p>Lleva en la clave todo lo que cambia el numero: la divisa que se muestra, el PAIS —de el
     * depende si se cobra la bolsa de arancel— y el canal, que decide que promocion se aplica, y el cliente (app o web), que tambien la decide.
     * Dejarse cualquiera de ellos serviria el precio de un contexto en otro.
     */
    @Cacheable(value = CacheConfig.CACHE_PRICING_AMOUNT, key = CLAVE_DE_PRECIO, condition = CON_PRODUCTO)
    public PricedAmount priceFor(ProductEntity product) {
        return priceFor(product, null);
    }

    /**
     * La clave de la caché de precios: producto, divisa, país, canal y cliente (app o web, porque una promoción puede ir solo a uno). UNA sola, compartida por quien
     * lee y por quien reescribe — si divergieran, el precalentado escribiría entradas que no lee nadie,
     * que es justo lo que pasó dos veces el 22-oct-2026 por motivos distintos.
     */
    // Cada nombre de clase, entero en su línea: partido no lo encuentra quien mueva la clase.
    static final String CLAVE_DE_PRECIO = "#product.id + ':' + T(com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder).get()"
            + " + ':' + T(com.nx036.dropshipping.common.application.service.PricingCountryHolder).get()"
            + " + ':' + T(com.nx036.dropshipping.common.application.service.PricingChannelHolder).get()"
            + " + ':' + T(com.nx036.dropshipping.common.application.service.ClienteDeLaPeticion).clave()";
    static final String CON_PRODUCTO = "#product != null && #product.id != null";

    /**
     * Calcula el precio SIEMPRE y lo deja en la caché, aunque ya estuviera.
     *
     * <p>Es el que usa el precalentado, y la diferencia con {@link #priceFor(ProductEntity)} es la que
     * importa: {@code @Cacheable} devuelve lo guardado SIN reescribirlo, así que repasar una entrada no
     * la rejuvenece y su caducidad sigue contando desde la primera escritura. Medido en preproducción:
     * tarificar el catálogo entero lleva unos 8 minutos, más que la vida de la entrada, y al terminar
     * una vuelta lo del principio ya había caducado — 68.000 desalojos por caducidad con la caché a un
     * 7 % de su tamaño. Es el mismo defecto que el precalentado de la portada resolvió en septiembre
     * tirando la entrada antes de pedirla; aquí se resuelve con {@code @CachePut}.
     */
    @CachePut(value = CacheConfig.CACHE_PRICING_AMOUNT, key = CLAVE_DE_PRECIO, condition = CON_PRODUCTO)
    public PricedAmount repriceFor(ProductEntity product) {
        return priceFor(product, null);
    }

    /**
     * DROP-629: representative variant used to price the product headline — the cheapest
     * active variant with a real price. Returns {@code null} (→ fall back to base_price) when
     * there are no priced active variants, or when variants are lazily detached outside a
     * transaction (defensive: pricing is also called from list/search contexts).
     */
    private ProductVariantEntity representativeVariant(ProductEntity product) {
        if (product == null) {
            return null;
        }
        try {
            List<ProductVariantEntity> variants = product.getVariants();
            if (variants == null || variants.isEmpty()) {
                return null;
            }
            return variants.stream()
                    .filter(v -> v != null && v.isActive() && v.getPrice() != null && v.getPrice().signum() > 0)
                    .min(Comparator.comparing(ProductVariantEntity::getPrice)).orElse(null);
        } catch (RuntimeException lazyOutsideTx) {
            return null;
        }
    }

    public BigDecimal convertUsdToDisplay(BigDecimal amountUsd) {
        return currencyService.usdToDisplay(amountUsd);
    }

    public String displayCurrencyCode() {
        return CurrencyHolder.get();
    }

    public String displayCurrencySymbol() {
        return currencyService.symbolOf(CurrencyHolder.get());
    }

    public record PricedAmount(BigDecimal costUsd, BigDecimal retailUsd, BigDecimal displayAmount,
            String displayCurrency, String displaySymbol, String displayFormatted, UUID appliedRuleId,
            BigDecimal appliedMarginPercent,
            // Desglose (solo informativo, para el admin): base con margen + IVA + envío + recargo = total.
            BigDecimal baseRetailUsd, BigDecimal margenInternoUsd, BigDecimal shippingUsd, String baseFormatted,
            String margenInternoFormatted, String shippingFormatted,
            /**
             * Recargo fijo por producto (surcharge_cny, 30-ago-2026). Va en USD ya convertido y con su
             * versión formateada para el admin. NO lleva margen: lo fija el admin por producto/categoría/
             * masivamente y se suma tal cual al precio de venta, como un cargo directo.
             */
            BigDecimal surchargeUsd, String surchargeFormatted,
            /**
             * Las dos bolsas de subvención, ya en la moneda que se enseña. Se editan en CNY —es lo que
             * teclea el admin— pero se muestran convertidas, igual que el recargo: un importe en yuanes
             * junto a euros no se puede comparar de un vistazo.
             */
            String shippingUserFormatted, String dutyUserFormatted,
            // Rebaja. Nulos cuando el producto no está en promoción, que es lo que el escaparate usa
            // para decidir si pinta el precio tachado o solo uno.
            String originalFormatted, Integer discountPercent, String promotionName,
            /**
             * Importe en USD ANTES de la rebaja. Hace falta para comparar descuentos a nivel de pedido:
             * el cupón se mide contra el precio sin rebajar, o compararlo con el ya rebajado acumularía
             * los dos y daría un descuento que nadie ha decidido.
             */
            BigDecimal originalRetailUsd,
            /**
             * El porte del proveedor SIN margen: los 16 CNY de suelo que se le pagan por mandar el bulto
             * al almacén. El cliente paga ese mismo porte con margen encima ({@code shippingUsd}).
             *
             * <p>Lo consume el escaparate para desglosar el porte. Antes servía además para calcular la
             * subvención por porte repetido; esa regla se retiró el 1-sep-2026, cuando el envío y el
             * arancel pasaron a salir de dos importes que el admin asigna al producto.
             */
            BigDecimal supplierShippingUsd,
            /**
             * Lo que queda para la casa en esta venta: lo cobrado menos lo que cuesta servirla.
             *
             * <p>Pedido por el titular el 27-sep-2026. Y se calcula sobre lo que de verdad entra, no
             * sumando «margen interno + recargo»: esa suma ignora la rebaja. En una ficha con campaña
             * del 30 % decía 3,05 € cuando lo que quedaba eran 1,77 €.
             *
             * <pre>
             * ganancia = precio cobrado − bolsas de subvención − coste del proveedor − su porte
             * </pre>
             *
             * <p>Las bolsas se restan porque no son nuestras: el comprador las adelanta y se gastan
             * íntegras en el porte y el arancel de su pedido. SOLO ADMIN.
             */
            String gananciaFormatted,

            /**
             * El MARGEN DE GANANCIA, como línea propia del desglose (27-sep-2026).
             *
             * <p>Hasta hoy venía multiplicado dentro de la base, del porte y del margen interno, y no
             * se veía: en el vestido de ¥199 la línea «Base» decía 33,67 € cuando al proveedor se le
             * pagan 25,89 €. Aparte, dice de un vistazo cuánto recorrido tiene una rebaja en esta
             * ficha, porque es lo ÚNICO que una campaña puede recortar. SOLO ADMIN.
             */
            String margenGananciaFormatted,

            /**
             * El mismo margen de ganancia, en DÓLARES y por unidad, para poder operar con él.
             *
             * <p>Lo usa el cupón: es el tope de lo que puede descontar sin bajar del precio base. La
             * versión formateada sirve para PINTAR y no para sumar —viene con símbolo y separadores
             * del idioma—, y sumar cadenas es como se acaba cobrando otra cosa distinta de la que se
             * enseña.
             */
            BigDecimal margenGananciaUsd,

            /**
             * El PRECIO BASE: base + envío + margen interno + recargo, las cuatro líneas sin margen.
             *
             * <p>Es el SUELO de cualquier rebaja. Se compone en el backend en vez de dejar que el
             * front sume las cuatro cifras, por la misma razón de siempre: sumar en el cliente es
             * como se acaba enseñando un total que no es el que se cobra. SOLO ADMIN.
             */
            String precioBaseFormatted,

            /**
             * Etiquetado y reempaquetado (servicios de almacén, 27-nov-2026): el importe que SE APLICA a
             * este producto —el propio o, si no lo tiene, el global—, ya en la moneda que se enseña. Cada
             * uno es una línea propia del desglose, sin margen ni tramo. SOLO ADMIN.
             */
            String etiquetadoFormatted, String reempaquetadoFormatted) {

        /**
         * Sin los servicios de almacén: la forma que tenía el record antes de la v190, para los usos que
         * no los calculan (historial de visitas, producto sin precio y las pruebas anteriores).
         */
        public PricedAmount(BigDecimal costUsd, BigDecimal retailUsd, BigDecimal displayAmount, String displayCurrency,
                String displaySymbol, String displayFormatted, UUID appliedRuleId, BigDecimal appliedMarginPercent,
                BigDecimal baseRetailUsd, BigDecimal margenInternoUsd, BigDecimal shippingUsd, String baseFormatted,
                String margenInternoFormatted, String shippingFormatted, BigDecimal surchargeUsd,
                String surchargeFormatted, String shippingUserFormatted, String dutyUserFormatted,
                String originalFormatted, Integer discountPercent, String promotionName, BigDecimal originalRetailUsd,
                BigDecimal supplierShippingUsd, String gananciaFormatted, String margenGananciaFormatted,
                BigDecimal margenGananciaUsd, String precioBaseFormatted) {
            this(costUsd, retailUsd, displayAmount, displayCurrency, displaySymbol, displayFormatted, appliedRuleId,
                    appliedMarginPercent, baseRetailUsd, margenInternoUsd, shippingUsd, baseFormatted,
                    margenInternoFormatted, shippingFormatted, surchargeUsd, surchargeFormatted, shippingUserFormatted,
                    dutyUserFormatted, originalFormatted, discountPercent, promotionName, originalRetailUsd,
                    supplierShippingUsd, gananciaFormatted, margenGananciaFormatted, margenGananciaUsd,
                    precioBaseFormatted, null, null);
        }

        /**
         * Precio sin promoción.
         *
         * <p>La mayoría de los usos —y de las pruebas— no se ocupan de rebajas, y obligarles a pasar
         * tres nulos solo añade ruido a cada llamada.
         */
        public PricedAmount(BigDecimal costUsd, BigDecimal retailUsd, BigDecimal displayAmount, String displayCurrency,
                String displaySymbol, String displayFormatted, UUID appliedRuleId, BigDecimal appliedMarginPercent,
                BigDecimal baseRetailUsd, BigDecimal margenInternoUsd, BigDecimal shippingUsd, String baseFormatted,
                String margenInternoFormatted, String shippingFormatted) {
            // Sin promoción ni recargo: los constructores heredados (tests/llamadas previas) no los usan.
            this(costUsd, retailUsd, displayAmount, displayCurrency, displaySymbol, displayFormatted, appliedRuleId,
                    appliedMarginPercent, baseRetailUsd, margenInternoUsd, shippingUsd, baseFormatted,
                    margenInternoFormatted, shippingFormatted, null, null, null, null, null, null, null, null,
                    shippingUsd, null, null, null, null);
        }

        /** ¿Este precio lleva rebaja? Lo pregunta el frontend para tachar el precio anterior. */
        public boolean discounted() {
            return discountPercent != null && discountPercent > 0;
        }
    }
}
