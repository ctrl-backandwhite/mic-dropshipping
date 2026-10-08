package com.nexaplatform.dropshipping.domain;

import com.nexaplatform.dropshipping.application.service.TextoDelProveedor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El SKU de 1688 llegaba escapado para HTML y se guardaba así: la cesta enseñaba «红色&amp;gt;S».
 * Al pintarlo en una plantilla que ya escapa, el ampersand se escapa otra vez y el «&gt;» no aparece
 * nunca. Medido el 8-oct-2026: 265 variantes en preproducción, 15 en producción.
 */
@DisplayName("El texto del proveedor entra sin artefactos de transporte")
class TextoDelProveedorTest {

    @Test
    @DisplayName("deshace el escapado HTML que traía el separador de opciones")
    void deshaceElEscapado() {
        assertThat(TextoDelProveedor.limpia("红色&gt;S")).isEqualTo("红色>S");
        assertThat(TextoDelProveedor.limpia("ST138-黑&gt;均码")).isEqualTo("ST138-黑>均码");
        assertThat(TextoDelProveedor.limpia("A&amp;B")).isEqualTo("A&B");
        assertThat(TextoDelProveedor.limpia("&quot;azul&quot;")).isEqualTo("\"azul\"");
        assertThat(TextoDelProveedor.limpia("20&#39;s")).isEqualTo("20's");
    }

    @Test
    @DisplayName("un texto limpio no se toca")
    void noToca() {
        assertThat(TextoDelProveedor.limpia("5860383858710")).isEqualTo("5860383858710");
        assertThat(TextoDelProveedor.limpia("Azul marino > L")).isEqualTo("Azul marino > L");
    }

    /**
     * 1688 no manda SKU: manda la cadena de opciones en su hueco. Medido el 8-oct-2026 sobre lo ya
     * guardado: de los 562 trozos de PRE y PRO, los 562 eran un valor de opción de su propia
     * variante. Y ese duplicado hace daño: el SKU es UNA columna y el escaparate habla ocho idiomas,
     * mientras que la etiqueta de la línea dice lo mismo y se traduce al vuelo.
     */
    @Test
    @DisplayName("un «SKU» que solo repite las opciones no es una referencia")
    void elDuplicadoDeLasOpcionesNoSeGuarda() {
        Map<String, String> opciones = Map.of("Color", "红色", "Talla", "S");
        assertThat(TextoDelProveedor.referenciaDeVariante("红色&gt;S", opciones)).isNull();
        assertThat(TextoDelProveedor.referenciaDeVariante("S&gt;红色", opciones)).isNull();
    }

    /** Lo que trae referencia propia se queda: ahí hay un dato que no está en ningún otro sitio. */
    @Test
    @DisplayName("una referencia de verdad sobrevive, solo desescapada")
    void laReferenciaDeVerdadSeQueda() {
        Map<String, String> opciones = Map.of("Color", "红色", "Talla", "S");
        assertThat(TextoDelProveedor.referenciaDeVariante("ST138&gt;红色&gt;S", opciones))
                .isEqualTo("ST138>红色>S");
        assertThat(TextoDelProveedor.referenciaDeVariante("5860383858710", opciones))
                .isEqualTo("5860383858710");
    }

    /** Sin opciones no hay con qué comparar, y se devuelve lo que haya: nunca se pierde un dato. */
    @Test
    @DisplayName("sin opciones no se descarta nada")
    void sinOpcionesNoSeDescarta() {
        assertThat(TextoDelProveedor.referenciaDeVariante("红色&gt;S", Map.of())).isEqualTo("红色>S");
        assertThat(TextoDelProveedor.referenciaDeVariante("红色&gt;S", null)).isEqualTo("红色>S");
    }

    /** Vacío es ausencia, no un valor: devolverlo dejaría un rótulo «SKU » sin nada detrás. */
    @Test
    @DisplayName("lo que se queda en nada vuelve como ausencia")
    void vacioEsAusencia() {
        assertThat(TextoDelProveedor.limpia(null)).isNull();
        assertThat(TextoDelProveedor.limpia("   ")).isNull();
        assertThat(TextoDelProveedor.limpia("&nbsp;")).isNull();
    }
}
