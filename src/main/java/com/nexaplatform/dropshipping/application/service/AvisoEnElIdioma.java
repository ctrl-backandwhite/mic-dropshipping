package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase.TextoDeAviso;
import com.nexaplatform.dropshipping.domain.enums.Idiomas;
import com.nexaplatform.dropshipping.domain.enums.NewProductsEmailLabel;
import com.nexaplatform.dropshipping.domain.enums.OrderEmailLabel;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhaseMessage;
import com.nexaplatform.dropshipping.domain.enums.ViewedProductsEmailLabel;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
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
 * tipo y de los datos guardados, o con sus ocho textos si los lleva ({@link #conTextos}). Lo que no se puede reconstruir —un aviso antiguo al que le falta un dato, o un
 * mensaje escrito a mano por un administrador— se queda como se guardó.
 */
@Service
@RequiredArgsConstructor
public class AvisoEnElIdioma {

    /** Claves de {@code payload} que hacen falta para volver a redactar el aviso. */
    public static final String ORDER_NUMBER = "orderNumber";
    public static final String TAXES_ON_DELIVERY = "taxesOnDelivery";
    public static final String PARCEL_NO = "parcelNo";
    public static final String PARCEL_COUNT = "parcelCount";
    private static final String GROUPS = "groups";
    private static final String PRODUCTS = "products";
    private static final String SLUG = "slug";
    private static final String CATEGORY_ID = "categoryId";

    /** Los ocho textos ({@link #conTextos}); son de la bandeja y no salen de ella. */
    public static final String TEXTOS = "textos";
    private static final String TITLE = "title";
    private static final String BODY = "body";

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;

    public List<PlatformNotification> en(String lang, List<PlatformNotification> avisos) {
        Map<String, String> titulos = titulosDeProducto(lang, avisos);
        Map<String, String> categorias = nombresDeCategoria(lang, avisos);
        return avisos.stream().map(a -> redacta(lang, a, titulos, categorias)).toList();
    }

    private static PlatformNotification redacta(String lang, PlatformNotification aviso, Map<String, String> titulos,
            Map<String, String> categorias) {
        Map<String, Object> datos = aviso.getPayload() == null ? Map.of() : aviso.getPayload();
        if (datos.containsKey(TEXTOS)) {
            return deSusTextos(lang, aviso, datos);
        }
        String tipo = aviso.getEventType() == null ? "" : aviso.getEventType();
        return switch (tipo) {
            case "NEW_PRODUCTS" -> aviso.withTitle(NewProductsEmailLabel.TITLE.of(lang))
                    .withBody(NewProductsEmailLabel.INTRO.of(lang)).withPayload(traducidos(datos, titulos, categorias));
            case "VIEWED_PRODUCTS" -> aviso.withTitle(ViewedProductsEmailLabel.TITLE.of(lang))
                    .withBody(ViewedProductsEmailLabel.INTRO.of(lang))
                    .withPayload(traducidos(datos, titulos, categorias));
            default -> deUnPedido(lang, aviso, tipo, datos);
        };
    }

    /**
     * El {@code payload} con el aviso escrito en los ocho idiomas. Para lo que no se puede rehacer desde el tipo: el
     * anuncio de una campaña (que puede cambiar o borrarse) y los avisos de afiliado (con sus importes de ese día).
     */
    public static Map<String, Object> conTextos(Function<String, TextoDeAviso> textoPorIdioma) {
        Map<String, Object> textos = new HashMap<>();
        for (String idioma : Idiomas.SOPORTADOS) {
            TextoDeAviso texto = textoPorIdioma.apply(idioma);
            textos.put(idioma, Map.of(TITLE, texto.title(), BODY, texto.body()));
        }
        return Map.of(TEXTOS, textos);
    }

    private static PlatformNotification deSusTextos(String lang, PlatformNotification aviso,
            Map<String, Object> datos) {
        Map<String, Object> sinTextos = new LinkedHashMap<>(datos);
        Object textos = sinTextos.remove(TEXTOS);
        PlatformNotification limpio = aviso.withPayload(sinTextos);
        return textos instanceof Map<?, ?> porIdioma && porIdioma.get(Idiomas.corto(lang)) instanceof Map<?, ?> texto
                && texto.get(TITLE) instanceof String titulo && texto.get(BODY) instanceof String cuerpo
                        ? limpio.withTitle(titulo).withBody(cuerpo)
                        : limpio;
    }

    private static PlatformNotification deUnPedido(String lang, PlatformNotification aviso, String tipo,
            Map<String, Object> datos) {
        if (!(datos.get(ORDER_NUMBER) instanceof String pedido) || pedido.isBlank()) {
            return aviso;
        }
        return switch (tipo) {
            case "ORDER_PAID" -> aviso.withTitle(OrderEmailLabel.PAID_TITLE.of(lang))
                    .withBody(OrderEmailLabel.PAID_BODY.of(lang, pedido));
            case "ORDER_REFUNDED" -> aviso.withTitle(OrderEmailLabel.REFUNDED_TITLE.of(lang))
                    .withBody(OrderEmailLabel.REFUNDED_INAPP_BODY.of(lang, pedido));
            case "ORDER_PARCEL_DELIVERED" ->
                datos.get(PARCEL_NO) instanceof Number numero && datos.get(PARCEL_COUNT) instanceof Number total
                        ? aviso.withTitle(ShipmentPhaseMessage.PARCEL_DELIVERED.title(lang))
                                .withBody(cuerpoDelPaquete(lang, pedido, numero.intValue(), total.intValue()))
                        : aviso;
            default -> deUnaFase(lang, aviso, tipo, pedido, datos.get(TAXES_ON_DELIVERY));
        };
    }

    private static PlatformNotification deUnaFase(String lang, PlatformNotification aviso, String tipo, String pedido,
            Object impuestos) {
        ShipmentPhase fase = ShipmentPhase.deEvento(tipo);
        ShipmentPhaseMessage mensaje = ShipmentPhaseMessage.of(fase);
        // Sin el dato no se sabe si llevaba el recordatorio del impuesto: perderlo al traducir sería peor que
        // enseñarlo en el idioma en que se guardó.
        if (mensaje == null || (impuestos == null && mensaje.recuerdaElImpuesto())) {
            return aviso;
        }
        return aviso.withTitle(mensaje.title(lang))
                .withBody(cuerpoDeLaFase(lang, mensaje, pedido, Boolean.TRUE.equals(impuestos)));
    }

    /** El cuerpo del aviso de una fase, con el recordatorio del impuesto si toca. Es el que se guarda y el que se lee. */
    public static String cuerpoDeLaFase(String lang, ShipmentPhaseMessage mensaje, String pedido, boolean alRecibir) {
        String cuerpo = mensaje.body(lang, pedido);
        return alRecibir && mensaje.recuerdaElImpuesto() ? cuerpo + " " + ShipmentPhaseMessage.ddu(lang) : cuerpo;
    }

    /** El cuerpo de «ha llegado uno de tus paquetes», con «Paquete 2 de 3» al final. */
    public static String cuerpoDelPaquete(String lang, String pedido, int numero, int total) {
        return ShipmentPhaseMessage.PARCEL_DELIVERED.body(lang, pedido) + " "
                + ShipmentPhaseMessage.parcel(lang, numero, total);
    }

    /* ============ Los productos que lleva el aviso ============ */

    private Map<String, String> titulosDeProducto(String lang, List<PlatformNotification> avisos) {
        Set<String> slugs = new HashSet<>();
        for (Map<String, Object> producto : productosDe(avisos)) {
            if (producto.get(SLUG) instanceof String slug) {
                slugs.add(slug);
            }
        }
        return slugs.isEmpty() ? Map.of() : porClave(productRepository.titulosPorSlug(slugs, lang));
    }

    private Map<String, String> nombresDeCategoria(String lang, List<PlatformNotification> avisos) {
        Set<UUID> ids = new HashSet<>();
        for (Map<String, Object> grupo : gruposDe(avisos)) {
            UUID id = uuid(grupo.get(CATEGORY_ID));
            if (id != null) {
                ids.add(id);
            }
        }
        return ids.isEmpty() ? Map.of() : porClave(categoryRepository.nombresPorId(ids, lang));
    }

    private static Map<String, String> porClave(List<Object[]> filas) {
        Map<String, String> mapa = new HashMap<>();
        for (Object[] fila : filas) {
            if (fila[1] instanceof String texto && !texto.isBlank()) {
                mapa.put(String.valueOf(fila[0]), texto);
            }
        }
        return mapa;
    }

    private static Map<String, Object> traducidos(Map<String, Object> datos, Map<String, String> titulos,
            Map<String, String> categorias) {
        if (!datos.containsKey(GROUPS)) {
            return datos;
        }
        Map<String, Object> copia = new LinkedHashMap<>(datos);
        copia.put(GROUPS, mapas(datos.get(GROUPS)).stream().map(grupo -> {
            Map<String, Object> g = con(grupo, "name", categorias, CATEGORY_ID);
            g.put(PRODUCTS, mapas(grupo.get(PRODUCTS)).stream().map(p -> con(p, TITLE, titulos, SLUG)).toList());
            return g;
        }).toList());
        return copia;
    }

    /** Copia de {@code origen} con {@code campo} traducido, si hay traducción para su {@code clave}. */
    private static Map<String, Object> con(Map<String, Object> origen, String campo, Map<String, String> textos,
            String clave) {
        Map<String, Object> copia = new LinkedHashMap<>(origen);
        String texto = textos.get(String.valueOf(origen.get(clave)));
        if (texto != null) {
            copia.put(campo, texto);
        }
        return copia;
    }

    private static List<Map<String, Object>> gruposDe(List<PlatformNotification> avisos) {
        return aplana(avisos, a -> a.getPayload() == null ? null : a.getPayload().get(GROUPS));
    }

    private static List<Map<String, Object>> productosDe(List<PlatformNotification> avisos) {
        return aplana(gruposDe(avisos), g -> g.get(PRODUCTS));
    }

    private static <T> List<Map<String, Object>> aplana(Collection<T> origen, Function<T, Object> lista) {
        List<Map<String, Object>> todos = new ArrayList<>();
        origen.forEach(o -> todos.addAll(mapas(lista.apply(o))));
        return todos;
    }

    /** El JSON guardado como lista de objetos; lo que no lo sea se descarta. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> mapas(Object valor) {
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
