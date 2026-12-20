package com.nexaplatform.dropshipping.infrastructure.integration.search;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.generic.Body;
import org.opensearch.client.opensearch.generic.Request;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Esquema del índice de productos: analizadores por idioma y mapping de campos.
 *
 * <p><b>Por qué existe.</b> El índice original se creaba con el analizador {@code standard} para todos los
 * títulos, así que la búsqueda multilingüe fallaba de dos formas simétricas: <em>no encontraba</em> lo que
 * debía (buscar "cana" no casaba "caña", "botas" no casaba "bota") y <em>encontraba de más</em> (sin
 * segmentación real del chino). Aquí cada idioma recibe su analizador — minúsculas, folding de acentos,
 * stopwords y stemmer propios — y el chino el analizador {@code cjk} (bigramas), que es el que de verdad
 * segmenta un texto sin espacios. La definición vive en {@code resources/opensearch/products-index.json}
 * porque un mapping con 8 idiomas es mucho más legible como JSON que como DSL encadenado.
 *
 * <p><b>Versionado.</b> El mapping de un índice NO se puede cambiar en caliente: añadir un analizador a un
 * campo existente exige un índice nuevo. Por eso el nombre físico lleva la versión del esquema
 * ({@code products-v2}). Al subir {@link #VERSION} se crea un índice nuevo, vacío, y el arranque lanza el
 * reindexado; mientras tanto la búsqueda cae al fallback SQL, que nunca depende de OpenSearch. El índice de
 * la versión anterior se queda ahí a propósito: no se borra nada automáticamente, se retira a mano cuando
 * la nueva versión está verificada.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProductIndexSchema {

    /**
     * Versión del esquema. Subirla ⇒ índice nuevo + reindexado (ver arriba).
     *
     * <p>v7: campo nuevo {@code stockCountries} (keyword): los países donde está físicamente el producto. El
     * filtro por país NO lo resuelve el buscador sino la BD (como el resto de filtros), pero el documento
     * del índice tiene que llevarlo para que {@code /api/search} lo devuelva y el filtro pueda pasar a
     * OpenSearch sin reindexar otra vez. Un campo nuevo exige índice nuevo: el arranque lo reindexa.
     *
     * <p>v6: {@code titleAll} no unificaba los anglicismos. Ese campo reúne los siete idiomas y por eso no
     * puede llevar stemmer —no sabe en qué lengua está cada texto—, pero {@code nx_foreign} sí le vale: son
     * reglas sobre palabras inglesas (shorts, jeans, leggings, sneakers) que se escriben igual en todos los
     * idiomas del catálogo. Sin él, «short» y «shorts» eran términos DISTINTOS en {@code titleAll} aunque el
     * campo del idioma sí los unificara, y como la consulta pregunta a los dos, el plural encontraba una
     * fracción de lo que encontraba el singular: en francés, 341 resultados frente a 1.022.
     *
     * <p>v5: el sinónimo «deportivas» sacaba resultados que no eran calzado. En español «deportivas» sí
     * significa zapatillas, pero el stemmer la reduce a {@code deport} — exactamente la misma raíz que el
     * ADJETIVO «deportivo/a», que llevan miles de prendas. Buscar «zapatilla» expandía a {@code deport} y
     * devolvía conjuntos deportivos, sets de niño y pantalones de yoga. Se retira del grupo; quedan
     * zapatillas, sneakers, tenis y «zapatos deportivos» (dos palabras, que solo casa como frase). Los
     * demás sinónimos se comprobaron uno a uno y sí funcionan: «pollera» trae faldas, «casaca» chaquetas
     * y «cartera» bolsos.
     *
     * <p>v4: singular y plural dejaban de encontrar lo mismo. Dos causas, ambas medidas sobre el catálogo:
     * <ul>
     *   <li><b>{@code nx_foreign} es un {@code stemmer_override}</b>, y un override marca el token como YA
     *       PROCESADO: el stemmer posterior no vuelve a tocarlo. Las reglas estaban escritas como
     *       «blazers ⇒ blazer», de modo que el plural se quedaba en {@code blazer} mientras el singular se
     *       reducía a {@code blaz} — buscar «blazer» NO encontraba los «blazers» (265 resultados frente a
     *       532). Ahora cada regla apunta a la RAÍZ del singular. Y las palabras que el stemmer español ya
     *       unifica solo (polo, pijama, hoodie) se RETIRAN del override, donde únicamente estorbaban:
     *       «pijama» devolvía 73 resultados y «pijamas», 1.</li>
     *   <li><b>Los sinónimos estaban solo en plural</b>: «zapatillas» encontraba sneakers y tenis, y
     *       «zapatilla» no encontraba ninguno. Se añaden las formas en singular.</li>
     * </ul>
     *
     * <p>v3: {@code titleAll} pasa del analizador {@code nx_plain} al nuevo {@code nx_all}, que sí filtra
     * palabras vacías. Antes no lo hacía, y como ese campo reúne los siete idiomas, cada "de", "con",
     * "with" o "mit" de la consulta contaba como término propio: buscar «de traje de» casaba con 5.247
     * productos por ese solo campo, frente a los 77 del campo del idioma. El resultado correcto seguía
     * saliendo, pero enterrado.
     */
    public static final String VERSION = "v7";

    private static final String DEFINITION = "opensearch/products-index.json";

    /** Los que llevan diccionario de sinónimos. El chino no: su campo usa el analizador {@code cjk}. */
    private static final List<String> IDIOMAS_CON_SINONIMOS = List.of("es", "en", "pt", "fr", "it", "de", "nl");

    private final OpenSearchClient client;

    /** Nombre físico versionado a partir del nombre lógico configurado ({@code products} → {@code products-v2}). */
    public String indexName(String logicalName) {
        return logicalName + "-" + VERSION;
    }

    /**
     * Crea el índice con sus analizadores si todavía no existe.
     *
     * @return {@code true} si lo acaba de crear (⇒ está vacío y hay que reindexar), {@code false} si ya estaba.
     * @throws IOException si OpenSearch no responde — lo trata quien llama; un buscador caído degrada la
     *                     búsqueda al fallback SQL, nunca impide arrancar.
     */
    public boolean createIfMissing(String logicalName) throws IOException {
        String index = indexName(logicalName);
        if (exists(index)) {
            avisaSiNoLoCreamosNosotros(index);
            avisaSiFaltanLosSinonimos(index);
            return false;
        }
        String body = new ClassPathResource(DEFINITION).getContentAsString(StandardCharsets.UTF_8);
        Request request = Requests.builder().endpoint("/" + index).method("PUT").json(body).build();
        try (Response response = client.generic().execute(request)) {
            if (response.getStatus() >= 300) {
                String detail = response.getBody().map(Body::bodyAsString).orElse("(sin cuerpo)");
                log.error("No se pudo crear el índice '{}' ({}): {}", index, response.getStatus(), detail);
                return false;
            }
        }
        log.info("::> [SEARCH] índice '{}' creado con analizadores multilingües — pendiente de reindexar", index);
        return true;
    }

    /**
     * Avisa, y muy fuerte, si el índice que hay NO lo creó esta plantilla.
     *
     * <p><b>Por qué hace falta (12-oct-2026).</b> OpenSearch CREA un índice solo en cuanto alguien
     * escribe un documento en uno que no existe, y lo crea deduciendo los tipos. Si una indexación se
     * adelanta a este arranque, el índice nace sin analizadores y con {@code status} como {@code text}
     * en vez de {@code keyword}. Entonces el filtro {@code term status=ACTIVE} de toda búsqueda no casa
     * con NADA y el buscador devuelve cero siempre.
     *
     * <p>Eso es exactamente lo que pasó en producción, y lo peor no es el fallo: es que nadie se
     * enteró. {@code createIfMissing} veía el índice, decía «ya estaba» y seguía; el catálogo funcionaba
     * porque el listado va por SQL; y la búsqueda devolvía vacío sin un solo error en el registro. Se
     * descubrió porque un comprador lo reportó.
     *
     * <p>No se borra ni se recrea solo a propósito: eso purgaría un índice de producción en un arranque.
     * Se AVISA con lo que hay que hacer, que es borrarlo y reiniciar para que nazca de la plantilla.
     */
    /**
     * Avisa si al índice que hay le faltan los analizadores de búsqueda con sinónimos.
     *
     * <p>Los sinónimos de los siete idiomas latinos se aplican AL BUSCAR, no al indexar, así que
     * añadirlos a un índice que ya existe no obliga a reindexar: basta actualizar sus ajustes. Pero eso
     * no se puede hacer desde aquí —añadir un analizador exige CERRAR el índice, y en producción hay
     * varias réplicas que lo intentarían a la vez mientras el escaparate busca—, de modo que se aplica
     * con {@code scripts/aplica_sinonimos_idiomas.sh} y esto solo delata que falta.
     *
     * <p>Sin el aviso la carencia es invisible: teclear «trainers», «baskets» o «turnschuhe» devuelve
     * cero, que es indistinguible de «no hay ese producto».
     */
    private void avisaSiFaltanLosSinonimos(String index) {
        try (Response r = client.generic()
                .execute(Requests.builder().endpoint("/" + index + "/_settings").method("GET").build())) {
            String cuerpo = r.getBody().map(Body::bodyAsString).orElse("");
            List<String> faltan = IDIOMAS_CON_SINONIMOS.stream()
                    .filter(idioma -> !cuerpo.contains("nx_" + idioma + "_search")).toList();
            if (!faltan.isEmpty()) {
                log.warn("::> [SEARCH] al índice '{}' le faltan los analizadores de sinónimos de {}: en esos "
                        + "idiomas un sinónimo devolverá CERO. Se aplican sin reindexar con "
                        + "scripts/aplica_sinonimos_idiomas.sh", index, faltan);
            }
        } catch (Exception e) {
            log.warn("No se pudieron comprobar los analizadores de '{}': {}", index, e.getMessage());
        }
    }

    private void avisaSiNoLoCreamosNosotros(String index) {
        try (Response r = client.generic()
                .execute(Requests.builder().endpoint("/" + index + "/_mapping/field/status").method("GET").build())) {
            String cuerpo = r.getBody().map(Body::bodyAsString).orElse("");
            if (!cuerpo.contains("\"type\":\"keyword\"")) {
                log.error("::> [SEARCH] el índice '{}' NO nació de la plantilla: 'status' no es keyword, así que "
                        + "el filtro de visibilidad no casa y la búsqueda devolverá CERO siempre. Lo habrá creado "
                        + "una indexación adelantada. Se arregla borrando el índice y reiniciando, para que se "
                        + "cree con sus analizadores y se repueble.", index);
            }
        } catch (Exception e) {
            log.warn("No se pudo comprobar el mapping de '{}': {}", index, e.getMessage());
        }
    }

    /** ¿Existe ya el índice? Se pregunta con HEAD para no traerse el mapping entero. */
    private boolean exists(String index) throws IOException {
        try (Response response = client.generic()
                .execute(Requests.builder().endpoint("/" + index).method("HEAD").build())) {
            return response.getStatus() == 200;
        }
    }
}
