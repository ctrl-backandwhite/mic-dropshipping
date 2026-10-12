package com.nexaplatform.dropshipping.infrastructure.integration.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Los sinónimos de la búsqueda, en los SIETE idiomas latinos.
 *
 * <p>QUÉ SE ROMPÍA. Solo existía {@code nx_syn_es}: buscar «playera» encontraba camisetas en español
 * y teclear «trainers» en inglés, «baskets» en francés o «turnschuhe» en alemán no encontraba nada,
 * porque esos idiomas no tenían analizador de búsqueda y el término viajaba literal contra los
 * títulos. No fallaba nada visible — devolvía cero, que es indistinguible de «no hay producto».
 *
 * <p>Lo que estas pruebas fijan es el ORDEN de la cadena de filtros, que es lo que se rompe en
 * silencio: el filtro de sinónimos va después de {@code lowercase} y {@code asciifolding} y antes del
 * stemmer. Si se adelantara al plegado, una regla escrita sin acentos no casaría con lo que teclea el
 * comprador; si se pusiera tras el stemmer, compararía palabras enteras contra raíces. En los dos
 * casos los sinónimos dejan de actuar sin un solo error.
 */
@DisplayName("Los sinónimos de búsqueda están cableados en los siete idiomas")
class ProductIndexSinonimosTest {

    /** Los que tienen analizador propio. El chino va aparte: su campo usa el analizador {@code cjk}. */
    private static final List<String> IDIOMAS = List.of("es", "en", "pt", "fr", "it", "de", "nl");

    private static JsonNode esquema;

    @BeforeAll
    static void leeElEsquema() throws IOException {
        try (InputStream in = ProductIndexSinonimosTest.class.getResourceAsStream("/opensearch/products-index.json")) {
            assertThat(in).as("el esquema del índice tiene que estar en el classpath").isNotNull();
            esquema = new ObjectMapper().readTree(in);
        }
    }

    @Test
    @DisplayName("cada idioma tiene su diccionario y su analizador de búsqueda")
    void cadaIdiomaTieneSuDiccionario() {
        for (String idioma : IDIOMAS) {
            assertThat(filtro("nx_syn_" + idioma)).as("falta el diccionario de %s", idioma).isNotNull();
            assertThat(analizador("nx_" + idioma + "_search")).as("falta el analizador de búsqueda de %s", idioma)
                    .isNotNull();
        }
    }

    @Test
    @DisplayName("el campo del título usa el analizador CON sinónimos al buscar")
    void elTituloBuscaConSinonimos() {
        for (String idioma : IDIOMAS) {
            JsonNode campo = esquema.path("mappings").path("properties")
                    .path("title" + Character.toUpperCase(idioma.charAt(0)) + idioma.substring(1));
            assertThat(campo.isMissingNode()).as("falta el campo del título de %s", idioma).isFalse();
            // El de indexar NO lleva sinónimos: expandirlos al guardar multiplicaría el índice y haría
            // imposible distinguir después qué palabra traía de verdad el título.
            assertThat(campo.path("analyzer").asText()).isEqualTo("nx_" + idioma);
            assertThat(campo.path("search_analyzer").asText()).as("el título de %s busca sin sinónimos", idioma)
                    .isEqualTo("nx_" + idioma + "_search");
        }
    }

    /** EL control de esta clase: el orden es lo que se rompe sin avisar. */
    @Test
    @DisplayName("el filtro de sinónimos va tras el plegado y antes del stemmer")
    void elOrdenDeLosFiltros() {
        for (String idioma : IDIOMAS) {
            List<String> filtros = filtrosDe("nx_" + idioma + "_search");
            int plegado = filtros.indexOf("asciifolding");
            int sinonimos = filtros.indexOf("nx_syn_" + idioma);
            int stemmer = filtros.indexOf("nx_stem_" + idioma);
            assertThat(sinonimos).as("en %s los sinónimos no están en la cadena", idioma).isNotNegative();
            assertThat(sinonimos).as("en %s los sinónimos van ANTES del plegado", idioma).isGreaterThan(plegado);
            assertThat(sinonimos).as("en %s los sinónimos van DESPUÉS del stemmer", idioma).isLessThan(stemmer);
        }
    }

    /**
     * Una regla con acentos o mayúsculas no casa NUNCA: por la cadena ya viene en minúscula y plegada.
     * Es el error que no se ve, porque el índice se crea igual y la búsqueda simplemente no expande.
     */
    @Test
    @DisplayName("ninguna regla lleva acentos ni mayúsculas")
    void lasReglasVienenPlegadas() {
        List<String> malas = new ArrayList<>();
        for (String idioma : IDIOMAS) {
            for (JsonNode regla : filtro("nx_syn_" + idioma).path("synonyms")) {
                String texto = regla.asText();
                String plegado = Normalizer.normalize(texto, Normalizer.Form.NFD)
                        .replaceAll("\\p{InCombiningDiacriticalMarks}+", "").toLowerCase();
                if (!texto.equals(plegado)) {
                    malas.add(idioma + ": " + texto);
                }
            }
        }
        assertThat(malas).as("reglas que no casarán por llevar acento o mayúscula").isEmpty();
    }

    /**
     * Tolerante a propósito: una regla mal escrita no debe impedir CREAR el índice. Sin esto, un error
     * de dedo en el diccionario deja el escaparate sin buscador en el siguiente despliegue.
     */
    @Test
    @DisplayName("los diccionarios son tolerantes a una regla mal escrita")
    void losDiccionariosSonTolerantes() {
        for (String idioma : IDIOMAS) {
            assertThat(filtro("nx_syn_" + idioma).path("lenient").asBoolean())
                    .as("el diccionario de %s no es tolerante", idioma).isTrue();
        }
    }

    /** El chino no entra aquí, y conviene que la ausencia sea deliberada y no un olvido. */
    @Test
    @DisplayName("el chino no lleva diccionario de sinónimos")
    void elChinoNoLlevaDiccionario() {
        assertThat(filtro("nx_syn_zh")).isNull();
        assertThat(esquema.path("mappings").path("properties").path("titleZh").path("analyzer").asText())
                .isEqualTo("cjk");
    }

    private static JsonNode filtro(String nombre) {
        JsonNode n = esquema.path("settings").path("analysis").path("filter").path(nombre);
        return n.isMissingNode() ? null : n;
    }

    private static JsonNode analizador(String nombre) {
        JsonNode n = esquema.path("settings").path("analysis").path("analyzer").path(nombre);
        return n.isMissingNode() ? null : n;
    }

    private static List<String> filtrosDe(String analizador) {
        List<String> filtros = new ArrayList<>();
        for (JsonNode f : analizador(analizador).path("filter")) {
            filtros.add(f.asText());
        }
        return filtros;
    }
}
