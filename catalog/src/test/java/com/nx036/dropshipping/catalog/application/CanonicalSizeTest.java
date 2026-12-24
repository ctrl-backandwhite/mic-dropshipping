package com.nx036.dropshipping.catalog.application;

import com.nx036.dropshipping.catalog.application.service.CanonicalSize;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La etiqueta de una talla, escrita igual siempre.
 *
 * <p>Regla del titular (25-sep-2026): las traducciones tienen que ser correctas también en lo
 * semántico. El chino de origen dice lo mismo de tres maneras
 * —{@code 15内长12.3}, {@code 27码：17cm}, {@code 32码：内长19.6cm}— y el traductor multiplicaba esa
 * variedad hasta 36 formas por idioma, algunas equivocadas: «plantilla» y
 * «entrepierna» no son el largo interior. Apiladas en la lista de tallas de una ficha parecían datos
 * distintos.
 *
 * <p>Se traduce DESDE EL CHINO, que es la fuente; por eso esto puede corregir lo que el traductor se
 * inventó, y no al revés.
 */
class CanonicalSizeTest {

    @Test
    @DisplayName("una talla con su largo interior se escribe igual en los siete idiomas")
    void sizeWithInseam() {
        assertThat(CanonicalSize.forTarget("26码内长16.7cm", "es")).contains("Talla 26 : Largo interior 16,7 cm");
        assertThat(CanonicalSize.forTarget("26码内长16.7cm", "en")).contains("Size 26 : Inner length 16.7 cm");
        assertThat(CanonicalSize.forTarget("26码内长16.7cm", "de")).contains("Größe 26 : Innenlänge 16,7 cm");
        assertThat(CanonicalSize.forTarget("26码内长16.7cm", "fr")).contains("Taille 26 : Longueur intérieure 16,7 cm");
        assertThat(CanonicalSize.forTarget("26码内长16.7cm", "it")).contains("Taglia 26 : Lunghezza interna 16,7 cm");
        assertThat(CanonicalSize.forTarget("26码内长16.7cm", "nl")).contains("Maat 26 : Binnenlengte 16,7 cm");
        assertThat(CanonicalSize.forTarget("26码内长16.7cm", "pt")).contains("Tamanho 26 : Comprimento interno 16,7 cm");
    }

    @Test
    @DisplayName("el «aproximadamente» del chino se conserva")
    void keepsTheApproximately() {
        // 约 significa «aproximadamente» y es un dato, no ruido: una medida aproximada no se puede
        // presentar como exacta a quien compra calzado por internet.
        assertThat(CanonicalSize.forTarget("34码内长约21.5CM", "es")).contains("Talla 34 : Largo interior aprox. 21,5 cm");
        assertThat(CanonicalSize.forTarget("34码内长约21.5CM", "de")).contains("Größe 34 : Innenlänge ca. 21,5 cm");
    }

    @Test
    @DisplayName("el 码 y la unidad pueden faltar, y el resultado es el mismo")
    void codeAndUnitAreOptional() {
        assertThat(CanonicalSize.forTarget("30内长19", "es")).contains("Talla 30 : Largo interior 19 cm");
        assertThat(CanonicalSize.forTarget("30码内长19厘米", "es")).contains("Talla 30 : Largo interior 19 cm");
    }

    @Test
    @DisplayName("un separador colgando no deja la coma suelta delante de la unidad")
    void danglingSeparator() {
        // El chino trae medidas como «内长16.» y «内长20,» y la primera versión las convirtió en
        // «16, cm», con la coma suelta. Se coló en 14 filas de preproducción antes de verse.
        assertThat(CanonicalSize.forTarget("28码内长16.", "es")).contains("Talla 28 : Largo interior 16 cm");
        assertThat(CanonicalSize.forTarget("32码内长20,", "es")).contains("Talla 32 : Largo interior 20 cm");
        assertThat(CanonicalSize.forTarget("31码内长19.5,", "es")).contains("Talla 31 : Largo interior 19,5 cm");
        // Y también colgando por delante: «,29码内长18.5,» llega así de 1688.
        assertThat(CanonicalSize.forTarget(",29码内长18.5,", "es")).contains("Talla 29 : Largo interior 18,5 cm");
    }

