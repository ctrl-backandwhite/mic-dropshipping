package com.nx036.dropshipping.catalog.infrastructure.integration.search;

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
class ProductIndexSynonymsTest {

    /** Los que tienen analizador propio. El chino va aparte: su campo usa el analizador {@code cjk}. */
    private static final List<String> LANGUAGES = List.of("es", "en", "pt", "fr", "it", "de", "nl");

    private static JsonNode schema;

    @BeforeAll
    static void readsTheSchema() throws IOException {
        try (InputStream in = ProductIndexSynonymsTest.class.getResourceAsStream("/opensearch/products-index.json")) {
            assertThat(in).as("el esquema del índice tiene que estar en el classpath").isNotNull();
            schema = new ObjectMapper().readTree(in);
        }
    }

    @Test
    @DisplayName("cada idioma tiene su diccionario y su analizador de búsqueda")
    void eachLanguageHasItsDictionary() {
        for (String language : LANGUAGES) {
            assertThat(filter("nx_syn_" + language)).as("falta el diccionario de %s", language).isNotNull();
            assertThat(analyzer("nx_" + language + "_search")).as("falta el analizador de búsqueda de %s", language)
                    .isNotNull();
        }
    }

    @Test
    @DisplayName("el campo del título usa el analizador CON sinónimos al buscar")
    void theTitleSearchesWithSynonyms() {
        for (String language : LANGUAGES) {
            JsonNode campo = schema.path("mappings").path("properties")
                    .path("title" + Character.toUpperCase(language.charAt(0)) + language.substring(1));
            assertThat(campo.isMissingNode()).as("falta el campo del título de %s", language).isFalse();
            // El de indexar NO lleva sinónimos: expandirlos al guardar multiplicaría el índice y haría
            // imposible distinguir después qué palabra traía de verdad el título.
            assertThat(campo.path("analyzer").asText()).isEqualTo("nx_" + language);
            assertThat(campo.path("search_analyzer").asText()).as("el título de %s busca sin sinónimos", language)
                    .isEqualTo("nx_" + language + "_search");
        }
    }

    /** EL control de esta clase: el orden es lo que se rompe sin avisar. */
    @Test
    @DisplayName("el filtro de sinónimos va tras el plegado y antes del stemmer")
    void theOrderOfTheFilters() {
        for (String language : LANGUAGES) {
            List<String> filters = filtersOf("nx_" + language + "_search");
            int folding = filters.indexOf("asciifolding");
            int synonyms = filters.indexOf("nx_syn_" + language);
            int stemmer = filters.indexOf("nx_stem_" + language);
            assertThat(synonyms).as("en %s los sinónimos no están en la cadena", language).isNotNegative();
            assertThat(synonyms).as("en %s los sinónimos van ANTES del plegado", language).isGreaterThan(folding);
            assertThat(synonyms).as("en %s los sinónimos van DESPUÉS del stemmer", language).isLessThan(stemmer);
        }
    }

    /**
     * Una regla con acentos o mayúsculas no casa NUNCA: por la cadena ya viene en minúscula y plegada.
     * Es el error que no se ve, porque el índice se crea igual y la búsqueda simplemente no expande.
     */
    @Test
    @DisplayName("ninguna regla lleva acentos ni mayúsculas")
    void theRulesComeFolded() {
        List<String> badOnes = new ArrayList<>();
        for (String language : LANGUAGES) {
            for (JsonNode rule : filter("nx_syn_" + language).path("synonyms")) {
                String text = rule.asText();
                String folding = Normalizer.normalize(text, Normalizer.Form.NFD)
                        .replaceAll("\\p{InCombiningDiacriticalMarks}+", "").toLowerCase();
                if (!text.equals(folding)) {
                    badOnes.add(language + ": " + text);
                }
            }
        }
        assertThat(badOnes).as("reglas que no casarán por llevar acento o mayúscula").isEmpty();
    }

    /**
     * Tolerante a propósito: una regla mal escrita no debe impedir CREAR el índice. Sin esto, un error
     * de dedo en el diccionario deja el escaparate sin buscador en el siguiente despliegue.
     */
    @Test
    @DisplayName("los diccionarios son tolerantes a una regla mal escrita")
    void theDictionariesAreLenient() {
        for (String language : LANGUAGES) {
            assertThat(filter("nx_syn_" + language).path("lenient").asBoolean())
                    .as("el diccionario de %s no es tolerante", language).isTrue();
        }
    }

    /** El chino no entra aquí, y conviene que la ausencia sea deliberada y no un olvido. */
    @Test
    @DisplayName("el chino no lleva diccionario de sinónimos")
    void chineseHasNoDictionary() {
        assertThat(filter("nx_syn_zh")).isNull();
        assertThat(schema.path("mappings").path("properties").path("titleZh").path("analyzer").asText())
                .isEqualTo("cjk");
    }

    private static JsonNode filter(String name) {
        JsonNode n = schema.path("settings").path("analysis").path("filter").path(name);
        return n.isMissingNode() ? null : n;
    }

    private static JsonNode analyzer(String name) {
        JsonNode n = schema.path("settings").path("analysis").path("analyzer").path(name);
        return n.isMissingNode() ? null : n;
    }

    private static List<String> filtersOf(String analyzer) {
        List<String> filters = new ArrayList<>();
        for (JsonNode f : analyzer(analyzer).path("filter")) {
            filters.add(f.asText());
        }
        return filters;
    }
}
