package com.nx036.dropshipping.storefront.application.port;

import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.common.domain.model.SaleTax;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Las cuentas de la cesta que enseña el escaparate. Las hace quien cobra, para que no se enseñe una cosa y se cobre otra. */
public interface CartMath {

    /** El importe de una línea en la divisa que se enseña, con el IVA dentro si le toca y un solo redondeo. */
    BigDecimal lineSubtotal(PricedAmount priced, int quantity, String currency);

    /** Lo que costaría ese carrito enviado a ese país. */
    Simulation simulate(String country, List<Line> lines);

    record Line(UUID productId, int quantity) {
    }

    /** Importes en céntimos de dólar y sin IVA, salvo los que acaban en {@code Display}, que van en la divisa que se enseña. */
    record Simulation(BigDecimal subtotalDisplay, SaleTax saleTax, BigDecimal estimatedTaxDisplay,
            BigDecimal totalDisplay, int customsHandlingCents, int shippingBaseCents, int shippingSubsidyCents,
            int shippingNetCents, int customsSubsidyCents, BigDecimal customsDutyDisplay, boolean customsLimitReached) {
    }
}