    /**
     * Un cero final no es precisión: se quita.
     *
     * <p>El proveedor escribe {@code 24码：15.0cm}, y publicar «15,0 cm» promete al comprador una
     * medida al milímetro que su ficha no da. El cero solo se conserva cuando ES el número.
     */
    @Test
    @DisplayName("el cero decimal que sobra no se publica")
    void theExtraZero() {
        assertThat(CanonicalSize.forTarget("24码：15.0cm", "es")).contains("Talla 24 : Largo interior 15 cm");
        assertThat(CanonicalSize.forTarget("26码内长约16.0CM", "es")).contains("Talla 26 : Largo interior aprox. 16 cm");
        assertThat(CanonicalSize.forTarget("30码：20cm", "es")).contains("Talla 30 : Largo interior 20 cm");
        assertThat(CanonicalSize.forTarget("28码：17.5cm", "es")).contains("Talla 28 : Largo interior 17,5 cm");
    }

    @Test
    @DisplayName("la talla por peso sale en KG y con el mismo texto en los siete idiomas")
    void sizeByWeight() {
        // Formato pedido por el titular el 25-sep-2026. No lleva ni una palabra dentro, así que es el
        // MISMO en todos los idiomas: la letra de la talla y «KG» se entienden en los siete, y el
        // texto que había alrededor —«talla europea», «recomendado», «1 jin ≈ 0,5 kg»— no añadía nada
        // y llegaba de siete formas distintas.
        for (String language : new String[]{"es", "en", "pt", "fr", "de", "it", "nl"}) {
            assertThat(CanonicalSize.forTarget("欧码XS(建议90-110斤）", language)).contains("XS - (45 - 55 KG)");
        }
    }

    @Test
    @DisplayName("el jin se convierte a kilos: son 500 gramos, no un kilo")
    void aJinIsHalfAKilo() {
        // Dejar «90-110 jin» en la ficha es pedirle al comprador que convierta una unidad china para
        // saber si la prenda le vale. Y tomarlo por kilos doblaría el peso recomendado.
        assertThat(CanonicalSize.forTarget("欧码XXL(建议180-200斤)", "es")).contains("XXL - (90 - 100 KG)");
        assertThat(CanonicalSize.forTarget("2XL【建议150-170斤】", "es")).contains("2XL - (75 - 85 KG)");
    }

    @Test
    @DisplayName("los kilos y los gramos del proveedor también acaban en KG")
    void kilosAndGrams() {
        assertThat(CanonicalSize.forTarget("L【50-60公斤】", "es")).contains("L - (50 - 60 KG)");
        assertThat(CanonicalSize.forTarget("M(45000-55000克)", "es")).contains("M - (45 - 55 KG)");
    }

    @Test
    @DisplayName("medio kilo se conserva; un kilo redondo no arrastra decimales")
    void halfAKiloIsKept() {
        // 105 jin son 52,5 kg y ese medio kilo es información real. Lo que no se quiere es «50,0 KG».
        assertThat(CanonicalSize.forTarget("S(建议95-105斤)", "es")).contains("S - (47,5 - 52,5 KG)");
        assertThat(CanonicalSize.forTarget("S(建议100-120斤)", "es")).contains("S - (50 - 60 KG)");
    }

    @Test
    @DisplayName("las siete formas de escribirlo dan el mismo resultado")
    void theSevenFormsConverge() {
        // El proveedor escribe lo mismo con corchetes, con paréntesis, con «建议» o sin nada. En el
        // catálogo hay siete variantes y todas significan lo mismo.
        assertThat(CanonicalSize.forTarget("欧码L(建议140-160斤)", "es")).contains("L - (70 - 80 KG)");
        assertThat(CanonicalSize.forTarget("L【建议140-160斤】", "es")).contains("L - (70 - 80 KG)");
        assertThat(CanonicalSize.forTarget("L【140-160斤】", "es")).contains("L - (70 - 80 KG)");
        assertThat(CanonicalSize.forTarget("L 140-160斤", "es")).contains("L - (70 - 80 KG)");
        assertThat(CanonicalSize.forTarget("L建议140-160斤", "es")).contains("L - (70 - 80 KG)");
    }

    @Test
    @DisplayName("las formas raras del proveedor también convergen")
    void oddForms() {
        // Talla repetida dentro del paréntesis, «推荐» en vez de «建议», la unidad puesta en los dos
        // números y un «内» («dentro de») al final. Todas dicen lo mismo.
        assertThat(CanonicalSize.forTarget("3XL(3XL【建议145-160斤】)", "es")).contains("3XL - (72,5 - 80 KG)");
        assertThat(CanonicalSize.forTarget("L(推荐112-128斤）", "es")).contains("L - (56 - 64 KG)");
        assertThat(CanonicalSize.forTarget("XL 【建议135斤~150斤】", "es")).contains("XL - (67,5 - 75 KG)");
    }

