package com.nx036.dropshipping.customs.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;

import java.util.Locale;
import java.util.UUID;

/** Con qué clave y con qué descripción se declara una mercancía. */
public final class DeclarationLine {

    private DeclarationLine() {
    }

    /**
     * La clave por la que se agrupan dos mercancías en una línea de declaración, para TODO el sistema.
     *
     * <p>Vive aquí, en un solo sitio, porque se usa en los dos extremos del mismo hecho: aquí para CONTAR
     * cuántos derechos se le cobran al cliente, y en el adaptador del transportista para EMITIR las líneas
     * de {@code declaration_info[]}. Estaba escrita dos veces —con el mismo normalizador copiado— y los
     * dos javadoc prometían que era la misma terna. No lo era: sin código HS, el cobro separaba por
     * producto y la guía agrupaba por descripción y origen, así que dos artículos sin partida con la misma
     * descripción se cobraban como dos derechos y se declaraban como uno.
     */
    public static String keyOf(String hsCode, String description, String origin, UUID productId) {
        String hs = hsCode == null ? "" : hsCode.replaceAll("[^0-9]", "");
        if (hs.length() < 6) {
            return "SIN-HS:" + productId;
        }
        return hs.substring(0, 6) + "|" + normalize(description) + "|" + normalize(origin);
    }

    /**
     * Deja el texto comparable: sin espacios de sobra y sin distinguir mayúsculas. Un «Cotton T-Shirt» y un
     * «cotton  t-shirt» son la misma mercancía descrita por dos personas distintas, y cobrar dos derechos
     * por una diferencia de tecleo sería cobrar de más.
     */
    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    }

    /**
     * Descripción con la que el producto viajará en la declaración: su título en inglés, que es el
     * {@code EName} que se le transmite al transportista.
     *
     * <p>Vive aquí, y no en cada llamante, porque la vista previa del checkout, el pedido y el despacho
     * TIENEN que contar las mismas líneas: si uno resolviera el título de otra forma, el cliente vería un
     * importe y se le cobraría otro. Todos leen el mismo producto, así que todos obtienen el mismo texto.
     */
    public static String descriptionOf(ProductEntity product) {
        if (product == null || product.getTranslations() == null) {
            return null;
        }
        return product.getTranslations().stream().filter(t -> "en".equalsIgnoreCase(t.getLanguage()))
                .map(ProductTranslationEntity::getTitle).filter(t -> t != null && !t.isBlank()).findFirst()
                .orElse(null);
    }
}
