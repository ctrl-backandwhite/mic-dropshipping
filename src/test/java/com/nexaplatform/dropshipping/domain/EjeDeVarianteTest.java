package com.nexaplatform.dropshipping.domain;

import com.nexaplatform.dropshipping.domain.enums.EjeDeVariante;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El eje de variante no se le enseña a nadie en chino.
 *
 * <p>QUÉ SE ROMPÍA. La ficha ponía «颜色: Gris» con el idioma en español, y no fallaba nada: la
 * página se pinta perfectamente. El escaparate prefiere {@code name} y solo cae a {@code name_zh}
 * cuando el primero está vacío, que era siempre, porque la ingesta no lo rellenaba. El 29-sep-2026
 * había 5.377 ejes así en preproducción — y reaparecían con cada carga.
 *
 * <p>Lo que estas pruebas fijan es el CONTRATO con el front: el término canónico tiene que ser uno
 * de los que conoce el mapa {@code CLAVES_DE_EJE} de {@code selector-color.ts}, o el eje se pintará
 * en español fijo para los ocho idiomas en vez de traducirse.
 */
@DisplayName("El eje de variante llega con nombre canónico")
class EjeDeVarianteTest {

    /** Los términos que el front sabe traducir. Si alguno cambia allí, esta prueba lo caza. */
    private static final String[] LOS_QUE_EL_FRONT_TRADUCE = {"Color", "Talla", "Tamaño", "Longitud (cm)",
            "Altura recomendada", "Medidas", "Estampado", "Talla de calcetín infantil", "Capacidad",
            "Medidas (largo x ancho en cm)", "Pureza", "Modelo", "Formato del producto"};

    @Test
    @DisplayName("traduce los ejes que de verdad manda 1688")
    void traduceLosEjesReales() {
        assertThat(EjeDeVariante.canonicoDe("颜色")).contains("Color");
        assertThat(EjeDeVariante.canonicoDe("尺码")).contains("Talla");
        assertThat(EjeDeVariante.canonicoDe("尺寸")).contains("Tamaño");
        assertThat(EjeDeVariante.canonicoDe("适合身高")).contains("Altura recomendada");
        assertThat(EjeDeVariante.canonicoDe("花型")).contains("Estampado");
        // Los tres que quedaban en chino en la base el 8-oct-2026, con 86, 8 y 1 ejes: no los trae la
        // ropa, entran con bolsos, ropa de cama y bisutería.
        assertThat(EjeDeVariante.canonicoDe("容量")).contains("Capacidad");
        assertThat(EjeDeVariante.canonicoDe("规格（长*宽cm）")).contains("Medidas (largo x ancho en cm)");
        assertThat(EjeDeVariante.canonicoDe("纯度")).contains("Pureza");
        // «规格» y «尺寸规格» dan MEDIDAS, no «Tamaño»: estaban en los dos sitios y el mismo eje
        // salía con un nombre u otro según quién lo tocara (11-oct-2026).
        assertThat(EjeDeVariante.canonicoDe("规格")).contains("Medidas");
        assertThat(EjeDeVariante.canonicoDe("尺寸规格")).contains("Medidas");
        assertThat(EjeDeVariante.canonicoDe("款式")).contains("Modelo");
        // El único que quedaba sin vocabulario en PRE el 22-dic-2026: papel higiénico, «一提20卷».
        assertThat(EjeDeVariante.canonicoDe("产品规格")).contains("Formato del producto");
    }

    @Test
    @DisplayName("todo término canónico es uno que el front sabe traducir")
    void elVocabularioEstaCerrado() {
        for (EjeDeVariante eje : EjeDeVariante.values()) {
            assertThat(LOS_QUE_EL_FRONT_TRADUCE).as("el front no sabe traducir «%s»", eje.canonico())
                    .contains(eje.canonico());
        }
    }

    /**
     * EL control. Un eje que no está en la lista se queda como vino: enseñarlo en chino es feo,
     * pero traducirlo a ojo es un error que nadie detecta.
     */
    @Test
    @DisplayName("no inventa nada para un eje desconocido")
    void noInventa() {
        assertThat(EjeDeVariante.canonicoDe("材质成分")).isEmpty();
        assertThat(EjeDeVariante.canonicoDe("")).isEmpty();
        assertThat(EjeDeVariante.canonicoDe(null)).isEmpty();
    }

    @Test
    @DisplayName("aguanta los espacios de alrededor, que el proveedor mete a menudo")
    void aguantaEspacios() {
        assertThat(EjeDeVariante.canonicoDe("  颜色  ")).contains("Color");
    }

    /** Un eje que ya venía en latín no se toca: no es chino y no hay nada que resolver. */
    @Test
    @DisplayName("deja en paz lo que no es chino")
    void dejaEnPazElLatino() {
        assertThat(EjeDeVariante.canonicoDe("Color")).isEmpty();
    }
}