    /**
     * EL control del formato nuevo, y el que más importa: una talla con código compuesto NO se
     * simplifica.
     *
     * <p>El «34/75ABC» es la talla de sujetador. Dejar una «M» más limpia a costa de perderla sería
     * quitarle al comprador justo el dato con el que decide, y en lencería es el que manda.
     */
    @Test
    @DisplayName("una talla con código de sujetador no se simplifica")
    void compoundCodeIsNotTouched() {
        assertThat(CanonicalSize.forTarget("M（34/75ABC）建议90-105斤", "es")).isEmpty();
        assertThat(CanonicalSize.forTarget("58/195/4XL适合200-220斤", "es")).isEmpty();
    }

    /**
     * Un lote al por mayor NO es una talla, y por eso ya no se traduce: se descarta.
     *
     * <p>«27-31码一手拍5双» son cinco pares surtidos del 27 al 31, una condición de compra. Puesto en el
     * selector de talla junto al 27, al 28 y al 29, el comprador elige «tallas 27-31, lote de 5 pares»
     * creyendo que compra un par. En preproducción había 651 valores así, en 285 productos.
     */
    @Test
    @DisplayName("un lote de pares se reconoce para descartarlo, en las formas en que lo escribe el proveedor")
    void theLotIsDiscarded() {
        assertThat(CanonicalSize.isBundleOfPairs("22-26一手拍5双")).isTrue();
        assertThat(CanonicalSize.isBundleOfPairs("27-31码一手拍5双")).isTrue();
        assertThat(CanonicalSize.isBundleOfPairs("31-36码一手拍6双")).isTrue();
        // Y ya no se le busca traducción, ni siquiera cuando el rango parece una talla.
        assertThat(CanonicalSize.forTarget("22-26一手拍5双", "es")).isEmpty();
    }

    /**
     * El control del descarte: una talla de verdad NO se confunde con un lote.
     *
     * <p>Sin esto, un filtro demasiado ancho vaciaría el selector de tallas del producto entero.
     */
    @Test
    @DisplayName("una talla normal no se toma por un lote")
    void aNormalSizeIsNotALot() {
        assertThat(CanonicalSize.isBundleOfPairs("26码内长16.7cm")).isFalse();
        assertThat(CanonicalSize.isBundleOfPairs("27码：17cm")).isFalse();
        assertThat(CanonicalSize.isBundleOfPairs("黑色")).isFalse();
        assertThat(CanonicalSize.isBundleOfPairs(null)).isFalse();
    }

    /**
     * El proveedor escribe la misma frase de tres maneras y las tres salen iguales.
     *
     * <p>Formato fijado por el titular el 25-sep-2026: el separador es DOS PUNTOS, no una coma, porque
     * lo que va detrás es una aclaración de la talla y no otro dato de la misma lista.
     */
    @Test
    @DisplayName("las formas chinas de la talla con medida convergen en el mismo texto")
    void theFormsOfTheMeasurement() {
        assertThat(CanonicalSize.forTarget("15内长12.3", "es")).contains("Talla 15 : Largo interior 12,3 cm");
        assertThat(CanonicalSize.forTarget("15码内长12.3cm", "es")).contains("Talla 15 : Largo interior 12,3 cm");
        assertThat(CanonicalSize.forTarget("15码：内长12.3cm", "es")).contains("Talla 15 : Largo interior 12,3 cm");
        assertThat(CanonicalSize.forTarget("15码/内长12.3cm", "es")).contains("Talla 15 : Largo interior 12,3 cm");
        assertThat(CanonicalSize.forTarget("15码/鞋内长12.3厘米", "es")).contains("Talla 15 : Largo interior 12,3 cm");
        assertThat(CanonicalSize.forTarget("15码鞋内长约/12.3厘米", "es"))
                .contains("Talla 15 : Largo interior aprox. 12,3 cm");
        assertThat(CanonicalSize.forTarget("15鞋内长12.3厘米", "es")).contains("Talla 15 : Largo interior 12,3 cm");
        assertThat(CanonicalSize.forTarget("15-内长12.3cm", "es")).contains("Talla 15 : Largo interior 12,3 cm");
        assertThat(CanonicalSize.forTarget("15码/内长12.3厘", "es")).contains("Talla 15 : Largo interior 12,3 cm");
        // Repetido: «27码内长内长16.6cm» existe en el catálogo y dice lo mismo una vez.
        assertThat(CanonicalSize.forTarget("15码内长内长12.3cm", "es")).contains("Talla 15 : Largo interior 12,3 cm");
    }

