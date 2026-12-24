package com.nx036.dropshipping.catalog.infrastructure.campaign;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class NoticeProductsTest {

    private static ProductSummaryView vista(String slug) {
        return new ProductSummaryView(UUID.randomUUID(), slug, "T-" + slug, "https://img/" + slug + ".jpg",
                BigDecimal.ONE, "CNY", BigDecimal.valueOf(4.5), 0, 10, BigDecimal.ONE, "ACTIVE", BigDecimal.TEN,
                BigDecimal.TEN, "EUR", "€", "10,00 €", 5, 5, true);
    }

    private static Map<String, Object> category(String name, String slug) {
        Map<String, Object> p = new HashMap<>();
        p.put("slug", slug);
        p.put("title", "T");
        p.put("image", "https://i/x.jpg");
        p.put("price", "1 €");
        p.put("url", "https://tienda/catalog/" + slug);
        Map<String, Object> g = new HashMap<>();
        g.put("name", name);
        g.put("categoryId", UUID.randomUUID().toString());
        g.put("url", "https://tienda/catalog?categoryId=x");
        g.put("products", new ArrayList<>(Arrays.asList(p)));
        return g;
    }

    @Test
    void newArrivalsCarryNoStorefrontUrls() {
        List<Map<String, Object>> groups = NoticeProducts.ofNewArrivals(List.of(category("Moda", "a")));

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0)).containsKeys("name", "categoryId", "products").doesNotContainKey("url");
        assertThat(groups.get(0).get("products").toString()).doesNotContain("tienda");
    }

    @Test
    void newArrivalsSkipProductsWithoutSlugAndEmptyGroups() {
        Map<String, Object> withoutSlug = category("Vacía", " ");
        assertThat(NoticeProducts.ofNewArrivals(List.of(withoutSlug))).isEmpty();
        assertThat(NoticeProducts.ofNewArrivals(null)).isEmpty();
        Map<String, Object> withoutProducts = category("X", "a");
        withoutProducts.remove("products");
        assertThat(NoticeProducts.ofNewArrivals(List.of(withoutProducts))).isEmpty();
    }

    @Test
    void newArrivalsRespectTheCapOfTwentyGroups() {
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            many.add(category("C" + i, "p" + i));
        }

        assertThat(NoticeProducts.ofNewArrivals(many)).hasSize(NoticeProducts.MAX_GROUPS).hasSize(20);
    }

    @Test
    void viewedIsAGroupWithoutNameOrCategoryAndWithAbsolutePhoto() {
        List<Map<String, Object>> groups = NoticeProducts.fromViewed(List.of(vista("a"), vista(""), vista("b")));

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0)).doesNotContainKey("name").doesNotContainKey("categoryId");
        assertThat((List<?>) groups.get(0).get("products")).hasSize(2);
        assertThat(groups.get(0).get("products").toString()).contains("https://img/a.jpg", "10,00 €");
    }

    @Test
    void viewedWithoutProductsGivesNoGroups() {
        assertThat(NoticeProducts.fromViewed(null)).isEmpty();
        assertThat(NoticeProducts.fromViewed(List.of())).isEmpty();
        assertThat(NoticeProducts.fromViewed(List.of(vista(null)))).isEmpty();
    }
}
