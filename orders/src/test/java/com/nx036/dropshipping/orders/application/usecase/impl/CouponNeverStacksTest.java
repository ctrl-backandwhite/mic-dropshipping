package com.nx036.dropshipping.orders.application.usecase.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La regla de los descuentos al cobrar: gana el mayor, nunca se suman.
 *
 * <p>Estas cuentas son las mismas que hace la vista previa del checkout. Si dejan de coincidir, al
 * cliente se le enseña un total y se le cobra otro.
 */
class CouponNeverStacksTest {

    /** Carrito de 100,00 € de tarifa, ya rebajado un 30 % en las líneas (queda en 70,00 €). */
    private static final int LIST_PRICE = 10_000;
    private static final int DISCOUNTED = 7_000;

    @Test
    @DisplayName("un cupón peor que la rebaja ya aplicada no descuenta nada")
    void worseCouponDoesNotDiscount() {
        // 10 % de 100,00 € = 10,00 €, menos que los 30,00 € que la rebaja ya quitó.
        assertThat(OrderUseCaseImpl.couponExtraDiscountCents(1_000, LIST_PRICE, DISCOUNTED, 0)).isZero();
    }

    @Test
    @DisplayName("un cupón mejor solo cobra la diferencia, no se suma a la rebaja")
    void betterCouponAppliesTheDifference() {
        // 50 % de 100,00 € = 50,00 €. La rebaja ya quitó 30,00 €, así que faltan 20,00 €.
        assertThat(OrderUseCaseImpl.couponExtraDiscountCents(5_000, LIST_PRICE, DISCOUNTED, 0)).isEqualTo(2_000);
    }

    @Test
    @DisplayName("un cupón igual a la rebaja no añade nada")
    void aTieAddsNothing() {
        assertThat(OrderUseCaseImpl.couponExtraDiscountCents(3_000, LIST_PRICE, DISCOUNTED, 0)).isZero();
    }

    @Test
    @DisplayName("el cupón también compite con el descuento de referido")
    void competesWithTheReferral() {
        // Referido de 40,00 € contra un cupón de 35,00 €: gana el referido y el cupón no entra.
        assertThat(OrderUseCaseImpl.couponExtraDiscountCents(3_500, LIST_PRICE, DISCOUNTED, 4_000)).isZero();
        // Con el cupón por encima del referido, sí entra y descuenta la diferencia sobre la rebaja.
        assertThat(OrderUseCaseImpl.couponExtraDiscountCents(4_500, LIST_PRICE, DISCOUNTED, 4_000)).isEqualTo(1_500);
    }

    @Test
    @DisplayName("sin rebaja previa el cupón se cobra entero")
    void withoutPriorDiscountItIsAppliedInFull() {
        assertThat(OrderUseCaseImpl.couponExtraDiscountCents(1_500, LIST_PRICE, LIST_PRICE, 0)).isEqualTo(1_500);
    }

    /**
     * UN CUPÓN NO PUEDE DESCONTAR MÁS MARGEN DEL QUE HAY (28-sep-2026).
     *
     * <p>Era el último agujero del cálculo. Las campañas dejaron de poder vender a pérdida cuando el
     * suelo pasó a ser el precio base, pero el cupón va por otro camino: su único tope era «no más
     * que el subtotal», que solo impide que el pedido quede en negativo, no que quede por debajo de
     * lo que se paga en China. Un cupón del 99 % —que el formulario permite crear— se cobraba entero.
     */
    @Test
    @DisplayName("un cupón no descuenta más margen del que hay en las líneas que alcanza")
    void couponDoesNotExceedTheMargin() {
        // Cupón del 99 % sobre 100,00 € son 99,00 €, pero en esas líneas solo hay 12,00 € de margen.
        assertThat(OrderUseCaseImpl.couponCappedToMargin(9_900, 1_200)).isEqualTo(1_200);
    }

    @Test
    @DisplayName("si el cupón cabe en el margen, se cobra entero")
    void ifItFitsItIsAppliedInFull() {
        // EL control. Sin él, la forma fácil de cumplir la regla es topar siempre y dejar los cupones
        // sin efecto, que es peor que el problema que se quería resolver.
        assertThat(OrderUseCaseImpl.couponCappedToMargin(500, 1_200)).isEqualTo(500);
    }

    @Test
    @DisplayName("sin margen, el cupón no descuenta nada")
    void withoutMarginNothingIsDiscounted() {
        // Misma regla que ya cumplen las campañas: «si no tiene margen no se puede rebajar».
        assertThat(OrderUseCaseImpl.couponCappedToMargin(9_900, 0)).isZero();
    }

    @Test
    @DisplayName("un margen negativo se trata como cero y el cupón no hunde más la línea")
    void negativeMarginDoesNotSink() {
        // Si una línea ya está en pérdida por otra razón, el cupón no puede empeorarla.
        assertThat(OrderUseCaseImpl.couponCappedToMargin(9_900, -500)).isZero();
    }
}
