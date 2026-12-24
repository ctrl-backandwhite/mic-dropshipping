package com.nx036.dropshipping.identity.domain.model;

/**
 * Compone la calle con su numero de casa ("calle numero"). El numero se guarda aparte, pero las etiquetas
 * de los transportistas y las facturas se imprimen desde la linea de calle: sin el numero, el paquete no
 * se puede entregar.
 */
public final class StreetAddress {

    private StreetAddress() {
    }

    /** {@code line1 + " " + houseNumber}; sin numero, la calle tal cual (recortada). */
    public static String withNumber(String line1, String houseNumber) {
        String street = line1 == null ? "" : line1.trim();
        String number = houseNumber == null ? "" : houseNumber.trim();
        if (number.isEmpty()) {
            return street;
        }
        return street.isEmpty() ? number : street + " " + number;
    }
}
