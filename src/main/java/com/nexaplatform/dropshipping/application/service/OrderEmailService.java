package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.BrandTagline;
import com.nexaplatform.dropshipping.domain.enums.InvoiceLabel;
import com.nexaplatform.dropshipping.domain.enums.OrderEmailLabel;
import com.nexaplatform.dropshipping.domain.enums.PaymentMethodLabel;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhaseMessage;
import com.nexaplatform.dropshipping.domain.enums.SourcingStage;
import com.nexaplatform.dropshipping.domain.enums.SourcingStageMessage;
import com.nexaplatform.dropshipping.domain.enums.UserRole;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Emails transaccionales del ciclo de vida del pedido. Encola directamente vía {@link EmailQueueService}
 * (mismo patrón que los emails de auth, que sí se envían — el camino por Kafka quedaba sin renderizar).
 * Todos los envíos van en try/catch para no bloquear el flujo de negocio si el correo falla.
 *
 * <p>Puntos cubiertos (solo los necesarios): pago confirmado (con factura), pedido despachado/en camino
 * (con tracking), entregado y reembolsado.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderEmailService {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String ORDERS = "/orders/";
    private static final String BR = "<br/>";

    private final EmailQueueService emailQueue;
    private final InvoiceService invoiceService;
    private final GuiasDelPedido guias;

    @Value("${nexadrop.storefront.base-url:http://localhost:3003}")
    private String baseUrl;

    /** Pago confirmado → email con la FACTURA del pedido + enlace para descargar el PDF. */
    public void paymentConfirmed(Order o, String email, String locale, String paymentMethod) {
        paymentConfirmed(o, email, locale, paymentMethod, null);
    }

    /**
     * Email de pago confirmado + factura. {@code invoiceCurrency} es la moneda de pago (EUR si se pagó en
     * EUR, USD en otro caso); si es null se usa la del pedido (USD).
     */
    public void paymentConfirmed(Order o, String email, String locale, String paymentMethod, String invoiceCurrency) {
        if (blank(email)) {
            return;
        }
        try {
            String orderUrl = baseUrl + ORDERS + o.getId();
            String cur = Texts.firstNonBlankOr("USD", invoiceCurrency, o.getCurrency());
            Map<String, Object> vars = new HashMap<>(invoiceService.model(o, locale, orderUrl, cur));
            if (paymentMethod != null) {
                // Mostramos el método traducido al idioma del usuario (Tarjeta/Billetera/…), no el código crudo.
                vars.put("paymentMethod", PaymentMethodLabel.localize(paymentMethod, locale));
            }
            vars.put("ctaLabel", InvoiceLabel.CTA_VIEW.of(InvoiceLabel.lang(locale)));
            // Las fotos de producto van ADJUNTAS al correo (cid:), no por URL: la URL del storage es
            // localhost en local —inalcanzable para el proxy de Gmail— y Outlook/Apple Mail bloquean las
            // imágenes remotas por defecto. Se saca del modelo para no pasarla a la plantilla.
            @SuppressWarnings("unchecked")
            Map<String, String> inlineImages = (Map<String, String>) vars.remove(InvoiceService.INLINE_IMAGES_KEY);
            // La factura también va ADJUNTA en PDF (estado «Pagada»). Si el PDF falla, el correo sale igual.
            Pdf pdf = invoicePdf(o, locale, cur);
            emailQueue.enqueue(email, null, String.valueOf(vars.get("subject")), "emails/invoice", vars,
                    inlineImages != null ? inlineImages : Map.of(), pdf != null ? pdf.bytes() : null,
                    pdf != null ? pdf.filename() : null);
        } catch (RuntimeException e) {
            log.warn("payment-confirmed email failed for order {}: {}", o.getOrderNumber(), e.getMessage());
        }
    }

    /**
     * Pedido registrado y pendiente de pago.
     *
     * <p><b>NO LO LLAMA NADIE desde el 15-oct-2026, y es deliberado.</b> Salía al CREAR el pedido, que
     * es antes de que el comprador haya elegido método: el correo le llegaba mientras seguía en la
     * pantalla de pago, diciéndole «hemos recibido tu pedido» por algo que todavía no había hecho y
     * que podía abandonar. Hoy el primer correo es el de pago confirmado.
     *
     * <p>Se conserva, con sus ocho traducciones, porque hay un hueco real al que encaja: el pago en
     * USDT puede tardar en confirmarse en la cadena, y ahí sí tiene sentido avisar de que el pago se
     * ha recibido y está pendiente de confirmación. Ese momento no está modelado todavía —solo se
     * trata {@code payment_intent.succeeded}—, así que el día que se añada, este es el correo.
     */
    public void placedAwaitingPayment(Order o, String email, String locale) {
        if (blank(email)) {
            return;
        }
        String lang = InvoiceLabel.lang(locale);
        notify(email, o,
                new Notice(OrderEmailLabel.PLACED_TITLE.of(lang),
                        OrderEmailLabel.PLACED_BODY.of(lang, o.getOrderNumber()),
                        OrderEmailLabel.CTA_VIEW_ORDER.of(lang), "clipboard-check", lang));
    }

    public void shipped(Order o, String email, String locale) {
        if (blank(email)) {
            return;
        }
        String lang = InvoiceLabel.lang(locale);
        StringBuilder body = new StringBuilder(OrderEmailLabel.SHIPPED_BODY.of(lang, o.getOrderNumber()));
        // Todas las guías del pedido, no solo la del bulto 1: cada bulto de 2 kg viaja con la suya.
        List<String> todas = guias.de(o);
        if (!todas.isEmpty()) {
            body.append(BR).append(OrderEmailLabel.TRACKING_NUMBER.of(lang));
            body.append(todas.stream().map(g -> "<strong>" + g + "</strong>").collect(Collectors.joining(", ")));
            if (!blank(o.getCarrier())) {
                body.append(" (").append(o.getCarrier()).append(")");
            }
        }
        notify(email, o, new Notice(OrderEmailLabel.SHIPPED_TITLE.of(lang), body.toString(),
                OrderEmailLabel.CTA_TRACK.of(lang), "truck-fast", lang));
    }

    /** Pedido entregado. */
    public void delivered(Order o, String email, String locale) {
        if (blank(email)) {
            return;
        }
        String lang = InvoiceLabel.lang(locale);
        notify(email, o,
                new Notice(OrderEmailLabel.DELIVERED_TITLE.of(lang),
                        OrderEmailLabel.DELIVERED_BODY.of(lang, o.getOrderNumber()),
                        OrderEmailLabel.CTA_VIEW_ORDER.of(lang), "box-open", lang));
    }

    /**
     * Reembolso procesado, con un bloque de detalle profesional (nº de pedido, fecha, importe, artículos y
     * destino del reembolso) en el idioma del usuario.
     *
     * @param toWallet        true si el reembolso se acreditó al saldo (inmediato); false = método original.
     * @param settlementCcy   moneda en la que se cobró/reembolsa (EUR/USD/USDT); null → moneda del pedido.
     * @param paymentMethod   método de pago original (CARD/PAYPAL/WALLET/USDT) para describir el destino.
     */
    public void refunded(Order o, String email, String locale, boolean toWallet, String settlementCcy,
            String paymentMethod) {
        if (blank(email)) {
            return;
        }
        String lang = InvoiceLabel.lang(locale);
        // La divisa del correo es la que se LIQUIDÓ; si el cobro no la fijó, la del pedido.
        String cur = Texts.firstNonBlankOr("USD", settlementCcy, o.getCurrency());

        List<String[]> details = new ArrayList<>();
        details.add(new String[]{OrderEmailLabel.REFUND_L_ORDER.of(lang), o.getOrderNumber()});
        String date = refundDate(o);
        if (!blank(date)) {
            details.add(new String[]{OrderEmailLabel.REFUND_L_DATE.of(lang), date});
        }
        String amount = refundAmount(o, locale, cur);
        if (!blank(amount)) {
            details.add(new String[]{OrderEmailLabel.REFUND_L_AMOUNT.of(lang), amount});
        }
        if (o.getItems() != null && !o.getItems().isEmpty()) {
            details.add(new String[]{OrderEmailLabel.REFUND_L_ITEMS.of(lang), String.valueOf(o.getItems().size())});
        }
        details.add(
                new String[]{OrderEmailLabel.REFUND_L_DEST.of(lang), refundDestination(lang, toWallet, paymentMethod)});

        // La misma factura que recibió al pagar, ya anulada (CANCELADA/REEMBOLSADA, con su línea de
        // reembolso): el pedido ya está guardado en su estado nuevo cuando se manda este correo.
        notify(email, o,
                new Notice(OrderEmailLabel.REFUNDED_TITLE.of(lang),
                        OrderEmailLabel.REFUNDED_BODY.of(lang, o.getOrderNumber()),
                        OrderEmailLabel.CTA_VIEW_ORDER.of(lang), "money-bill-transfer", lang, details),
                invoicePdf(o, locale, cur));
    }

    /** Un PDF adjunto con su nombre de fichero. */
    private record Pdf(byte[] bytes, String filename) {
    }

    /**
     * La factura del pedido en PDF, en la divisa indicada. Si no se puede generar devuelve nulo y lo
     * registra: un PDF roto no puede dejar al comprador sin el aviso de su pago o su reembolso.
     */
    private Pdf invoicePdf(Order o, String locale, String currency) {
        try {
            byte[] bytes = invoiceService.renderPdf(o, locale, currency);
            return bytes != null && bytes.length > 0 ? new Pdf(bytes, "factura-" + o.getOrderNumber() + ".pdf") : null;
        } catch (RuntimeException e) {
            log.error("invoice PDF failed for order {}: the email goes out without attachment", o.getOrderNumber(), e);
            return null;
        }
    }

    /** Texto del destino del reembolso: billetera (inmediato) o el método original (tarjeta/PayPal). */
    private static String refundDestination(String lang, boolean toWallet, String paymentMethod) {
        if (toWallet) {
            return OrderEmailLabel.REFUND_DEST_WALLET.of(lang);
        }
        String m = paymentMethod == null ? "" : paymentMethod.toUpperCase(Locale.ROOT);
        if ("CARD".equals(m)) {
            return OrderEmailLabel.REFUND_DEST_CARD.of(lang);
        }
        if ("PAYPAL".equals(m)) {
            return OrderEmailLabel.REFUND_DEST_PAYPAL.of(lang);
        }
        // Wallet como método original (o USDT/desconocido): se acredita al saldo, inmediato.
        return OrderEmailLabel.REFUND_DEST_WALLET.of(lang);
    }

    /** Fecha del reembolso (cancelledAt, o ahora) formateada según la factura. */
    private String refundDate(Order o) {
        Instant when = o.getCancelledAt() != null ? o.getCancelledAt() : Instant.now();
        return invoiceService.formatDate(when);
    }

    /** Importe reembolsado ya formateado en la moneda cobrada (= exactamente lo que se devuelve). */
    private String refundAmount(Order o, String locale, String cur) {
        try {
            Object total = invoiceService.model(o, locale, baseUrl + ORDERS + o.getId(), cur).get("total");
            return total != null ? String.valueOf(total) : null;
        } catch (RuntimeException e) {
            log.warn("refund amount formatting failed for {}: {}", o.getOrderNumber(), e.getMessage());
            return null;
        }
    }

    /**
     * Aviso de que un bulto ha llegado a una fase del viaje (aduana, país de destino, reparto,
     * incidencia, devolución). <b>Uno por (bulto, fase)</b>, con el texto propio de la fase en el
     * idioma del comprador: lo que dice el transportista no se usa nunca de asunto —llega sin traducir—.
     *
     * <p>Sustituye al aviso por cada hito del seguimiento ({@code trackingUpdate}), que mandaba decenas de
     * correos por pedido con el texto del carrier. En destinos DDU las fases de aduana y reparto recuerdan que
     * el impuesto se paga al recibir. El correo sale con la plantilla y la paleta de siempre
     * ({@code emails/notification}, base {@code _marca.html}).
     *
     * @param parcel texto «Paquete 1 de 2» cuando el pedido viaja en varios, o {@code null}
     */
    public void shipmentPhase(Order o, String email, String locale, ShipmentPhase phase, String trackingNumber,
            String parcel, boolean taxesOnDelivery) {
        ShipmentPhaseMessage message = ShipmentPhaseMessage.of(phase);
        if (message == null) {
            return;
        }
        travelNotice(o, email, locale, message, trackingNumber, parcel, taxesOnDelivery, iconOf(phase));
    }

    /**
     * Uno de los bultos de un pedido que viaja en varios ya se entregó; el resto sigue en camino. El «entregado»
     * del pedido sale aparte, cuando llega el último.
     *
     * @param parcel texto «Paquete 2 de 3»
     */
    public void parcelDelivered(Order o, String email, String locale, String parcel, String trackingNumber) {
        travelNotice(o, email, locale, ShipmentPhaseMessage.PARCEL_DELIVERED, trackingNumber, parcel, false,
                "box-open");
    }

    private void travelNotice(Order o, String email, String locale, ShipmentPhaseMessage message, String trackingNumber,
            String parcel, boolean taxesOnDelivery, String icon) {
        if (blank(email)) {
            return;
        }
        String lang = InvoiceLabel.lang(locale);
        StringBuilder body = new StringBuilder(message.bodyHtml(lang, o.getOrderNumber()));
        if (taxesOnDelivery && message.recuerdaElImpuesto()) {
            body.append(BR).append(BR).append(ShipmentPhaseMessage.ddu(lang));
        }
        if (!blank(parcel)) {
            body.append(BR).append(parcel);
        }
        if (!blank(trackingNumber)) {
            body.append(BR).append(OrderEmailLabel.TRACKING_NUMBER.of(lang)).append("<strong>").append(trackingNumber)
                    .append("</strong>");
        }
        notify(email, o,
                new Notice(message.title(lang), body.toString(), OrderEmailLabel.CTA_TRACK.of(lang), icon, lang));
    }

    /**
     * Aviso de que el pedido va camino del almacén o ha llegado a él. Uno por (pedido, etapa); el texto es
     * propio, en el idioma del comprador, y no nombra al proveedor.
     */
    public void sourcingStage(Order o, String email, String locale, SourcingStage stage) {
        SourcingStageMessage message = SourcingStageMessage.of(stage);
        if (blank(email) || message == null) {
            return;
        }
        String lang = InvoiceLabel.lang(locale);
        notify(email, o, new Notice(message.title(lang), message.bodyHtml(lang, o.getOrderNumber()),
                OrderEmailLabel.CTA_VIEW_ORDER.of(lang), "truck-fast", lang));
    }

    /** El icono de FontAwesome de cada fase. */
    private static String iconOf(ShipmentPhase phase) {
        return switch (phase) {
            case INCIDENCIA -> "triangle-exclamation";
            case DEVUELTO -> "rotate-left";
            default -> "truck-fast";
        };
    }

    /**
     * Contenido variable de un aviso de pedido. Va agrupado en un record porque los textos viajan
     * siempre juntos y todos son String: sueltos eran ocho parámetros consecutivos del mismo tipo, con
     * lo que intercambiar dos por error compilaba igual y el fallo solo se veía en el correo enviado.
     */
    private record Notice(String title, String bodyHtml, String ctaLabel, String icon, String lang,
            List<String[]> details) {

        /** Aviso sin bloque de detalle (envío, entrega y tracking); solo el reembolso lo lleva. */
        Notice(String title, String bodyHtml, String ctaLabel, String icon, String lang) {
            this(title, bodyHtml, ctaLabel, icon, lang, null);
        }
    }

    private void notify(String email, Order o, Notice notice) {
        notify(email, o, notice, null);
    }

    private void notify(String email, Order o, Notice notice, Pdf pdf) {
        try {
            Map<String, Object> vars = new HashMap<>();
            vars.put("title", notice.title());
            // nombre del icono FontAwesome (PNG inline por CID); null = sin icono
            vars.put("icon", notice.icon());
            vars.put("bodyHtml", notice.bodyHtml());
            if (notice.details() != null && !notice.details().isEmpty()) {
                vars.put("details", notice.details()); // bloque etiqueta/valor con el resumen (pedido/reembolso)
            }
            vars.put("preheader", notice.title());
            vars.put("ctaUrl", baseUrl + ORDERS + o.getId());
            vars.put("ctaLabel", notice.ctaLabel());
            vars.put("footer", "NX036");
            vars.put("footerNote", OrderEmailLabel.AUTO_NOTE.of(notice.lang())); // pie en el idioma del usuario
            // El descriptor de la cabecera, en el mismo idioma: «NX036 · Moda y complementos». Si el
            // pedido entró por una tienda conectada, quien lo recibe es un socio de integración y para
            // él sí manda la palabra «dropshipping»: es el servicio que tiene contratado.
            boolean socio = "INTEGRATION".equalsIgnoreCase(o.getSource());
            vars.put("tagline",
                    socio ? BrandTagline.of(UserRole.PARTNER, notice.lang()) : BrandTagline.of(notice.lang()));
            if (pdf == null) {
                emailQueue.enqueue(email, notice.title(), "emails/notification", vars);
            } else {
                emailQueue.enqueue(email, null, notice.title(), "emails/notification", vars, Map.of(), pdf.bytes(),
                        pdf.filename());
            }
        } catch (RuntimeException e) {
            log.warn("order email '{}' failed for {}: {}", notice.title(), o.getOrderNumber(), e.getMessage());
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
