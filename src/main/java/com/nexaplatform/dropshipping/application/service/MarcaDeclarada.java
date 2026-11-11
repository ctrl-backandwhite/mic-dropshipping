package com.nexaplatform.dropshipping.application.service;

/**
 * Qué marca se le declara a la aduana.
 *
 * <p>Existe porque <b>4PX exige la marca en los dos sentidos</b> ({@code brand_export} y
 * {@code brand_import}) y su guía dice que, si no hay, se mande {@code none}. YunExpress no la pide, así
 * que hasta ahora el dato ni viajaba.
 *
 * <p><b>Y no se puede mandar lo que haya en el catálogo.</b> La columna {@code brand} de nuestros
 * productos suele traer el <b>nombre chino de la fábrica</b> de 1688, no una marca comercial.
 * Declararlo tiene dos consecuencias, las dos malas: identifica al proveedor ante el comprador, y le
 * da a la aduana china un nombre que no se corresponde con nada —que es la vía directa al
 * {@code FPX_Q_IP} (海关查验侵权, inspección por infracción de marca), el hito que deja el paquete
 * retenido en Shenzhen—.
 *
 * <p>Por eso la regla es conservadora: <b>si no es claramente una marca latina, se declara
 * {@code none}</b>. Declarar de menos no cuesta nada; declarar una marca que no es la del producto, sí.
 */
public final class MarcaDeclarada {

    /** Lo que exige 4PX cuando no hay marca. Literal de su guía: «若无，填none即可». */
    public static final String SIN_MARCA = "none";

    /**
     * Marcas tan genéricas que no identifican nada y que aparecen impresas en medio catálogo.
     *
     * <p>Declararlas es peor que no declarar: un «FASHION» como marca ante la aduana es una marca
     * inventada, y la que de verdad lleva el producto —si lleva alguna— queda sin declarar.
     */
    private enum MarcaGenerica {

        /** Aparece en etiquetas de ropa y bolsos sin ser marca de nadie. */
        FASHION("fashion"),
        /** Igual, en calzado y deporte. */
        SPORTS("sports"),
        /** Lo que escribe el importador cuando no sabe qué poner. */
        NO_BRAND("no brand"),
        /** Variantes de lo mismo. */
        NO_NAME("noname"),
        /** El propio marcador de ausencia, por si ya viene puesto. */
        NONE("none"),
        /** Marcador de ausencia en chino. */
        WU("无");

        private final String valor;

        MarcaGenerica(String valor) {
            this.valor = valor;
        }

        static boolean esGenerica(String minusculas) {
            for (MarcaGenerica value : values()) {
                if (value.valor.equals(minusculas)) {
                    return true;
                }
            }
            return false;
        }
    }

    private MarcaDeclarada() {
    }

    /**
     * La marca que se le puede declarar a la aduana, o {@link #SIN_MARCA} si no hay ninguna fiable.
     *
     * <p>Se descarta cuando está vacía, cuando lleva ideogramas —es el nombre de la fábrica— y cuando
     * es un genérico que no identifica a nadie.
     */
    public static String de(String marcaDelCatalogo) {
        if (marcaDelCatalogo == null || marcaDelCatalogo.isBlank()) {
            return SIN_MARCA;
        }
        String limpia = marcaDelCatalogo.trim();
        if (tieneIdeogramas(limpia) || MarcaGenerica.esGenerica(limpia.toLowerCase())) {
            return SIN_MARCA;
        }
        return limpia;
    }

    /**
     * ¿Lleva algún ideograma CJK?
     *
     * <p>Mismo criterio que {@code CustomsDataCheck.tieneIdeogramas}, pero con la decisión al revés:
     * allí el chino es lo que se EXIGE (el nombre declarado en chino es obligatorio); aquí es lo que
     * descarta, porque una marca en chino en nuestro catálogo es el nombre del fabricante.
     */
    private static boolean tieneIdeogramas(String valor) {
        return valor.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }
}
