package com.nx036.dropshipping.pricing.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Cuánto dinero hay para abaratarle al cliente el porte y el arancel, y de dónde sale.
 *
 * <p>Sale de dos importes que el admin asigna a cada producto: {@code shipping_user_cny}, en la moneda del
 * producto, y {@code duty_user_eur}, en EUROS FIJOS (v198, 13-dic-2026): cubre el cargo de 5 EUR por partida
 * de la UE, que es fijo y en euros, y en yuanes lo que cubría cambiaba con el tipo de cambio. Hasta el 1-sep-2026 la subvención se calculaba a partir del margen —se
 * devolvía el porte que no se repetía al pedir la segunda unidad, y la ganancia por encima de un suelo
 * de cinco euros en la Unión Europea—, de modo que el envío y el arancel se financiaban con la
 * ganancia del pedido. Ahora no: se cubre exactamente lo que se ha asignado, y el margen no responde
 * de ello.
 *
 * <p><b>Por unidad, no por producto</b> (13-dic-2026, decisión del titular). El subsidio va dentro del
 * precio de CADA unidad, así que la bolsa cuenta el de cada unidad: es lo que el comprador ha pagado. Hasta
 * esa fecha se contaba una vez por producto, y con cinco unidades iguales el comprador pagaba cinco
 * subsidios en el precio y además el envío del bulto menos uno solo: 36,64 EUR por un envío de 14,43 EUR.
 * La bolsa nunca cubre más de lo que cuesta su concepto ({@code CheckoutTotalsService}). Lo que sobra de la
 * del PORTE se queda como ganancia; lo que sobra de la del ARANCEL vuelve al comprador como descuento antes
 * del IVA (19-dic-2026, decisión del titular): la aduana cobra 5 EUR por partida y bulto, no por unidad, y
 * con tres unidades iguales se pagaban 15 EUR para un arancel de 5.
 *
 * <p><b>La bolsa del arancel es lo que de verdad va en los precios</b> (19-dic-2026). {@link PricingService}
 * solo mete ese subsidio en el precio si el país del COMPRADOR cobra el cargo por partida
 * ({@code CustomsValuationService.perArticleFeeUsdCents(país) > 0}, cacheada), y cada unidad lo lleva
 * redondeado al céntimo.
 * La bolsa se cuenta con la misma condición y el mismo redondeo: si no, a un comprador de fuera de la UE
 * que envía a la UE se le descontaba un arancel que no había pagado, y con muchas unidades se perdían
 * céntimos.
 *
 * <p><b>Las dos bolsas son estancas.</b> Lo que sobre de la del porte no cubre arancel, ni al revés.
 * El reparto en cascada tenía sentido cuando la bolsa era una sola y la calculaba el sistema; con dos
 * importes asignados a mano, que uno se cuele en el concepto del otro haría impredecible lo que ve el
 * cliente a partir de lo que se teclea.
 */
@Service
@RequiredArgsConstructor
public class ProductSubsidyService {

    /** El subsidio de arancel se guarda en esta moneda, sea cual sea la del producto. */
    public static final String DUTY_CURRENCY = "EUR";

    private final CurrencyRateService currencyService;
    private final CustomsValuationService customsValuation;

    /** Las dos bolsas, en céntimos de dólar. Nunca negativas. */
    public record Bags(int shippingCents, int dutyCents) {

        /** Sin subvención: el atajo de los llamantes y las pruebas que no la usan. */
        public static final Bags NONE = new Bags(0, 0);
    }

    /** Una línea del carrito o del pedido: qué producto y cuántas unidades. */
    public record Units(ProductEntity product, int quantity) {
    }

    /**
     * Suma las bolsas de las líneas del carrito, con el país del precio de esta petición
     * ({@link PricingCountryHolder}), que es con el que se calcularon los precios de esas líneas.
     *
     * @param lineas las líneas; admite nulas, que se ignoran
     * @return las dos bolsas en céntimos de dólar; nunca {@code null}
     */
    public Bags bagsFor(List<Units> lineas) {
        return bagsFor(lineas, PricingCountryHolder.get());
    }

    /**
     * Suma las bolsas de las líneas del carrito.
     *
     * @param lineas        las líneas; admite nulas, que se ignoran
     * @param paisDelPrecio el país con el que se pusieron los precios (el del comprador, no el del envío)
     * @return las dos bolsas en céntimos de dólar; nunca {@code null}
     */
    public Bags bagsFor(List<Units> lineas, String priceCountry) {
        if (lineas == null || lineas.isEmpty()) {
            return Bags.NONE;
        }
        // La misma condición que PricingService. Se pregunta por el importe (cacheado como Integer, otro bean: pasa
        // por el proxy de la caché); un booleano en esa caché no se puede leer de vuelta de Redis.
        boolean dutyInPrice = customsValuation.perArticleFeeUsdCents(priceCountry) > 0;
        BigDecimal envioUsd = BigDecimal.ZERO;
        long dutyCents = 0;
        for (Units linea : lineas) {
            ProductEntity p = linea != null ? linea.product() : null;
            if (p == null || linea.quantity() <= 0) {
                continue;
            }
            BigDecimal quantity = BigDecimal.valueOf(linea.quantity());
            String sourceCurrency = p.getCurrency() != null ? p.getCurrency() : "CNY";
            envioUsd = envioUsd.add(aUsd(p.getShippingUserCny(), sourceCurrency).multiply(quantity));
            if (dutyInPrice) {
                // Redondeado POR UNIDAD, como lo suma PricingService al precio de cada una.
                dutyCents += (long) centimos(aUsd(p.getDutyUserEur(), DUTY_CURRENCY)) * linea.quantity();
            }
        }
        return new Bags(centimos(envioUsd), Math.toIntExact(dutyCents));
    }

    /**
     * Un importe en la moneda del producto, a dólares.
     *
     * <p>Nulo, cero o negativo cuentan como cero: un importe negativo no es una subvención al revés
     * —que le cobraría al cliente MÁS envío del cotizado—, es un dato mal metido.
     */
    private BigDecimal aUsd(BigDecimal valor, String sourceCurrency) {
        if (valor == null || valor.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal usd = currencyService.toUsd(valor, sourceCurrency);
        return usd != null ? usd : BigDecimal.ZERO;
    }

    /** Un importe en dólares a céntimos, con el redondeo de siempre. */
    private static int centimos(BigDecimal usd) {
        return usd.setScale(2, RoundingMode.HALF_UP).movePointRight(2).intValueExact();
    }
}
