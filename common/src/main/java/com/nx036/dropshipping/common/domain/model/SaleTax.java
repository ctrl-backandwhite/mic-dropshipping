package com.nx036.dropshipping.common.domain.model;

import com.nx036.dropshipping.common.domain.enums.SaleTaxMode;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * El IVA de una venta: si va dentro del precio, si se paga al recibir o si no hay.
 *
 * <p>Los importes internos (pedido, cupones, aduana) van siempre SIN IVA. Esta clase es la única que lo pone, y lo pone
 * al final: quien enseña o cobra un importe lo pasa por {@link #grossCents} una sola vez.
 *
 * @param rateBps tipo en puntos básicos (2100 = 21 %)
 */
public record SaleTax(SaleTaxMode mode, int rateBps) {

    public static final SaleTax NONE = new SaleTax(SaleTaxMode.NONE, 0);

    private static final long FULL_BPS = 10_000L;

    public static SaleTax includedAt(int rateBps) {
        return rateBps > 0 ? new SaleTax(SaleTaxMode.INCLUDED, rateBps) : NONE;
    }

    public static SaleTax onDeliveryAt(int rateBps) {
        return rateBps > 0 ? new SaleTax(SaleTaxMode.ON_DELIVERY, rateBps) : NONE;
    }

    public boolean included() {
        return mode == SaleTaxMode.INCLUDED;
    }

    public boolean onDelivery() {
        return mode == SaleTaxMode.ON_DELIVERY;
    }

    /** El importe que se enseña y se cobra: con el IVA dentro si le toca, y el mismo si no. */
    public long grossCents(long netCents) {
        return included() ? scaled(netCents, FULL_BPS + rateBps, FULL_BPS) : netCents;
    }

    /** Solo el IVA de un importe que se enseña sin él, como el arancel. Cero si no va dentro de los precios. */
    public long taxCents(long netCents) {
        return grossCents(netCents) - netCents;
    }

    /** Lo mismo para un precio en dólares, con dos decimales. Un precio que falta sigue faltando. */
    public BigDecimal gross(BigDecimal netUsd) {
        if (netUsd == null || !included()) {
            return netUsd;
        }
        long cents = netUsd.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
        return BigDecimal.valueOf(grossCents(cents), 2);
    }

    /** La base de un importe que se escribió con el IVA dentro, como el de un cupón fijo. */
    public long netCents(long grossCents) {
        return included() ? scaled(grossCents, FULL_BPS, FULL_BPS + rateBps) : grossCents;
    }

    /** Lo que se calcula que pagará al recibir sobre esa base. Cero si ya va dentro o si no hay. */
    public long estimatedCents(long baseCents) {
        return onDelivery() ? scaled(baseCents, rateBps, FULL_BPS) : 0;
    }

    private static long scaled(long amount, long numerator, long denominator) {
        return BigDecimal.valueOf(amount).multiply(BigDecimal.valueOf(numerator))
                .divide(BigDecimal.valueOf(denominator), 0, RoundingMode.HALF_UP).longValueExact();
    }
}