    /**
     * El proveedor TRUNCA la unidad, y eso no la convierte en otra unidad.
     *
     * <p>{@code 28码内长约17.0c} y {@code 23码：15.1m} salen de fichas cuyas demás tallas vienen en
     * centímetros. Publicar «15,1 m» sería dar por buena una errata: un pie de quince metros no existe.
     */
    @Test
    @DisplayName("la unidad truncada del proveedor sigue siendo centímetros")
    void truncatedUnit() {
        assertThat(CanonicalSize.forTarget("28码内长约17.0c", "es")).contains("Talla 28 : Largo interior aprox. 17 cm");
        assertThat(CanonicalSize.forTarget("23码：15.1m", "es")).contains("Talla 23 : Largo interior 15,1 cm");
        assertThat(CanonicalSize.forTarget("22码：14.2cm，", "es")).contains("Talla 22 : Largo interior 14,2 cm");
    }

    /**
     * «Largo interior» se escribe SIEMPRE, lo diga el chino o no.
     *
     * <p>Se hizo al revés primero —solo con 内长— y el titular lo corrigió el 27-sep-2026 enseñando una
     * ficha donde el 28 y el 30 decían «largo interior» y el 29 solo «18,5 cm». Dentro de la misma
     * lista, el mismo dato escrito de dos formas se lee peor que la inferencia.
     *
     * <p>Y la ficha del 29 remató el argumento: su chino era {@code 29码内18.5长cm}, o sea 内长 con el
     * número METIDO EN MEDIO. No era un caso distinto, era una errata del proveedor — y tratarla como
     * un caso distinto es lo que produjo la incoherencia.
     */
    @Test
    @DisplayName("el largo interior se nombra también cuando el chino no lo dice")
    void theConceptIsAlwaysWritten() {
        assertThat(CanonicalSize.forTarget("27码：17cm", "es")).contains("Talla 27 : Largo interior 17 cm");
        assertThat(CanonicalSize.forTarget("28码：17.5cm", "es")).contains("Talla 28 : Largo interior 17,5 cm");
        assertThat(CanonicalSize.forTarget("28码：17.5cm", "en")).contains("Size 28 : Inner length 17.5 cm");
        assertThat(CanonicalSize.forTarget("15码子12.3厘米", "es")).contains("Talla 15 : Largo interior 12,3 cm");
    }

    /**
     * EL control, y el que sostiene todo lo demás: lo que no se reconoce NO se toca.
     *
     * <p>Si esto devolviera algo para cualquier entrada, el canonicalizador dejaría de ser una
     * corrección y pasaría a ser una máquina de inventar etiquetas sobre texto que no entiende.
     */
    @Test
    @DisplayName("lo que no es un patrón conocido se deja al traductor")
    void theUnknownIsLeftAlone() {
        assertThat(CanonicalSize.forTarget("黑色", "es")).isEmpty();
        assertThat(CanonicalSize.forTarget("均码", "es")).isEmpty();
        assertThat(CanonicalSize.forTarget("XL", "es")).isEmpty();
        // Un número suelto NO se parte en talla y medida: sin 码, dos puntos ni 内长 que los separen,
        // «27» daría «Talla 2 : 7 cm». Esa es la trampa que evita la mirada inicial del patrón.
        assertThat(CanonicalSize.forTarget("27", "es")).isEmpty();
        assertThat(CanonicalSize.forTarget("1000码", "es")).isEmpty();
        // «41男码» es «talla 41 de hombre»: no trae medida, así que no hay nada canónico que escribir
        // y el «de hombre» lo tiene que traducir el traductor. Inventar «Talla 41 : 41 cm» sería peor.
        assertThat(CanonicalSize.forTarget("41男码", "es")).isEmpty();
        assertThat(CanonicalSize.forTarget("", "es")).isEmpty();
        assertThat(CanonicalSize.forTarget(null, "es")).isEmpty();
        // Un idioma que no está en la tabla tampoco se inventa.
        assertThat(CanonicalSize.forTarget("26码内长16.7cm", "ru")).isEmpty();
    }
}
