package com.nx036.dropshipping.messaging.infrastructure.email;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * La paleta de los correos, en UN solo sitio.
 *
 * <p>Es la del tema claro del escaparate ({@code front-nx036/src/styles.css} y
 * {@code docs/design-tokens.md}). Quien abre un correo lo compara con la web de la que viene, y antes cada
 * plantilla llevaba sus colores escritos a mano: se habían quedado en un azul que la web ya no usa y
 * ninguna prueba lo notaba porque cada fichero era coherente consigo mismo. Ahora las plantillas piden el
 * color por nombre ({@code tema['texto']}) y {@link EmailTemplate} lo inyecta en el modelo de todas.
 *
 * <p>Los correos van siempre en claro ({@code color-scheme: light}): un cliente que invierta los colores
 * a medias dejaría texto oscuro sobre fondo oscuro. Por eso no hay variante oscura.
 *
 * <p>Pares de estado con contraste AA (mínimo 4,5:1) comprobado: {@link #PAGADA_TEXTO} sobre
 * {@link #PAGADA_FONDO} 6,78:1, {@link #PENDIENTE_TEXTO} sobre {@link #PENDIENTE_FONDO} 6,37:1,
 * {@link #DESCUENTO} sobre blanco 5,48:1 y {@link #TEXTO_TENUE} sobre {@link #FONDO} 4,51:1 y {@link #ANULADA_TEXTO} sobre {@link #ANULADA_FONDO} 6,80:1. Los verdes y
 * ámbar de la web ({@code #10b981}, {@code #f59e0b}) no llegan a AA como texto, de ahí los tonos más
 * oscuros de la misma familia.
 */
public enum EmailColor {

    /** Fondo de página (fuera de la tarjeta), cabecera y pie. */
    FONDO("#f6f7f9"),
    /** La tarjeta del correo. */
    SUPERFICIE("#ffffff"),
    /** Bordes de tarjeta y de tabla. */
    BORDE("#ebedf2"),
    /** Separador entre filas de una caja de detalle: más suave que el borde. */
    SEPARADOR("#f0f2f5"),
    /** Fondo de la caja de detalle (resumen de pedido, código). */
    CAJA("#fafafb"),
    TEXTO("#1f2937"),
    TEXTO_SECUNDARIO("#636d80"),
    TEXTO_TENUE("#6b7280"),
    /** Botón principal y logo. */
    PRIMARIO("#1f2937"),
    SOBRE_PRIMARIO("#ffffff"),
    DESCUENTO("#047857"),
    PAGADA_FONDO("#d1fae5"),
    PAGADA_TEXTO("#065f46"),
    PENDIENTE_FONDO("#fef3c7"),
    PENDIENTE_TEXTO("#92400e"),
    /** Insignia de la factura anulada (pedido cancelado o reembolsado). */
    ANULADA_FONDO("#fee2e2"),
    ANULADA_TEXTO("#991b1b");

    private final String hex;

    EmailColor(String hex) {
        this.hex = hex;
    }

    public String hex() {
        return hex;
    }

    /**
     * La paleta como la ve una plantilla: nombre en minúsculas → hexadecimal. Un mapa SOLO como vista de
     * lectura para Thymeleaf, derivada del enum, que sigue siendo la única fuente.
     */
    public static Map<String, String> forTemplate() {
        Map<String, String> topic = new LinkedHashMap<>();
        for (EmailColor color : values()) {
            topic.put(color.name().toLowerCase(Locale.ROOT), color.hex);
        }
        return topic;
    }
}
