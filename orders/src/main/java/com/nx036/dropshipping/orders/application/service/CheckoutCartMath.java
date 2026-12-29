package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.common.domain.model.SaleTax;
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
    public BigDecimal lineSubtotal(BigDecimal unitUsd, int quantity, SaleTax saleTax, String currency) {
        return orderAmounts.lineSubtotal(unitUsd, quantity, saleTax, currency);
    }

    @Override
    public Simulation simulate(String country, List<Line> lines) {
        CheckoutPreviewService.Preview p = checkoutPreview.compute(country, null,
                lines.stream().map(l -> new CheckoutPreviewService.Line(l.productId(), null, l.quantity())).toList(),
                null);
        CheckoutTotalsService.CheckoutTotals t = p.totals();
        return new Simulation(p.subtotalDisplay(), t.saleTax(), p.estimatedTaxDisplay(), p.totalDisplay(),
                t.customsHandlingCents(), t.shippingBaseCents(), t.shippingSubsidyCents(), t.shippingNetCents(),
                t.customsSubsidyCents(), t.customsNetCents(), t.customs().blocked() || t.customs().deMinimisExceeded());
    }
}
