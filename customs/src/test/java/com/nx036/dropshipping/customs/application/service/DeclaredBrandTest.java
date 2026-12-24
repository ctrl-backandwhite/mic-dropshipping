package com.nx036.dropshipping.customs.application.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Qué marca se le declara a la aduana.
 *
 * <p>4PX exige la marca en los dos sentidos y acepta {@code none} cuando no hay. El riesgo no es
 * quedarse corto: es mandar el <b>nombre chino de la fábrica</b> de 1688, que es lo que suele traer la
 * columna {@code brand} de nuestro catálogo. Eso identifica al proveedor ante el comprador y le da a la
 * aduana un nombre que no corresponde con el producto — la vía directa al {@code FPX_Q_IP}
 * (海关查验侵权), que deja el paquete retenido en Shenzhen.
 */
@DisplayName("Marca declarada · antes none que una marca que no es la del producto")
class DeclaredBrandTest {

    @Test
    void withoutBrandNoneIsDeclared() {
        assertThat(DeclaredBrand.de(null)).isEqualTo("none");
        assertThat(DeclaredBrand.de("")).isEqualTo("none");
        assertThat(DeclaredBrand.de("   ")).isEqualTo("none");
    }

    /** El caso que de verdad importa: la columna `brand` del catálogo suele ser la fábrica, en chino. */
    @ParameterizedTest(name = "«{0}» es el nombre de la fábrica, no una marca")
    @ValueSource(strings = {"义乌市甜甜服饰", "广州皮具厂", "深圳市龙华区电子", "东莞 Factory"})
    void aBrandWithIdeographsIsTheFactoryAndIsNotDeclared(String brand) {
        assertThat(DeclaredBrand.de(brand)).isEqualTo("none");
    }

    /**
     * Los genéricos aparecen impresos en medio catálogo y no identifican a nadie. Declararlos es peor que
     * no declarar: inventa una marca y deja sin declarar la que de verdad lleve el producto.
     */
    @ParameterizedTest(name = "«{0}» no identifica a nadie")
    @ValueSource(strings = {"FASHION", "fashion", "Sports", "No Brand", "noname", "none", "无"})
    void genericBrandsAreNotDeclared(String brand) {
        assertThat(DeclaredBrand.de(brand)).isEqualTo("none");
    }

    @Test
    void aRealLatinBrandIsDeclared() {
        assertThat(DeclaredBrand.de("Zilla")).isEqualTo("Zilla");
        assertThat(DeclaredBrand.de("  Aihuaqi  ")).as("se recorta, no se descarta").isEqualTo("Aihuaqi");
    }

    /**
     * Una marca mixta se descarta por el ideograma. Es deliberado y conservador: «Zilla 义乌» no se puede
     * partir con garantías, y mandar la mitad china es el fallo que esto evita.
     */
    @Test
    void aMixedBrandIsDiscardedBecauseOfTheIdeograph() {
        assertThat(DeclaredBrand.de("Zilla 义乌")).isEqualTo("none");
    }
}
