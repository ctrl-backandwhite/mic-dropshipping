package com.nexaplatform.dropshipping.infrastructure.campaign;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ProductSummaryView;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ProductosDelAvisoTest {

    private static ProductSummaryView vista(String slug) {
        return new ProductSummaryView(UUID.randomUUID(), slug, "T-" + slug, "https://img/" + slug + ".jpg",
                BigDecimal.ONE, "CNY", BigDecimal.valueOf(4.5), 0, 10, BigDecimal.ONE, "ACTIVE", BigDecimal.TEN,
                BigDecimal.TEN, "EUR", "€", "10,00 €", 5, 5, true);
    }

    private static Map<String, Object> categoria(String nombre, String slug) {
        Map<String, Object> p = new HashMap<>();
        p.put("slug", slug);
        p.put("title", "T");
        p.put("image", "https://i/x.jpg");
        p.put("price", "1 €");
        p.put("url", "https://tienda/catalog/" + slug);
        Map<String, Object> g = new HashMap<>();
        g.put("name", nombre);
        g.put("categoryId", UUID.randomUUID().toString());
        g.put("url", "https://tienda/catalog?categoryId=x");
        g.put("products", new ArrayList<>(Arrays.asList(p)));
        return g;
    }

    @Test
    void novedadesNoLlevaUrlsDelEscaparate() {
        List<Map<String, Object>> grupos = ProductosDelAviso.deNovedades(List.of(categoria("Moda", "a")));

        assertThat(grupos).hasSize(1);
        assertThat(grupos.get(0)).containsKeys("name", "categoryId", "products").doesNotContainKey("url");
        assertThat(grupos.get(0).get("products").toString()).doesNotContain("tienda");
    }

    @Test
    void novedadesOmiteProductosSinSlugYGruposVacios() {
        Map<String, Object> sinSlug = categoria("Vacía", " ");
        assertThat(ProductosDelAviso.deNovedades(List.of(sinSlug))).isEmpty();
        assertThat(ProductosDelAviso.deNovedades(null)).isEmpty();
        Map<String, Object> sinProductos = categoria("X", "a");
        sinProductos.remove("products");
        assertThat(ProductosDelAviso.deNovedades(List.of(sinProductos))).isEmpty();
    }

    @Test
    void novedadesRespetaElTopeDeVeinteGrupos() {
        List<Map<String, Object>> muchas = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            muchas.add(categoria("C" + i, "p" + i));
        }

        assertThat(ProductosDelAviso.deNovedades(muchas)).hasSize(ProductosDelAviso.MAX_GRUPOS).hasSize(20);
    }

    @Test
    void vistosEsUnGrupoSinNombreNiCategoriaYConFotoAbsoluta() {
        List<Map<String, Object>> grupos = ProductosDelAviso.deVistos(List.of(vista("a"), vista(""), vista("b")));

        assertThat(grupos).hasSize(1);
        assertThat(grupos.get(0)).doesNotContainKey("name").doesNotContainKey("categoryId");
        assertThat((List<?>) grupos.get(0).get("products")).hasSize(2);
        assertThat(grupos.get(0).get("products").toString()).contains("https://img/a.jpg", "10,00 €");
    }

    @Test
    void vistosSinProductosNoDaGrupos() {
        assertThat(ProductosDelAviso.deVistos(null)).isEmpty();
        assertThat(ProductosDelAviso.deVistos(List.of())).isEmpty();
        assertThat(ProductosDelAviso.deVistos(List.of(vista(null)))).isEmpty();
    }
}
