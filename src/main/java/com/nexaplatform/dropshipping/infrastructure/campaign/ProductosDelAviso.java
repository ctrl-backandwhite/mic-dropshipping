package com.nexaplatform.dropshipping.infrastructure.campaign;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ProductSummaryView;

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
public final class ProductosDelAviso {

    /** Tope de seguridad de grupos: el correo de novedades no limita las categorías. */
    static final int MAX_GRUPOS = 20;

    private ProductosDelAviso() {
    }

    /**
     * Grupos del aviso de novedades a partir del modelo del correo (categorías con {@code name}, {@code categoryId}
     * y {@code products} con {@code slug/title/image/price}). Omite productos sin slug y grupos que se quedan
     * vacíos.
     */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> deNovedades(List<Map<String, Object>> categorias) {
        List<Map<String, Object>> grupos = new ArrayList<>();
        if (categorias == null) {
            return grupos;
        }
        for (Map<String, Object> categoria : categorias) {
            if (grupos.size() >= MAX_GRUPOS) {
                break;
            }
            List<Map<String, Object>> productos = new ArrayList<>();
            Object origen = categoria.get("products");
            if (origen instanceof List<?> lista) {
                for (Object o : lista) {
                    Map<String, Object> p = (Map<String, Object>) o;
                    anade(productos, (String) p.get("slug"), (String) p.get("title"), (String) p.get("image"),
                            (String) p.get("price"));
                }
            }
            if (productos.isEmpty()) {
                continue;
            }
            Map<String, Object> grupo = new LinkedHashMap<>();
            grupo.put("name", categoria.get("name"));
            grupo.put("categoryId", categoria.get("categoryId"));
            grupo.put("products", productos);
            grupos.add(grupo);
        }
        return grupos;
    }

    /** Un único grupo, sin nombre ni categoría, con los productos vistos; vacío si ninguno tiene slug. */
    public static List<Map<String, Object>> deVistos(List<ProductSummaryView> productos) {
        List<Map<String, Object>> lista = new ArrayList<>();
        if (productos != null) {
            for (ProductSummaryView p : productos) {
                anade(lista, p.slug(), p.title(), p.mainImage(), p.displayFormatted());
            }
        }
        if (lista.isEmpty()) {
            return List.of();
        }
        Map<String, Object> grupo = new LinkedHashMap<>();
        grupo.put("products", lista);
        return List.of(grupo);
    }

    private static void anade(List<Map<String, Object>> destino, String slug, String title, String image,
            String price) {
        if (slug == null || slug.isBlank()) {
            return;
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("slug", slug);
        item.put("title", title);
        item.put("image", image);
        item.put("price", price);
        destino.add(item);
    }
}
