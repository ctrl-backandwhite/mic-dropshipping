package com.nx036.dropshipping.catalog.domain.model;

import com.nx036.dropshipping.common.domain.model.SaleTax;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * El precio de un producto. Lo que acaba en {@code display}/{@code Formatted} y paga el comprador lleva el IVA dentro si
 * {@link #saleTax} lo dice; los importes en dólares y el desglose del administrador van siempre sin IVA.
 */
public record PricedAmount(BigDecimal costUsd, BigDecimal retailUsd, BigDecimal displayAmount, String displayCurrency,
        String displaySymbol, String displayFormatted, UUID appliedRuleId, BigDecimal appliedMarginPercent,
        // Desglose (solo informativo, para el admin): base con margen + IVA + envío + recargo = total.
        BigDecimal baseRetailUsd, BigDecimal internalMarginUsd, BigDecimal shippingUsd, String baseFormatted,
        String internalMarginFormatted, String shippingFormatted,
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
        String profitFormatted,

        /**
         * El MARGEN DE GANANCIA, como línea propia del desglose (27-sep-2026).
         *
         * <p>Hasta hoy venía multiplicado dentro de la base, del porte y del margen interno, y no
         * se veía: en el vestido de ¥199 la línea «Base» decía 33,67 € cuando al proveedor se le
         * pagan 25,89 €. Aparte, dice de un vistazo cuánto recorrido tiene una rebaja en esta
         * ficha, porque es lo ÚNICO que una campaña puede recortar. SOLO ADMIN.
         */
        String profitMarginFormatted,

        /**
         * El mismo margen de ganancia, en DÓLARES y por unidad, para poder operar con él.
         *
         * <p>Lo usa el cupón: es el tope de lo que puede descontar sin bajar del precio base. La
         * versión formateada sirve para PINTAR y no para sumar —viene con símbolo y separadores
         * del idioma—, y sumar cadenas es como se acaba cobrando otra cosa distinta de la que se
         * enseña.
         */
        BigDecimal profitMarginUsd,

        /**
         * El PRECIO BASE: base + envío + margen interno + recargo, las cuatro líneas sin margen.
         *
         * <p>Es el SUELO de cualquier rebaja. Se compone en el backend en vez de dejar que el
         * front sume las cuatro cifras, por la misma razón de siempre: sumar en el cliente es
         * como se acaba enseñando un total que no es el que se cobra. SOLO ADMIN.
         */
        String basePriceFormatted,

        /**
         * Etiquetado y reempaquetado (servicios de almacén, 27-nov-2026): el importe que SE APLICA a
         * este producto —el propio o, si no lo tiene, el global—, ya en la moneda que se enseña. Cada
         * uno es una línea propia del desglose, sin margen ni tramo. SOLO ADMIN.
         */
        String labelingFormatted, String repackagingFormatted,

        /** El IVA de este precio en el país de quien mira. */
        SaleTax saleTax,

        /** Cuánto de lo que se enseña es IVA. Nulo si no va dentro. SOLO ADMIN. */
        String saleTaxFormatted,

        /**
         * El arancel de esta unidad que el subsidio no cubre, en céntimos de dólar y sin IVA. Se cobra aparte; su IVA ya va
         * en {@code displayAmount}.
         */
        int uncoveredDutyCents) {

    /** Sin IVA dentro: el canal de integración y los usos que no lo calculan. */
    public PricedAmount(BigDecimal costUsd, BigDecimal retailUsd, BigDecimal displayAmount, String displayCurrency,
            String displaySymbol, String displayFormatted, UUID appliedRuleId, BigDecimal appliedMarginPercent,
            BigDecimal baseRetailUsd, BigDecimal internalMarginUsd, BigDecimal shippingUsd, String baseFormatted,
            String internalMarginFormatted, String shippingFormatted, BigDecimal surchargeUsd,
            String surchargeFormatted, String shippingUserFormatted, String dutyUserFormatted, String originalFormatted,
            Integer discountPercent, String promotionName, BigDecimal originalRetailUsd, BigDecimal supplierShippingUsd,
            String profitFormatted, String profitMarginFormatted, BigDecimal profitMarginUsd, String basePriceFormatted,
            String labelingFormatted, String repackagingFormatted) {
        this(costUsd, retailUsd, displayAmount, displayCurrency, displaySymbol, displayFormatted, appliedRuleId,
                appliedMarginPercent, baseRetailUsd, internalMarginUsd, shippingUsd, baseFormatted,
                internalMarginFormatted, shippingFormatted, surchargeUsd, surchargeFormatted, shippingUserFormatted,
                dutyUserFormatted, originalFormatted, discountPercent, promotionName, originalRetailUsd,
                supplierShippingUsd, profitFormatted, profitMarginFormatted, profitMarginUsd, basePriceFormatted,
                labelingFormatted, repackagingFormatted, SaleTax.NONE, null, 0);
    }

    /**
     * Sin los servicios de almacén: la forma que tenía el record antes de la v190, para los usos que
     * no los calculan (historial de visitas, producto sin precio y las pruebas anteriores).
     */
    public PricedAmount(BigDecimal costUsd, BigDecimal retailUsd, BigDecimal displayAmount, String displayCurrency,
            String displaySymbol, String displayFormatted, UUID appliedRuleId, BigDecimal appliedMarginPercent,
            BigDecimal baseRetailUsd, BigDecimal internalMarginUsd, BigDecimal shippingUsd, String baseFormatted,
            String internalMarginFormatted, String shippingFormatted, BigDecimal surchargeUsd,
            String surchargeFormatted, String shippingUserFormatted, String dutyUserFormatted, String originalFormatted,
            Integer discountPercent, String promotionName, BigDecimal originalRetailUsd, BigDecimal supplierShippingUsd,
            String profitFormatted, String profitMarginFormatted, BigDecimal profitMarginUsd,
            String basePriceFormatted) {
        this(costUsd, retailUsd, displayAmount, displayCurrency, displaySymbol, displayFormatted, appliedRuleId,
                appliedMarginPercent, baseRetailUsd, internalMarginUsd, shippingUsd, baseFormatted,
                internalMarginFormatted, shippingFormatted, surchargeUsd, surchargeFormatted, shippingUserFormatted,
                dutyUserFormatted, originalFormatted, discountPercent, promotionName, originalRetailUsd,
                supplierShippingUsd, profitFormatted, profitMarginFormatted, profitMarginUsd, basePriceFormatted, null,
                null);
    }

    /**
     * Precio sin promoción.
     *
     * <p>La mayoría de los usos —y de las pruebas— no se ocupan de rebajas, y obligarles a pasar
     * tres nulos solo añade ruido a cada llamada.
     */
    public PricedAmount(BigDecimal costUsd, BigDecimal retailUsd, BigDecimal displayAmount, String displayCurrency,
            String displaySymbol, String displayFormatted, UUID appliedRuleId, BigDecimal appliedMarginPercent,
            BigDecimal baseRetailUsd, BigDecimal internalMarginUsd, BigDecimal shippingUsd, String baseFormatted,
            String internalMarginFormatted, String shippingFormatted) {
        // Sin promoción ni recargo: los constructores heredados (tests/llamadas previas) no los usan.
        this(costUsd, retailUsd, displayAmount, displayCurrency, displaySymbol, displayFormatted, appliedRuleId,
                appliedMarginPercent, baseRetailUsd, internalMarginUsd, shippingUsd, baseFormatted,
                internalMarginFormatted, shippingFormatted, null, null, null, null, null, null, null, null, shippingUsd,
                null, null, null, null);
    }

    /** ¿Este precio lleva rebaja? Lo pregunta el frontend para tachar el precio anterior. */
    public boolean discounted() {
        return discountPercent != null && discountPercent > 0;
    }
}
