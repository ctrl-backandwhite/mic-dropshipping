package com.nx036.dropshipping.common.domain.enums;

/**
 * Los 27 estados miembros de la Unión Europea, por su código ISO-2.
 *
 * <p>Es un dato de negocio y no una comodidad: de la pertenencia a la Unión dependen el régimen IOSS,
 * el derecho de 3 EUR por partida y la <b>moneda en la que hay que declarar</b> —4PX exige EUR dentro
 * de la Unión y USD fuera, y con todas las monedas del mensaje coherentes—.
 *
 * <p>Está en un enum y en un solo sitio porque antes había una copia privada dentro de
 * {@code AuthUseCaseImpl} y otra a punto de nacer en el proveedor de 4PX. Dos listas de 27 países
 * divergen en cuanto cambie una: lo que falla entonces no da error, declara en la moneda equivocada.
 *
 * <p>El nombre de cada constante <b>es</b> el código ISO, así que no hace falta llevar el dato dos
 * veces. Croacia entró en el euro en 2023 y ya está dentro; el Reino Unido no está, a propósito.
 */
public enum EuropeanUnion {

    AT,
    BE,
    BG,
    CY,
    CZ,
    DE,
    DK,
    EE,
    ES,
    FI,
    FR,
    GR,
    HR,
    HU,
    IE,
    IT,
    LT,
    LU,
    LV,
    MT,
    NL,
    PL,
    PT,
    RO,
    SE,
    SI,
    SK;

    /** ¿Ese destino está en la Unión? Ignora mayúsculas y espacios; un código vacío o nulo es «no». */
    public static boolean contains(String countryCode) {
        if (countryCode == null || countryCode.isBlank()) {
            return false;
        }
        String iso = countryCode.trim().toUpperCase();
        for (EuropeanUnion country : values()) {
            if (country.name().equals(iso)) {
                return true;
            }
        }
        return false;
    }
}
