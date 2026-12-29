package com.nx036.dropshipping.catalog.domain.enums;

import java.util.Arrays;
import java.util.Optional;

/**
 * Los ejes de variante que manda 1688, con su nombre canónico.
 *
 * <p><b>Por qué existe.</b> El proveedor manda el eje en chino —{@code 颜色}, {@code 尺码}— y la
 * ingesta lo guardaba tal cual en {@code name_zh} dejando {@code name} vacío. El escaparate prefiere
 * {@code name} y solo cae a {@code name_zh} si no hay otra cosa, así que la ficha enseñaba
 * «颜色: Gris» con el idioma puesto en español. El 29-sep-2026 había 5.377 ejes así en
 * preproducción, y volvían a aparecer con CADA carga: limpiarlo por base de datos no servía de
 * nada si la siguiente importación los metía otra vez.
 *
 * <p><b>Por qué el nombre canónico va en español y no es una clave de traducción.</b> Porque el
 * front ya tiene su propio mapa —{@code CLAVES_DE_EJE} en {@code selector-color.ts}— que convierte
 * «color» en {@code attr.color} y lo pinta en los ocho idiomas. Escribir aquí ese mismo término es
 * lo que engancha las dos piezas; inventar una clave nueva dejaría el eje sin traducir en pantalla,
 * que es justo lo que se quería arreglar. El vocabulario está CERRADO: son siete términos y los
 * siete están en ese mapa.
 *
 * <p>Enum y no un Map de constantes, por la norma de estilo del proyecto.
 */
public enum VariantAxis {

    COLOR("Color", "颜色", "颜色分类"),
    TALLA("Talla", "尺码", "鞋码", "裤尺寸"),
    TAMANO("Tamaño", "尺寸"),
    LONGITUD("Longitud (cm)", "长度(CM)", "长度（CM）", "长度"),
    ALTURA_RECOMENDADA("Altura recomendada", "适合身高", "建议身高"),
    // «规格» y «尺寸规格» viven aquí y no en TAMANO desde el 11-oct-2026. Estaban en los dos
    // sitios a la vez —el enum decía «Tamaño» y el barrido «Medidas»— y el mismo eje acababa con
    // un nombre u otro según quién lo hubiera tocado: 22 fichas decían «Medidas» y 20 «Tamaño»
    // para el MISMO «尺寸规格». Desde entonces el barrido LEE este enum, así que no pueden volver
    // a separarse.
    MEDIDAS("Medidas", "尺寸规格表", "规格", "尺寸规格"),
    ESTAMPADO("Estampado", "花型", "图案"),
    TALLA_CALCETIN_INFANTIL("Talla de calcetín infantil", "童袜尺码", "袜码"),
    // Los tres de abajo se añadieron el 8-oct-2026: eran el único chino que quedaba en los nombres de
    // eje de PRE y PRO —86, 8 y 1 ejes—. No los traía el importador de ropa; entran con bolsos
    // (capacidad), ropa de cama (medidas) y bisutería (pureza del metal).
    CAPACIDAD("Capacidad", "容量"),
    MEDIDAS_LARGO_ANCHO("Medidas (largo x ancho en cm)", "规格（长*宽cm）", "规格(长*宽cm)"),
    PUREZA("Pureza", "纯度"),
    MODELO("Modelo", "款式", "型号"),
    FORMATO_PRODUCTO("Formato del producto", "产品规格");

    private final String canonical;
    private final String[] inChinese;

    VariantAxis(String canonical, String... inChinese) {
        this.canonical = canonical;
        this.inChinese = inChinese;
    }

    public String canonical() {
        return canonical;
    }

    /**
     * El nombre canónico del eje que 1688 llama {@code nameZh}, si se reconoce.
     *
     * <p>Vacío cuando no está en la lista, y entonces NO se inventa nada: el eje se queda con lo que
     * mandó el proveedor. Un término desconocido en pantalla es feo; uno traducido a ojo es un
     * error que nadie detecta.
     */
    public static Optional<String> canonicalOf(String nameZh) {
        if (nameZh == null || nameZh.isBlank()) {
            return Optional.empty();
        }
        String cleaned = nameZh.trim();
        return Arrays.stream(values()).filter(axis -> Arrays.stream(axis.inChinese).anyMatch(cleaned::equals))
                .map(VariantAxis::canonical).findFirst();
    }
}
