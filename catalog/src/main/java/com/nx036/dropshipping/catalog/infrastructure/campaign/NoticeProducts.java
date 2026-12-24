package com.nx036.dropshipping.catalog.infrastructure.campaign;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Forma única de los productos que lleva el aviso de la bandeja ({@code payload.groups}), compartida por
 * «Nuevos productos disponibles hoy» y «Sigue donde lo dejaste» para que las dos campañas no se separen.
 *
 * <p>Contrato: {@code [ { name?, categoryId?, products: [ { slug, title, image, price } ] } ]}. Solo guarda el
 * slug y la URL absoluta de la foto: nada de URLs del escaparate, cada cliente compone la ruta de su entorno.
 */
public final class NoticeProducts {

    /** Tope de seguridad de grupos: el correo de novedades no limita las categorías. */
    static final int MAX_GROUPS = 20;

    private NoticeProducts() {
    }

    /**
     * Grupos del aviso de novedades a partir del modelo del correo (categorías con {@code name}, {@code categoryId}
     * y {@code products} con {@code slug/title/image/price}). Omite productos sin slug y grupos que se quedan
     * vacíos.
     */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> deNovedades(List<Map<String, Object>> categorias) {
        List<Map<String, Object>> groups = new ArrayList<>();
        if (categorias == null) {
            return groups;
        }
        for (Map<String, Object> category : categorias) {
            if (groups.size() >= MAX_GROUPS) {
                break;
            }
            List<Map<String, Object>> products = new ArrayList<>();
            Object origen = category.get("products");
            if (origen instanceof List<?> lista) {
                for (Object o : lista) {
                    Map<String, Object> p = (Map<String, Object>) o;
                    anade(products, (String) p.get("slug"), (String) p.get("title"), (String) p.get("image"),
                            (String) p.get("price"));
                }
            }
            if (products.isEmpty()) {
                continue;
            }
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("name", category.get("name"));
            group.put("categoryId", category.get("categoryId"));
            group.put("products", products);
            groups.add(group);
        }
        return groups;
    }

    /** Un único grupo, sin nombre ni categoría, con los productos vistos; vacío si ninguno tiene slug. */
    public static List<Map<String, Object>> fromViewed(List<ProductSummaryView> products) {
        List<Map<String, Object>> lista = new ArrayList<>();
        if (products != null) {
            for (ProductSummaryView p : products) {
                anade(lista, p.slug(), p.title(), p.mainImage(), p.displayFormatted());
            }
        }
        if (lista.isEmpty()) {
            return List.of();
        }
        Map<String, Object> group = new LinkedHashMap<>();
        group.put("products", lista);
        return List.of(group);
    }

    private static void anade(List<Map<String, Object>> destination, String slug, String title, String image,
            String price) {
        if (slug == null || slug.isBlank()) {
            return;
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("slug", slug);
        item.put("title", title);
        item.put("image", image);
        item.put("price", price);
        destination.add(item);
    }
}
