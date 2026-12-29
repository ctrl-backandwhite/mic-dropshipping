package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.storefront.application.port.CartMath;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/** Las cuentas del escaparate, hechas con el mismo cálculo que el pago. */
@Component
@RequiredArgsConstructor
public class CheckoutCartMath implements CartMath {

    private final CheckoutPreviewService checkoutPreview;
    private final OrderAmounts orderAmounts;

    @Override
    public BigDecimal lineSubtotal(PricedAmount priced, int quantity, String currency) {
        return orderAmounts.lineSubtotal(priced, quantity, currency);
    }

    @Override
    public Simulation simulate(String country, List<Line> lines) {
        CheckoutPreviewService.Preview p = checkoutPreview.compute(country, null,
                lines.stream().map(l -> new CheckoutPreviewService.Line(l.productId(), null, l.quantity())).toList(),
                null);
        CheckoutTotalsService.CheckoutTotals t = p.totals();
        // La guía no enseña descuentos: el subtotal va ya sin el «descuento por tu compra», y el arancel es el que queda
        // tras cubrirlo con ese descuento, para que lo que se ve sume el total.
        return new Simulation(p.subtotalDisplay().subtract(p.purchaseDiscountDisplay()), t.saleTax(),
                p.estimatedTaxDisplay(), p.totalDisplay(), t.customsHandlingCents(), t.shippingBaseCents(),
                t.shippingSubsidyCents(), t.shippingNetCents(), t.customsSubsidyCents(), p.customsDutyDisplay(),
                t.customs().blocked() || t.customs().deMinimisExceeded());
    }
}
