package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.application.usecase.NotificationUseCase.NoticeText;
import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.domain.enums.NewProductsEmailLabel;
import com.nx036.dropshipping.domain.enums.OrderEmailLabel;
import com.nx036.dropshipping.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.domain.enums.ShipmentPhaseMessage;
import com.nx036.dropshipping.domain.enums.ViewedProductsEmailLabel;
import com.nx036.dropshipping.domain.model.PlatformNotification;
import com.nx036.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Redacta los avisos del buzón en el idioma en que se están LEYENDO.
 *
 * <p>El aviso se guarda ya escrito, en el idioma que tenía el usuario ese día; quien cambia de idioma veía la
 * bandeja a medias en uno y en otro. Aquí se vuelven a escribir los de pedido y los de productos a partir de su
 * tipo y de los datos guardados, o con sus ocho textos si los lleva ({@link #withTexts}). Lo que no se puede reconstruir —un aviso antiguo al que le falta un dato, o un
 * mensaje escrito a mano por un administrador— se queda como se guardó.
 */
@Service
@RequiredArgsConstructor
public class LocalizedNotice {

    /** Claves de {@code payload} que hacen falta para volver a redactar el aviso. */
    public static final String ORDER_NUMBER = "orderNumber";
    public static final String TAXES_ON_DELIVERY = "taxesOnDelivery";
    public static final String PARCEL_NO = "parcelNo";
    public static final String PARCEL_COUNT = "parcelCount";
    private static final String GROUPS = "groups";
    private static final String PRODUCTS = "products";
    private static final String SLUG = "slug";
    private static final String CATEGORY_ID = "categoryId";

    /** Los ocho textos ({@link #withTexts}); son de la bandeja y no salen de ella. */
    public static final String TEXTS = "textos";
    private static final String TITLE = "title";
    private static final String BODY = "body";

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;

    public List<PlatformNotification> en(String lang, List<PlatformNotification> notices) {
        Map<String, String> titulos = productTitles(lang, notices);
        Map<String, String> categorias = categoryNames(lang, notices);
        return notices.stream().map(a -> redacta(lang, a, titulos, categorias)).toList();
    }

    private static PlatformNotification redacta(String lang, PlatformNotification notice, Map<String, String> titulos,
            Map<String, String> categorias) {
        Map<String, Object> data = notice.getPayload() == null ? Map.of() : notice.getPayload();
        if (data.containsKey(TEXTS)) {
            return fromItsTexts(lang, notice, data);
        }
        String kind = notice.getEventType() == null ? "" : notice.getEventType();
        return switch (kind) {
            case "NEW_PRODUCTS" -> notice.withTitle(NewProductsEmailLabel.TITLE.of(lang))
                    .withBody(NewProductsEmailLabel.INTRO.of(lang)).withPayload(traducidos(data, titulos, categorias));
            case "VIEWED_PRODUCTS" -> notice.withTitle(ViewedProductsEmailLabel.TITLE.of(lang))
                    .withBody(ViewedProductsEmailLabel.INTRO.of(lang))
                    .withPayload(traducidos(data, titulos, categorias));
            default -> ofOrder(lang, notice, kind, data);
        };
    }

    /**
     * El {@code payload} con el aviso escrito en los ocho idiomas. Para lo que no se puede rehacer desde el tipo: el
     * anuncio de una campaña (que puede cambiar o borrarse) y los avisos de afiliado (con sus importes de ese día).
     */
    public static Map<String, Object> withTexts(Function<String, NoticeText> textByLanguage) {
        Map<String, Object> texts = new HashMap<>();
        for (String language : Languages.SOPORTADOS) {
            NoticeText text = textByLanguage.apply(language);
            texts.put(language, Map.of(TITLE, text.title(), BODY, text.body()));
        }
        return Map.of(TEXTS, texts);
    }

    private static PlatformNotification fromItsTexts(String lang, PlatformNotification notice,
            Map<String, Object> data) {
        Map<String, Object> withoutTexts = new LinkedHashMap<>(data);
        Object texts = withoutTexts.remove(TEXTS);
        PlatformNotification cleaned = notice.withPayload(withoutTexts);
        return texts instanceof Map<?, ?> byLanguage
                && byLanguage.get(Languages.shortened(lang)) instanceof Map<?, ?> text
                && text.get(TITLE) instanceof String titulo && text.get(BODY) instanceof String body
                        ? cleaned.withTitle(titulo).withBody(body)
                        : cleaned;
    }

    private static PlatformNotification ofOrder(String lang, PlatformNotification notice, String kind,
            Map<String, Object> data) {
        if (!(data.get(ORDER_NUMBER) instanceof String order) || order.isBlank()) {
            return notice;
        }
        return switch (kind) {
            case "ORDER_PAID" -> notice.withTitle(OrderEmailLabel.PAID_TITLE.of(lang))
                    .withBody(OrderEmailLabel.PAID_BODY.of(lang, order));
            case "ORDER_REFUNDED" -> notice.withTitle(OrderEmailLabel.REFUNDED_TITLE.of(lang))
                    .withBody(OrderEmailLabel.REFUNDED_INAPP_BODY.of(lang, order));
            case "ORDER_PARCEL_DELIVERED" ->
                data.get(PARCEL_NO) instanceof Number numero && data.get(PARCEL_COUNT) instanceof Number total
                        ? notice.withTitle(ShipmentPhaseMessage.PARCEL_DELIVERED.title(lang))
                                .withBody(packageBody(lang, order, numero.intValue(), total.intValue()))
                        : notice;
            default -> ofPhase(lang, notice, kind, order, data.get(TAXES_ON_DELIVERY));
        };
    }

    private static PlatformNotification ofPhase(String lang, PlatformNotification notice, String kind, String order,
            Object taxes) {
        ShipmentPhase phase = ShipmentPhase.fromEvent(kind);
        ShipmentPhaseMessage message = ShipmentPhaseMessage.of(phase);
        // Sin el dato no se sabe si llevaba el recordatorio del impuesto: perderlo al traducir sería peor que
        // enseñarlo en el idioma en que se guardó.
        if (message == null || (taxes == null && message.rememberTax())) {
            return notice;
        }
        return notice.withTitle(message.title(lang))
                .withBody(phaseBody(lang, message, order, Boolean.TRUE.equals(taxes)));
    }

    /** El cuerpo del aviso de una fase, con el recordatorio del impuesto si toca. Es el que se guarda y el que se lee. */
    public static String phaseBody(String lang, ShipmentPhaseMessage message, String order, boolean onDelivery) {
        String body = message.body(lang, order);
        return onDelivery && message.rememberTax() ? body + " " + ShipmentPhaseMessage.ddu(lang) : body;
    }

    /** El cuerpo de «ha llegado uno de tus paquetes», con «Paquete 2 de 3» al final. */
    public static String packageBody(String lang, String order, int numero, int total) {
        return ShipmentPhaseMessage.PARCEL_DELIVERED.body(lang, order) + " "
                + ShipmentPhaseMessage.parcel(lang, numero, total);
    }

    /* ============ Los productos que lleva el aviso ============ */

    private Map<String, String> productTitles(String lang, List<PlatformNotification> notices) {
        Set<String> slugs = new HashSet<>();
        for (Map<String, Object> product : productsOf(notices)) {
            if (product.get(SLUG) instanceof String slug) {
                slugs.add(slug);
            }
        }
        return slugs.isEmpty() ? Map.of() : byKey(productRepository.titlesBySlug(slugs, lang));
    }

    private Map<String, String> categoryNames(String lang, List<PlatformNotification> notices) {
        Set<UUID> ids = new HashSet<>();
        for (Map<String, Object> group : groupsOf(notices)) {
            UUID id = uuid(group.get(CATEGORY_ID));
            if (id != null) {
                ids.add(id);
            }
        }
        return ids.isEmpty() ? Map.of() : byKey(categoryRepository.namesById(ids, lang));
    }

    private static Map<String, String> byKey(List<Object[]> rows) {
        Map<String, String> map = new HashMap<>();
        for (Object[] fila : rows) {
            if (fila[1] instanceof String text && !text.isBlank()) {
                map.put(String.valueOf(fila[0]), text);
            }
        }
        return map;
    }

    private static Map<String, Object> traducidos(Map<String, Object> data, Map<String, String> titulos,
            Map<String, String> categorias) {
        if (!data.containsKey(GROUPS)) {
            return data;
        }
        Map<String, Object> copy = new LinkedHashMap<>(data);
        copy.put(GROUPS, maps(data.get(GROUPS)).stream().map(group -> {
            Map<String, Object> g = with(group, "name", categorias, CATEGORY_ID);
            g.put(PRODUCTS, maps(group.get(PRODUCTS)).stream().map(p -> with(p, TITLE, titulos, SLUG)).toList());
            return g;
        }).toList());
        return copy;
    }

    /** Copia de {@code origen} con {@code campo} traducido, si hay traducción para su {@code clave}. */
    private static Map<String, Object> with(Map<String, Object> origen, String campo, Map<String, String> texts,
            String clave) {
        Map<String, Object> copy = new LinkedHashMap<>(origen);
        String text = texts.get(String.valueOf(origen.get(clave)));
        if (text != null) {
            copy.put(campo, text);
        }
        return copy;
    }

    private static List<Map<String, Object>> groupsOf(List<PlatformNotification> notices) {
        return aplana(notices, a -> a.getPayload() == null ? null : a.getPayload().get(GROUPS));
    }

    private static List<Map<String, Object>> productsOf(List<PlatformNotification> notices) {
        return aplana(groupsOf(notices), g -> g.get(PRODUCTS));
    }

    private static <T> List<Map<String, Object>> aplana(Collection<T> origen, Function<T, Object> lista) {
        List<Map<String, Object>> allOnes = new ArrayList<>();
        origen.forEach(o -> allOnes.addAll(maps(lista.apply(o))));
        return allOnes;
    }

    /** El JSON guardado como lista de objetos; lo que no lo sea se descarta. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object valor) {
        if (!(valor instanceof List<?> lista)) {
            return List.of();
        }
        return lista.stream().filter(Map.class::isInstance).map(m -> (Map<String, Object>) m).toList();
    }

    private static UUID uuid(Object valor) {
        try {
            return valor == null ? null : UUID.fromString(valor.toString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
