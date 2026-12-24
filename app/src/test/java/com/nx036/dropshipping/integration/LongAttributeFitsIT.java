package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Un atributo largo no puede tumbar la ficha entera.
 *
 * <p><b>De dónde sale esta prueba.</b> El 2026-09-28, con 1.913 fichas esperando en el subidor, PRE empezó a
 * rechazar con «Un texto supera el largo máximo permitido (120 caracteres). Acórtalo.» y sin decir qué campo.
 * Resultó ser {@code product_attribute.attr_value}, declarada {@code varchar(120)} en la v6. El valor que la
 * desbordaba no era basura: es la lista de colores o de tallas del producto en el idioma de la ficha —«Negro,
 * Blanco, Azul marino, Gris jaspeado, ...»— y en un producto con ocho colores de nombre largo pasa de 500
 * caracteres sin esfuerzo. Medido sobre la cola real: 227 de 1.913 fichas (12 %) traían alguno, con un máximo
 * de 511.
 *
 * <p><b>Por qué se ensancha en vez de recortar en origen.</b> El dato es legítimo y el usuario lo quiere
 * entero: recortarlo dejaría al comprador media lista de colores y, peor, haría que dos productos distintos
 * acabaran con el mismo valor truncado. La tabla hermana {@code product_specification} ya guarda
 * {@code varchar(800)} para lo mismo, así que la columna estrecha era la excepción, no la regla.
 */
@Tag("catalog")
class LongAttributeFitsIT extends BaseIntegration {

    private static final String ADMIN_CATALOG = "/api/admin/catalog";
    private static final String AUTH = "Authorization";

    private String adminToken;

    @BeforeEach
    void seed() {
        adminToken = jwt.userToken("ADMIN");
        UUID category = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO category (id, slug, name_zh, position, active, source) "
                + "VALUES (?, 'ropa', '服装', 0, true, '1688')", category);
        jdbcTemplate.update("INSERT INTO category_translation (id, category_id, language, name) "
                + "VALUES (gen_random_uuid(), ?, 'es', 'Ropa')", category);
        // Sin un proveedor dado de alta el importador rechaza la fila antes de mirar el atributo,
        // y el test estaria probando otra cosa.
        jdbcTemplate.update("INSERT INTO supplier (id, external_id, source, name, country, rating, "
                + "years_active, verified, trust_pass) "
                + "VALUES (?, 'SUP-ATTR', '1688', 'Fábrica Uno', 'CN', 4.8, 5, true, true)", UUID.randomUUID());
    }

    /** 511 caracteres, el máximo real medido en la cola del subidor el 2026-09-28. */
    private static final String COLOR_LIST = ("Negro clásico, Blanco roto, Azul marino profundo, "
            + "Gris jaspeado medio, Verde militar apagado, Beige arena tostado, "
            + "Burdeos vino envejecido, Camel cuero natural, Rosa palo empolvado, "
            + "Azul celeste lavado, Mostaza curry suave, Terracota ladrillo, "
            + "Caqui piedra clara, Marrón chocolate oscuro, Granate profundo, "
            + "Verde oliva desaturado, Coral melocotón, Lavanda grisácea").repeat(1);

    @Test
    @DisplayName("una ficha con la lista entera de colores entra, no se rechaza ni se recorta")
    void aLongAttributeDoesNotBreakTheProductSheet() {
        assertThat(COLOR_LIST.length()).isGreaterThan(120);

        JsonNode res = bulk("""
                [{"categorySlug":"ropa","externalId":"BULK-ATTR-LARGO","titleEs":"Camisa de hombre",
                  "price":12.50,"shippingCny":5,"ivaCny":1,"hsCode":"610910","weightGrams":200,
                  "imageUrls":["https://cdn.nx036.test/img/attr.jpg"],
                  "attributes":[{"key":"Color","value":"%s"}]}]
                """.formatted(COLOR_LIST));

        assertThat(res.get("created").asInt()).as("la ficha no entró; el backend respondió %s", res).isEqualTo(1);
    }

    @Test
    @DisplayName("y el valor se guarda ENTERO: recortarlo perdería colores del producto")
    void theValueIsStoredInFull() {
        bulk("""
                [{"categorySlug":"ropa","externalId":"BULK-ATTR-INTEGRO","titleEs":"Camisa de hombre",
                  "price":12.50,"shippingCny":5,"ivaCny":1,"hsCode":"610910","weightGrams":200,
                  "imageUrls":["https://cdn.nx036.test/img/attr2.jpg"],
                  "attributes":[{"key":"Color","value":"%s"}]}]
                """.formatted(COLOR_LIST));

        String stored = jdbcTemplate
                .queryForObject("SELECT a.attr_value FROM product_attribute a JOIN product p ON p.id = a.product_id "
                        + "WHERE p.external_id = 'BULK-ATTR-INTEGRO'", String.class);

        assertThat(stored).isEqualTo(COLOR_LIST);
    }

    private JsonNode bulk(String jsonArray) {
        JsonNode body = client.post().uri(ADMIN_CATALOG + "/products/bulk").header(AUTH, bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(jsonArray).exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertThat(body).isNotNull();
        return body;
    }
}
