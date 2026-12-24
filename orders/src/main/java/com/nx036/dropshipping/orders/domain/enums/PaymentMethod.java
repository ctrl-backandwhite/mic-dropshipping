package com.nx036.dropshipping.orders.domain.enums;

/** Settlement currency: CARD/PAYPAL → USD, USDT → USDT (1:1 USD peg). */
public enum PaymentMethod {
    CARD,
    PAYPAL,
    USDT
}
