package com.nx036.dropshipping.orders.application.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.nx036.dropshipping.catalog.application.service.EuComplianceService;
import com.nx036.dropshipping.catalog.application.service.EuComplianceService.ResponsiblePersonView;
import com.nx036.dropshipping.catalog.application.service.VariantLabel;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.common.application.service.Texts;
import com.nx036.dropshipping.common.infrastructure.integration.storage.ObjectStorageService;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CountryTaxService;
import com.nx036.dropshipping.identity.domain.model.StreetAddress;
import com.nx036.dropshipping.messaging.domain.enums.InvoiceLabel;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailImageThumbnailer;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailTemplate;
import com.nx036.dropshipping.orders.domain.enums.InvoiceStatus;
import com.nx036.dropshipping.orders.domain.enums.PaymentMethodLabel;
import com.nx036.dropshipping.orders.domain.enums.PaymentStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Genera la factura de un pedido: un modelo de plantilla (i18n) que se renderiza como HTML (para el
 * cuerpo del email de pago) y como PDF (descargable). Reutiliza el {@link TemplateEngine} de Thymeleaf
 * y {@code emails/invoice.html}; el PDF se produce con openhtmltopdf a partir del mismo HTML.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InvoiceService {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String EMAILS_INVOICE = "emails/invoice";
    private static final String TITLE = "title";

    private final TemplateEngine templateEngine;
    private final CurrencyRateService currencyRateService;
    private final EuComplianceService euComplianceService;
    /** La cuenta del pedido: la factura tiene que decir exactamente lo que se cobró, no recalcularlo. */
    private final OrderAmounts orderAmounts;
    private final PaymentJpaRepositoryAdapter paymentRepository;
    private final ProductRepository productRepository;
    private final ProductVariantRepository variantRepository;
    private final ObjectStorageService storage;
    /** Para la línea de reembolso de la factura anulada: a dónde volvió el dinero y cuándo. */
    private final OrderChargeService orderChargeService;
    /** La variante en el idioma de la factura, no en el de la petición que cargó el pedido. */
    private final VariantLabel variantLabel;
    /** El tipo de IVA del país del envío: el mismo con el que se cobró el pedido. */
    private final CountryTaxService countryTaxService;

    /** Importe realmente cobrado (settlement) del pago satisfactorio si coincide con la moneda de la factura. */
    private BigDecimal settlementTotal(UUID orderId, String ccy) {
        if (orderId == null || ccy == null) {
            return null;
        }
        return paymentRepository.findByOrderIdOrderByCreatedAtDesc(orderId).stream()
                // REFUNDED también: la factura anulada tiene que seguir diciendo lo que se cobró.
                .filter(p -> p.getStatus() == PaymentStatus.SUCCEEDED || p.getStatus() == PaymentStatus.REFUNDED)
                .filter(p -> p.getSettlementAmount() != null && ccy.equalsIgnoreCase(p.getSettlementCurrency()))
                .map(p -> p.getSettlementAmount()).findFirst().orElse(null);
    }

    // Datos fiscales del EMISOR (la plataforma) para que la factura sea un documento legal.
    // Se configuran por entorno (nunca se inventan); si legal-name está vacío, el bloque no se pinta.
    @Value("${nexadrop.invoice.issuer.legal-name:}")
    private String issuerLegalName;
    @Value("${nexadrop.invoice.issuer.tax-id:}")
    private String issuerTaxId;
    @Value("${nexadrop.invoice.issuer.address:}")
    private String issuerAddress;
    @Value("${nexadrop.invoice.issuer.city-line:}")
    private String issuerCityLine;
    @Value("${nexadrop.invoice.issuer.country:}")
    private String issuerCountry;
    @Value("${nexadrop.invoice.issuer.email:}")
    private String issuerEmail;
    @Value("${nexadrop.invoice.issuer.registry:}")
    private String issuerRegistry;
    @Value("${nexadrop.invoice.legal-note:}")
    private String legalNote;
    // Base pública para el QR de verificación de la factura. Debe apuntar al entorno donde se emite
    // (localhost / DES / PRE). Si no se fija una URL de verificación propia, usa la base del storefront
    // (ya configurada por entorno: localhost:3003 / front-des / front-pre), cuyo nginx proxya /api al
    // backend → el QR queda con la URL correcta del entorno sin necesidad de variables extra por entorno.
    @Value("${nexadrop.invoice.verify-base-url:${nexadrop.storefront.base-url:http://localhost:3003}}")
    private String verifyBaseUrl;

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    /**
     * Clave del modelo con el mapa {@code cid → urlPublica} de las fotos de producto. No la usa la
     * plantilla: la lee quien encola el correo para pasarla a
     * {@code EmailQueueService.enqueue(..., inlineImages)}, que las adjunta dentro del mensaje.
     */
    public static final String INLINE_IMAGES_KEY = "inlineImages";

    /** Prefijo del Content-ID de cada foto de línea; el sufijo es el índice de la línea. */
    private static final String INLINE_IMAGE_CID_PREFIX = "invitem-";

    /** Fecha formateada con el mismo patrón que la factura (para reutilizar en emails). */
    public String formatDate(Instant when) {
        return when != null ? DATE.format(when.atZone(ZoneId.systemDefault())) : "";
    }

    /** Modelo de factura en la moneda del pedido (USD canónico). */
    public Map<String, Object> model(Order o, String locale, String downloadUrl) {
        return model(o, locale, downloadUrl, o.getCurrency() != null ? o.getCurrency() : "USD");
    }

    /**
     * Construye el modelo de la factura en la moneda indicada (la de pago: EUR si se pagó en EUR, USD en
     * otro caso). Los importes del pedido están en céntimos USD canónicos; se convierten a la moneda de la
     * factura con la tasa del día (2 decimales, redondeo arriba).
     */
    public Map<String, Object> model(Order o, String locale, String downloadUrl, String invoiceCurrency) {
        // Email: referencias cid: + el mapa de URLs en INLINE_IMAGES_KEY, para adjuntarlas al mensaje.
        return model(o, locale, downloadUrl, invoiceCurrency, false);
    }

    /**
     * @param embedImages si {@code true} (PDF), incrusta la imagen de cada línea como data-URI base64 —
     *        openhtmltopdf corre en el servidor y NO puede descargar la URL pública del storage
     *        ({@code localhost}/host externo). Si {@code false} (email), emite referencias {@code cid:} y
     *        deja las URLs en {@link #INLINE_IMAGES_KEY} para que el correo las lleve adjuntas: por URL
     *        remota no se ven (localhost es inalcanzable para el proxy de Gmail, y Outlook/Apple Mail
     *        bloquean las imágenes externas por defecto).
     */
    public Map<String, Object> model(Order o, String locale, String downloadUrl, String invoiceCurrency,
            boolean embedImages) {
        String cur = normalizeCurrency(invoiceCurrency);

        // Precio por línea en la moneda de la factura (2 dec hacia arriba), igual que el carrito y el cobro.
        // El subtotal/total se SUMAN de las líneas para que la factura sea internamente coherente y coincida
        // con lo cobrado (no se convierte el total una sola vez).
        List<Map<String, Object>> items = new ArrayList<>();
        // Imágenes que el EMAIL adjunta como inline (cid → url del storage). Ver INLINE_IMAGES_KEY.
        Map<String, String> inlineImages = new LinkedHashMap<>();
        InvoiceAmounts amounts = computeAmounts(o, cur, locale, items, inlineImages, embedImages);
        BigDecimal subtotalDisp = amounts.subtotal();
        BigDecimal shippingDisp = amounts.shipping();
        BigDecimal taxDisp = amounts.tax();
        BigDecimal discountDisp = amounts.discount();
        BigDecimal totalDisp = amounts.total();
        int vatRate = amounts.vatRate();
        String city = join(o.getShippingCity(), o.getShippingState(), o.getShippingPostalCode());
        Instant when = o.getPlacedAt() != null ? o.getPlacedAt() : o.getCreatedAt();

        String lang = InvoiceLabel.lang(locale); // idioma de navegación → la factura se emite en él
        Map<String, Object> m = new HashMap<>();
        // Por defecto el modelo es para el EMAIL (lleva saludo/CTA). renderPdf lo pone a true para
        // ocultar lo propio del email y dejar un documento de factura limpio y profesional.
        m.put("pdf", false);
        m.put("subject", InvoiceLabel.INVOICE.of(lang) + " " + o.getOrderNumber());
        m.put(TITLE, InvoiceLabel.TITLE_PAID.of(lang));
        m.put("icon", "circle-check"); // icono FontAwesome (PNG inline por CID) junto al saludo del email
        m.put("intro", InvoiceLabel.INTRO.of(lang));
        m.put("preheader", InvoiceLabel.INVOICE.of(lang) + " " + o.getOrderNumber());
        m.put("labelInvoice", InvoiceLabel.INVOICE.of(lang));
        m.put("labelShipTo", InvoiceLabel.BILL_TO.of(lang));
        m.put("labelMethod", InvoiceLabel.PAYMENT_METHOD.of(lang));
        m.put("orderNumber", o.getOrderNumber());
        m.put("invoiceDate", formatDate(when));
        m.put("labelIssueDate", InvoiceLabel.ISSUE_DATE.of(lang));
        m.put("paymentMethod", null);
        // Estado del pedido como insignia: PAGADA (verde), PENDIENTE (ámbar) o, si el pedido se cancelló o
        // se reembolsó, CANCELADA/REEMBOLSADA (anulada). El documento es el mismo y conserva su número.
        InvoiceStatus invoiceStatus = InvoiceStatus.of(o.getStatus());
        m.put("statusTone", statusTone(invoiceStatus));
        m.put("statusLabel", statusLabel(o, invoiceStatus, lang));
        m.put("refundLine", refundLine(o, invoiceStatus, locale, lang, fmt(totalDisp, cur)));
        m.put("shipName", nz(o.getShippingFullName()));
        m.put("shipEmail", nz(o.getShippingEmail()));
        m.put("shipPhone", nz(o.getShippingPhone()));
        m.put("shipLine1", nz(StreetAddress.withNumber(o.getShippingLine1(), o.getShippingHouseNumber())));
        m.put("shipCityLine", city);
        m.put("shipCountry", countryName(o.getShippingCountry(), locale));
        m.put("colItem", InvoiceLabel.DESCRIPTION.of(lang));
        m.put("colQty", InvoiceLabel.QTY.of(lang));
        m.put("colPrice", InvoiceLabel.PRICE.of(lang));
        m.put("colTotal", InvoiceLabel.TOTAL.of(lang));
        m.put("items", items);
        m.put(INLINE_IMAGES_KEY, inlineImages);
        m.put("labelSubtotal", InvoiceLabel.SUBTOTAL.of(lang));
        m.put("labelShipping", InvoiceLabel.SHIPPING.of(lang));
        m.put("labelDiscount", InvoiceLabel.DISCOUNT.of(lang));
        m.put("labelTax", InvoiceLabel.VAT.of(lang) + " (" + vatRate + "%)");
        m.put("labelCustomsDuty", InvoiceLabel.CUSTOMS_DUTY.of(lang));
        m.put("labelTotal", InvoiceLabel.TOTAL.of(lang));
        m.put("subtotal", fmt(subtotalDisp, cur));
        m.put("shipping", fmt(shippingDisp, cur));
        // Dos líneas de descuento, cada una solo si aplica (> 0): la de cupón o referido y el «descuento por tu
        // compra» (lo que sobró de la subvención del arancel, devuelto antes del IVA). Sumadas dan lo que resta
        // el total.
        BigDecimal purchaseDisp = amounts.purchaseDiscount();
        BigDecimal couponDisp = discountDisp.subtract(purchaseDisp);
        m.put("hasDiscount", couponDisp.signum() > 0);
        m.put("discount", fmt(couponDisp, cur));
        m.put("hasPurchaseDiscount", purchaseDisp.signum() > 0);
        m.put("purchaseDiscount", fmt(purchaseDisp, cur));
        m.put("labelPurchaseDiscount", InvoiceLabel.PURCHASE_DISCOUNT.of(lang));
        m.put("tax", fmt(taxDisp, cur));
        // Solo se pinta si el pedido llevaba arancel. Los anteriores a la v132 lo tienen a cero porque no
        // se guardaba: su factura sigue mostrando el envío completo, que es lo que se les cobró.
        m.put("customsDuty", amounts.customsDuty().signum() > 0 ? fmt(amounts.customsDuty(), cur) : null);
        m.put("total", fmt(totalDisp, cur));

        putIssuerBlock(m, locale, lang);
        m.put("footerLegal", footerLegal(o.getOrderNumber(), lang));

        // QR de verificación: codifica la URL pública de verificación de esta factura.
        String base = Texts.stripTrailingSlashes(verifyBaseUrl);
        String verifyUrl = base + "/api/v1/invoices/" + o.getOrderNumber() + "/verify";
        m.put("verifyUrl", verifyUrl);
        m.put("qr", qrDataUri(verifyUrl));
        m.put("labelVerify", InvoiceLabel.VERIFY.of(lang));
        m.put("verifyNote", InvoiceLabel.VERIFY_NOTE.of(lang));
        m.put("ctaUrl", downloadUrl);
        m.put("ctaLabel", InvoiceLabel.CTA_DOWNLOAD.of(lang));
        m.put("footer", "NX036 · " + InvoiceLabel.RECEIPT_NOTE.of(lang));
        return m;
    }

    /** Importes de la factura ya en la moneda en que se emite, más el tipo de IVA efectivo. */
    /**
     * @param discount         todo el descuento (cupón o referido más el descuento por la compra)
     * @param purchaseDiscount la parte que es «descuento por tu compra» (v211); cero en pedidos anteriores
     */
    public record InvoiceAmounts(BigDecimal subtotal, BigDecimal shipping, BigDecimal tax, BigDecimal discount,
            BigDecimal total, int vatRate, BigDecimal customsDuty, BigDecimal purchaseDiscount) {
    }

    /**
     * Calcula el desglose de la factura y, de paso, rellena las líneas y las imágenes que el correo
     * adjuntará.
     *
     * <p>El subtotal se SUMA línea a línea en vez de convertir el total de una vez, para que la factura
     * cuadre consigo misma y con lo que el comprador vio en el carrito. Dentro de cada línea el importe
     * se multiplica en dólares y se convierte al final ({@link OrderAmounts#lineSubtotal}), así que el
     * unitario impreso por la cantidad puede diferir un céntimo del importe de la línea: manda el importe
     * de la línea, que es lo que se cobró.
     *
     * <p>Si el pedido ya se cobró, manda el importe LIQUIDADO: la factura tiene que decir exactamente lo
     * que se cobró, no lo que costaría hoy —el tipo de cambio se mueve y una factura emitida semanas
     * después mostraría una cifra que no coincide con el cargo del banco—. El desglose se escala en
     * proporción para que siga sumando el total, y el impuesto se deja como el resto, de forma que
     * base + impuesto = total sin céntimos sueltos.
     */
    private InvoiceAmounts computeAmounts(Order o, String cur, String locale, List<Map<String, Object>> items,
            Map<String, String> inlineImages, boolean embedImages) {
        BigDecimal subtotal = BigDecimal.ZERO;
        List<OrderItem> lines = o.getItems() != null ? o.getItems() : List.of();
        List<BigDecimal> unitAmounts = new ArrayList<>();
        List<BigDecimal> amounts = new ArrayList<>();
        for (OrderItem it : lines) {
            // El importe de la línea lo calcula OrderAmounts —multiplica en dólares y convierte al
            // final—, que es la misma cuenta con la que se cobró. Multiplicar aquí el unitario ya
            // convertido daba una factura por encima del cargo real (hasta un 1,45 %), y una factura
            // que no dice lo que se cobró no vale como documento.
            BigDecimal lineTotal = orderAmounts.lineSubtotal(it.getUnitPriceCents(), it.getQuantity(), cur);
            unitAmounts.add(conv(it.getUnitPriceCents(), cur));
            amounts.add(lineTotal);
            subtotal = subtotal.add(lineTotal);
        }
        BigDecimal shipping = conv(o.getShippingCents(), cur);
        // El arancel va DENTRO de `shipping`: se convierte aquí para poder enseñarlo desglosado, no para
        // sumarlo otra vez.
        // El arancel COBRADO, no el íntegro: con la subvención cubriéndolo, el íntegro dejaba el envío en negativo.
        BigDecimal customsDuty = conv(OrderAmounts.chargedDutyCents(o), cur);
        BigDecimal tax = conv(o.getTaxCents(), cur);
        BigDecimal discount = conv(o.getDiscountCents(), cur);
        int purchaseCents = o.getPurchaseDiscountCents() == null
                ? 0
                : Math.min(o.getPurchaseDiscountCents(), o.getDiscountCents());
        BigDecimal purchaseDiscount = conv(purchaseCents, cur);
        // Total = subtotal − DESCUENTO de referido + envío + IVA. total_cents del pedido ya resta el
        // descuento, así que esto coincide con lo cobrado.
        BigDecimal total = subtotal.subtract(discount).add(shipping).add(tax);

        BigDecimal settled = settlementTotal(o.getId(), cur);
        if (settled != null && total.signum() > 0) {
            BigDecimal factor = settled.divide(total, 10, RoundingMode.HALF_UP);
            // Las LÍNEAS llevan el mismo factor que el subtotal, y el subtotal pasa a ser la suma de las
            // líneas ya ajustadas. Antes solo se ajustaba el subtotal: la factura reembolsada de las botas
            // (8-dic-2026) decía 7,32 € en la línea —con el cambio del día— y 7,35 € en el subtotal. El
            // céntimo que pueda bailar al redondear línea a línea lo absorbe el impuesto, que es el resto.
            subtotal = BigDecimal.ZERO;
            for (int i = 0; i < amounts.size(); i++) {
                amounts.set(i, amounts.get(i).multiply(factor).setScale(2, RoundingMode.HALF_UP));
                unitAmounts.set(i, unitAmounts.get(i).multiply(factor).setScale(2, RoundingMode.HALF_UP));
                subtotal = subtotal.add(amounts.get(i));
            }
            shipping = shipping.multiply(factor).setScale(2, RoundingMode.HALF_UP);
            discount = discount.multiply(factor).setScale(2, RoundingMode.HALF_UP);
            purchaseDiscount = purchaseDiscount.multiply(factor).setScale(2, RoundingMode.HALF_UP);
            // El arancel lleva el MISMO factor que el envío del que forma parte: sin esto, una factura
            // ajustada por la liquidación enseñaría un desglose que no suma.
            customsDuty = customsDuty.multiply(factor).setScale(2, RoundingMode.HALF_UP);
            total = settled.setScale(2, RoundingMode.HALF_UP);
            tax = total.subtract(subtotal).add(discount).subtract(shipping);
        }
        // El tipo que se IMPRIME es el del país del envío, el mismo con el que se cobró (CountryTaxService).
        //
        // Se deducía dividiendo el IVA entre la base, y la base cambió el 9-dic-2026: desde entonces el arancel
        // y la tasa de la UE cobrados SÍ gravan. Restar el arancel de la base imprimía «IVA (23%)» en un pedido
        // nuevo a España; no restarlo imprimiría «IVA (19%)» en los anteriores. Ninguna división vale para los
        // dos. Solo si no hay país se sigue deduciendo de los importes, con la base de ahora.
        int vatRate = printedVatRate(o, tax, subtotal.subtract(discount).add(shipping));
        // El envío se IMPRIME neto, con el arancel fuera, porque va en su propia fila justo debajo. Las
        // cuentas de arriba siguen usando el porte con el derecho dentro —es lo que se cobró y lo que tiene
        // que dar el total—, pero enseñar los dos importes con el arancel contado dos veces hacía que las
        // filas sumaran el total MÁS el arancel. Es la misma resta que hace OrderAmounts, que es lo que ve
        // el comprador en su pedido: antes el «Envío» de la factura y el del pedido no coincidían.
        for (int i = 0; i < lines.size(); i++) {
            OrderItem it = lines.get(i);
            items.add(Map.of(TITLE, it.getTitleSnapshot() != null ? it.getTitleSnapshot() : "—", "sku",
                    it.getSkuSnapshot() != null ? it.getSkuSnapshot() : "", "variant", variant(it, locale), "qty",
                    it.getQuantity(), "unit", fmt(unitAmounts.get(i), cur), "lineTotal", fmt(amounts.get(i), cur),
                    "image", lineImage(it, embedImages, i, inlineImages)));
        }
        return new InvoiceAmounts(subtotal, shipping.subtract(customsDuty), tax, discount, total, vatRate, customsDuty,
                purchaseDiscount);
    }

    /** El tipo de IVA impreso, en porcentaje entero: el del país; sin país, el que sale de los importes. */
    private int printedVatRate(Order o, BigDecimal tax, BigDecimal base) {
        if (tax.signum() <= 0) {
            return 0;
        }
        int bps = o.getShippingCountry() != null
                ? countryTaxService.rateBpsFor(o.getShippingCountry(), o.getShippingState())
                : 0;
        if (bps > 0) {
            return BigDecimal.valueOf(bps).divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).intValue();
        }
        return base.signum() > 0
                ? tax.multiply(BigDecimal.valueOf(100)).divide(base, 0, RoundingMode.HALF_UP).intValue()
                : 0;
    }

    /**
     * La variante de la línea en el idioma de la FACTURA. La que trae el pedido está traducida al idioma de
     * la petición que lo cargó —un webhook carga en español—, y la factura del correo de un comprador inglés
     * salía con «Negro / 38». Si no se puede traducir, se queda la que trae el pedido.
     */
    private String variant(OrderItem it, String locale) {
        String translated = variantLabel.inLanguage(it.getVariantId(), InvoiceLabel.lang(locale)).orElse(null);
        if (translated != null) {
            return translated;
        }
        return it.getVariantName() != null ? it.getVariantName() : "";
    }

    /** Renderiza la factura como HTML (cuerpo del email) en la moneda del pedido. */
    public String renderHtml(Order o, String locale, String downloadUrl) {
        return renderHtml(o, locale, downloadUrl, o.getCurrency() != null ? o.getCurrency() : "USD");
    }

    /** Renderiza la factura HTML en la moneda indicada. */
    public String renderHtml(Order o, String locale, String downloadUrl, String currency) {
        return EmailTemplate.render(templateEngine, EMAILS_INVOICE, model(o, locale, downloadUrl, currency));
    }

    /**
     * Imagen de una línea de la factura. Usa SIEMPRE la imagen VIVA del producto/variante: el
     * {@code imageUrlSnapshot} congelado en la orden puede apuntar a una clave de storage ya eliminada
     * (al re-mirrorar el catálogo la imagen se vuelve a subir con otra clave).
     *
     * <p>Según el destino:
     * <ul>
     *   <li><b>PDF</b> ({@code embed=true}): data-URI base64 en JPEG (ver {@link #pdfImage}) —
     *       openhtmltopdf corre en el servidor, no puede descargar la URL del storage y no pinta WebP.</li>
     *   <li><b>Email</b> ({@code embed=false}): referencia {@code cid:} y la URL se anota en
     *       {@code inlineImages} para que el dispatcher la adjunte dentro del mensaje. Con la URL pública
     *       las fotos NO se veían: en local apunta a {@code localhost} (inalcanzable para los servidores
     *       de Gmail, que descargan por proxy) y en cualquier entorno Outlook/Apple Mail bloquean las
     *       imágenes remotas por defecto.</li>
     * </ul>
     */
    private String lineImage(OrderItem it, boolean embed, int index, Map<String, String> inlineImages) {
        String url = liveImageUrl(it);
        if (url == null || url.isBlank()) {
            return "";
        }
        if (!embed) {
            // El CID debe casar con el patrón [A-Za-z0-9_-]+ que reconoce el dispatcher del email.
            String cid = INLINE_IMAGE_CID_PREFIX + index;
            inlineImages.put(cid, url);
            return "cid:" + cid;
        }
        byte[] bytes = storage.bytesFromPublicUrl(url);
        if (bytes == null || bytes.length == 0) {
            return url; // no está en el storage (URL externa): openhtmltopdf intentará descargarla
        }
        return pdfImage(bytes);
    }

    /**
     * La foto de una línea, lista para incrustarse en el PDF, o {@code ""} si no hay forma de pintarla.
     *
     * <p><b>openhtmltopdf no pinta WebP</b>, y la mayoría del catálogo está en WebP: incrustada tal cual,
     * la factura salía con el recuadro de la foto VACÍO (botas NX-1796650459-5867, 8-dic-2026). Por eso
     * pasa por el mismo miniaturizador que el correo, que la decodifica con ImageIO y la devuelve en JPEG
     * cuadrado: así siempre llega en un formato que el PDF sabe pintar, y además pesa una fracción del
     * original.
     *
     * <p>Si aun así no queda en un formato pintable —ImageIO no la pudo leer—, se devuelve {@code ""} y la
     * plantilla omite la celda: un recuadro vacío con borde parece un fallo.
     */
    static String pdfImage(byte[] original) {
        if (original == null || original.length == 0) {
            return "";
        }
        byte[] bytes = EmailImageThumbnailer.thumbnail(original);
        String mime = guessMime(bytes);
        if ("image/webp".equals(mime)) {
            return "";
        }
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    /** URL de la imagen del producto/variante comprado para la factura. La imagen de VARIANTE se resuelve
     * en vivo (findById → columnas directas, sin colecciones perezosas). Para la imagen a nivel producto se
     * usa el SNAPSHOT congelado en el pedido: es lo correcto en una factura (refleja lo comprado) y evita la
     * LazyInitializationException que provocaba tocar {@code product.images} (perezosa) fuera de sesión al
     * renderizar el PDF/email. */
    private String liveImageUrl(OrderItem it) {
        if (it.getVariantId() != null) {
            ProductVariantEntity v = variantRepository.findById(it.getVariantId()).orElse(null);
            if (v != null) {
                if (notBlank(v.getImageCdnUrl()))
                    return v.getImageCdnUrl();
                if (notBlank(v.getImageSourceUrl()))
                    return v.getImageSourceUrl();
            }
        }
        return it.getImageUrlSnapshot();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /** MIME por magic bytes. openhtmltopdf renderiza JPEG/PNG/GIF (WEBP no, sin plugin). */
    private static String guessMime(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF)
            return "image/jpeg";
        if (b.length >= 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G')
            return "image/png";
        if (b.length >= 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F')
            return "image/gif";
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E'
                && b[10] == 'B' && b[11] == 'P')
            return "image/webp";
        return "image/jpeg";
    }

    /** Nombre con el que la plantilla pide la fuente CJK, detrás de Arial en {@code font-family}. */
    static final String CJK_FONT = "Droid Sans Fallback";

    private static final String CJK_FONT_RESOURCE = "/fonts/DroidSansFallbackFull.ttf";

    /**
     * Convierte el HTML de la factura en PDF.
     *
     * <p>Registra una fuente con caracteres chinos: openhtmltopdf solo trae fuentes latinas y, sin ella,
     * cada carácter chino salía como «#». Pasaba con la variante del proveedor («黑色加绒 / 38» salía
     * «#### / 38») y dejaba ilegible entera cualquier factura en chino. Se registra para los dos pesos que
     * usa la plantilla; la negrita china sale con el trazo normal porque no hay versión negrita, y es legible.
     * Del fichero solo se incrustan los caracteres que se usan.
     */
    static byte[] htmlAPdf(String html) throws IOException {
        try (ByteArrayOutputStream os = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.useFastMode();
            for (int measuredWeight : new int[]{400, 700}) {
                builder.useFont(() -> InvoiceService.class.getResourceAsStream(CJK_FONT_RESOURCE), CJK_FONT,
                        measuredWeight, BaseRendererBuilder.FontStyle.NORMAL, true);
            }
            builder.withHtmlContent(html, null);
            builder.toStream(os);
            builder.run();
            return os.toByteArray();
        }
    }

    public byte[] renderPdf(Order o, String locale) {
        return renderPdf(o, locale, o.getCurrency() != null ? o.getCurrency() : "USD");
    }

    /** Renderiza la factura PDF en la moneda indicada (la de pago: EUR si se pagó en EUR, USD en otro caso). */
    public byte[] renderPdf(Order o, String locale, String currency) {
        // El PDF es un documento descargable → lienzo BLANCO (no el lavanda del email). Sin CTA.
        // embedImages=true: incrusta cada imagen en base64 (openhtmltopdf no puede descargarla del storage).
        Map<String, Object> m = model(o, locale, null, currency, true);
        m.put("pdf", true); // documento de factura: sin saludo de email ni CTA
        // El nombre del producto se muestra COMPLETO (la celda hace wrap); antes se truncaba a 40
        // caracteres pero la factura debe llevar la descripción íntegra del artículo.
        String html = EmailTemplate.render(templateEngine, EMAILS_INVOICE, m);
        try {
            return htmlAPdf(html);
        } catch (Exception e) {
            log.error("No se pudo generar el PDF de la factura del pedido {}", o.getOrderNumber(), e);
            throw new IllegalStateException("Invoice PDF generation failed: " + e.getMessage(), e);
        }
    }

    // =============================================================================================
    // Factura de CONTRATACIÓN DE PLAN — MISMA plantilla/diseño/formato que la de productos.
    // =============================================================================================

    /** Datos de una factura de plan (tomados de la factura real de Stripe) para renderizar el PDF. */
    public record PlanInvoiceData(String number, String currency, long subtotalCents, long taxCents, long totalCents,
            String lineDescription, Long periodStart, Long periodEnd, Long created, String customerName,
            String customerEmail, boolean paid, String hostedUrl) {
    }

    /** Renderiza la factura de un plan con la MISMA plantilla y diseño que la de productos. */
    public byte[] renderPlanInvoicePdf(PlanInvoiceData d, String locale) {
        Map<String, Object> m = planModel(d, locale);
        String html = EmailTemplate.render(templateEngine, EMAILS_INVOICE, m);
        try {
            return htmlAPdf(html);
        } catch (Exception e) {
            log.error("No se pudo generar el PDF de la factura del plan {}", d.number(), e);
            throw new IllegalStateException("Plan invoice PDF generation failed: " + e.getMessage(), e);
        }
    }

    /** Modelo de la factura del plan con las MISMAS claves que la de pedidos (importes ya en la moneda de cobro). */
    private Map<String, Object> planModel(PlanInvoiceData d, String locale) {
        String cur = normalizeCurrency(d.currency());
        String lang = InvoiceLabel.lang(locale);

        BigDecimal subtotal = BigDecimal.valueOf(d.subtotalCents()).movePointLeft(2);
        BigDecimal tax = BigDecimal.valueOf(d.taxCents()).movePointLeft(2);
        BigDecimal total = BigDecimal.valueOf(d.totalCents()).movePointLeft(2);
        int vatRate = subtotal.signum() > 0
                ? tax.multiply(BigDecimal.valueOf(100)).divide(subtotal, 0, RoundingMode.HALF_UP).intValue()
                : 0;

        DateTimeFormatter dOnly = DateTimeFormatter.ofPattern("dd/MM/yyyy");
        String period = "";
        if (d.periodStart() != null && d.periodEnd() != null) {
            period = dOnly.format(Instant.ofEpochSecond(d.periodStart()).atZone(ZoneId.systemDefault())) + " – "
                    + dOnly.format(Instant.ofEpochSecond(d.periodEnd()).atZone(ZoneId.systemDefault()));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(Map.of(TITLE, d.lineDescription() != null ? d.lineDescription() : "—", "sku", "", "variant", period,
                "qty", 1, "unit", fmt(subtotal, cur), "lineTotal", fmt(subtotal, cur), "image", ""));

        Instant when = d.created() != null ? Instant.ofEpochSecond(d.created()) : Instant.now();

        Map<String, Object> m = new HashMap<>();
        m.put("pdf", true);
        m.put("subject", InvoiceLabel.INVOICE.of(lang) + " " + nz(d.number()));
        m.put(TITLE, InvoiceLabel.TITLE_PAID.of(lang));
        m.put("icon", "circle-check");
        m.put("intro", InvoiceLabel.INTRO.of(lang));
        m.put("preheader", InvoiceLabel.INVOICE.of(lang) + " " + nz(d.number()));
        m.put("labelInvoice", InvoiceLabel.INVOICE.of(lang));
        m.put("labelShipTo", InvoiceLabel.BILL_TO.of(lang));
        m.put("labelMethod", InvoiceLabel.PAYMENT_METHOD.of(lang));
        m.put("orderNumber", nz(d.number()));
        m.put("invoiceDate", DATE.format(when.atZone(ZoneId.systemDefault())));
        m.put("labelIssueDate", InvoiceLabel.ISSUE_DATE.of(lang));
        m.put("paymentMethod", null);
        m.put("statusTone", d.paid() ? TONE_PAID : TONE_PENDING);
        m.put("refundLine", null);
        m.put("statusLabel", d.paid() ? InvoiceLabel.PAID.of(lang) : InvoiceLabel.PENDING.of(lang));
        m.put("shipName", nz(d.customerName()));
        m.put("shipEmail", nz(d.customerEmail()));
        m.put("shipPhone", "");
        m.put("shipLine1", "");
        m.put("shipCityLine", "");
        m.put("shipCountry", "");
        m.put("colItem", InvoiceLabel.DESCRIPTION.of(lang));
        m.put("colQty", InvoiceLabel.QTY.of(lang));
        m.put("colPrice", InvoiceLabel.PRICE.of(lang));
        m.put("colTotal", InvoiceLabel.TOTAL.of(lang));
        m.put("items", items);
        m.put("labelSubtotal", InvoiceLabel.SUBTOTAL.of(lang));
        m.put("labelShipping", InvoiceLabel.SHIPPING.of(lang));
        m.put("labelTax", InvoiceLabel.VAT.of(lang) + " (" + vatRate + "%)");
        m.put("labelCustomsDuty", InvoiceLabel.CUSTOMS_DUTY.of(lang));
        m.put("labelTotal", InvoiceLabel.TOTAL.of(lang));
        m.put("subtotal", fmt(subtotal, cur));
        m.put("shipping", fmt(BigDecimal.ZERO, cur));
        m.put("tax", fmt(tax, cur));
        m.put("total", fmt(total, cur));

        putIssuerBlock(m, locale, lang);
        m.put("footerLegal", footerLegal(nz(d.number()), lang));

        String verifyUrl = d.hostedUrl() != null ? d.hostedUrl() : "";
        m.put("verifyUrl", verifyUrl);
        m.put("qr", verifyUrl.isBlank() ? "" : qrDataUri(verifyUrl));
        m.put("labelVerify", InvoiceLabel.VERIFY.of(lang));
        m.put("verifyNote", InvoiceLabel.VERIFY_NOTE.of(lang));
        m.put("ctaUrl", null);
        m.put("ctaLabel", InvoiceLabel.CTA_DOWNLOAD.of(lang));
        m.put("footer", "NX036 · " + InvoiceLabel.RECEIPT_NOTE.of(lang));
        return m;
    }

    private static final String TONE_PAID = "paid";
    private static final String TONE_PENDING = "pending";
    private static final String TONE_VOID = "void";

    /** Tono de la insignia en la plantilla: pagada / pendiente / anulada. */
    private static String statusTone(InvoiceStatus status) {
        if (status == InvoiceStatus.PAID) {
            return TONE_PAID;
        }
        return status.voided() ? TONE_VOID : TONE_PENDING;
    }

    /**
     * Insignia de estado. Un pedido sin estado (no debería ocurrir) se queda SIN insignia en lugar de
     * mostrar "pendiente": afirmar que no está cobrado cuando no lo sabemos sería peor que no decir nada.
     */
    private static String statusLabel(Order o, InvoiceStatus status, String lang) {
        if (o.getStatus() == null) {
            return "";
        }
        return switch (status) {
            case PAID -> InvoiceLabel.PAID.of(lang);
            case PENDING -> InvoiceLabel.PENDING.of(lang);
            case CANCELLED -> InvoiceLabel.CANCELLED.of(lang);
            case REFUNDED -> InvoiceLabel.REFUNDED.of(lang);
        };
    }

    /**
     * «Reembolsado el {fecha} · {importe} · {destino}» en la factura anulada de un pedido que SE LLEGÓ A
     * COBRAR; nulo en cualquier otro caso (un cancelado sin cobro no tiene nada que reembolsar). La fecha
     * es la de la cancelación, o la del pago reembolsado, o la última modificación del pedido.
     */
    private String refundLine(Order o, InvoiceStatus status, String locale, String lang, String amount) {
        if (!status.voided()) {
            return null;
        }
        return orderChargeService.findCharge(o.getId()).map(charge -> {
            Instant when = Stream.of(o.getCancelledAt(), charge.refundedAt(), o.getUpdatedAt()).filter(Objects::nonNull)
                    .findFirst().orElse(null);
            return InvoiceLabel.REFUND_LINE.of(lang).replace("{date}", formatDate(when)).replace("{amount}", amount)
                    .replace("{destination}", PaymentMethodLabel.localize(charge.refundDestination(), locale));
        }).orElse(null);
    }

    /** Moneda de emisión normalizada a mayúsculas; USD cuando no se indica ninguna. */
    private static String normalizeCurrency(String currency) {
        return currency != null && !currency.isBlank() ? currency.toUpperCase(Locale.ROOT) : "USD";
    }

    /**
     * Bloque fiscal del EMISOR, idéntico en la factura de pedidos y en la de planes. Solo se pinta si
     * hay razón social configurada: los datos legales salen de la configuración del entorno y NUNCA se
     * inventan; sin ellos la plantilla oculta el bloque entero.
     */
    private void putIssuerBlock(Map<String, Object> m, String locale, String lang) {
        boolean es = locale == null || locale.toLowerCase(Locale.ROOT).startsWith("es");
        m.put("hasIssuer", issuerLegalName != null && !issuerLegalName.isBlank());
        m.put("labelIssuer", es ? "Emisor" : "Issuer");
        m.put("labelBillTo", InvoiceLabel.BILL_TO.of(lang));
        m.put("labelTaxId", InvoiceLabel.TAX_ID.of(lang));
        m.put("issuerLegalName", nz(issuerLegalName));
        m.put("issuerTaxId", nz(issuerTaxId));
        m.put("issuerAddress", nz(issuerAddress));
        m.put("issuerCityLine", nz(issuerCityLine));
        m.put("issuerCountry", nz(issuerCountry));
        m.put("issuerEmail", nz(issuerEmail));
        m.put("issuerRegistry", nz(issuerRegistry));
        m.put("legalNote", nz(legalNote));
        putEuResponsibleBlock(m, lang);
    }

    /**
     * Operador económico establecido en la Unión, art. 16.3 del Reglamento (UE) 2023/988: sus datos deben
     * figurar "en el producto o en su envase, en el paquete o en un documento de acompañamiento". El
     * embalaje lo prepara el proveedor en origen y no se controla, de modo que la factura es el documento
     * que hace de vehículo — y por eso el bloque va en las DOS facturas (pedido y suscripción), no solo en
     * la ficha del escaparate.
     *
     * <p>Si no hay operador publicable el bloque no se pinta: una dirección a medias no cumple el requisito
     * de datos de contacto, así que es preferible su ausencia visible en el panel a un dato inservible en la
     * factura del cliente.
     */
    private void putEuResponsibleBlock(Map<String, Object> m, String lang) {
        Optional<ResponsiblePersonView> responsible = euComplianceService.publishedResponsible(lang);
        m.put("hasEuResponsible", responsible.isPresent());
        m.put("labelEuResponsible", InvoiceLabel.EU_RESPONSIBLE.of(lang));
        m.put("euResponsibleNote", InvoiceLabel.EU_RESPONSIBLE_NOTE.of(lang));
        m.put("euResponsibleName", responsible.map(ResponsiblePersonView::name).orElse(""));
        m.put("euResponsibleAddress", responsible.map(ResponsiblePersonView::formattedAddress).orElse(""));
        m.put("euResponsibleEmail", responsible.map(ResponsiblePersonView::email).orElse(""));
        m.put("euResponsibleRole", responsible.map(ResponsiblePersonView::roleLabel).orElse(""));
    }

    /**
     * Línea legal del pie: razón social · CIF · email · número del documento, con lo que esté
     * configurado. El número va SIEMPRE, aunque no haya emisor: es lo que identifica la factura.
     */
    private String footerLegal(String documentNumber, String lang) {
        StringBuilder legal = new StringBuilder();
        if (issuerLegalName != null && !issuerLegalName.isBlank()) {
            legal.append(issuerLegalName);
            if (issuerTaxId != null && !issuerTaxId.isBlank()) {
                legal.append(" · ").append(InvoiceLabel.TAX_ID_PREFIX.of(lang)).append(issuerTaxId);
            }
            if (issuerEmail != null && !issuerEmail.isBlank()) {
                legal.append(" · ").append(issuerEmail);
            }
        }
        legal.append(!legal.isEmpty() ? " · " : "").append(documentNumber);
        return legal.toString();
    }

    /** Convierte céntimos USD canónicos a {@code currency} (2 decimales hacia arriba). */
    private BigDecimal conv(int usdCents, String currency) {
        BigDecimal usd = BigDecimal.valueOf(usdCents).movePointLeft(2);
        // HALF_UP también en USD (antes UP): el catálogo, el carrito, el pedido y el cobro usan HALF_UP,
        // así que la factura debe usar el MISMO redondeo o mostraría 1 céntimo de más por línea en USD.
        return "USD".equalsIgnoreCase(currency)
                ? usd.setScale(2, RoundingMode.HALF_UP)
                : currencyRateService.usdTo(usd, currency);
    }

    /** Formatea un importe ya convertido con el símbolo de la moneda. */
    private String fmt(BigDecimal v, String currency) {
        // Mismo formateo locale-aware que el resto de la web ("62,15 €"), no "€62.15", para que la
        // factura sea consistente con el "Resumen de pago" del pedido y luzca profesional.
        return currencyRateService.formatDisplay(v, currency);
    }

    private static String nz(String s) {
        return s != null ? s : "";
    }

    /**
     * Genera un código QR del {@code content} y lo devuelve como data-URI PNG en base64 para incrustarlo
     * en el HTML/PDF de la factura. Si falla, devuelve "" (la plantilla simplemente no pinta el QR).
     */
    private String qrDataUri(String content) {
        if (content == null || content.isBlank()) {
            return "";
        }
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            hints.put(EncodeHintType.MARGIN, 1);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 240, 240, hints);
            try (ByteArrayOutputStream os = new ByteArrayOutputStream()) {
                MatrixToImageWriter.writeToStream(matrix, "PNG", os);
                return "data:image/png;base64," + Base64.getEncoder().encodeToString(os.toByteArray());
            }
        } catch (Exception e) {
            log.warn("QR generation failed: {}", e.getMessage());
            return "";
        }
    }

    /**
     * Nombre del país a partir del código ISO ("ES" → "España"), en el idioma del usuario. Si no se
     * reconoce el código, se devuelve tal cual para no perder el dato.
     */
    private static String countryName(String code, String locale) {
        if (code == null || code.isBlank()) {
            return "";
        }
        String lang = locale == null ? "es" : locale.trim().toLowerCase(Locale.ROOT).split("[-_]")[0];
        try {
            String name = new Locale("", code.trim().toUpperCase(Locale.ROOT))
                    .getDisplayCountry(Locale.forLanguageTag(lang));
            return name == null || name.isBlank() || name.equalsIgnoreCase(code) ? code : name;
        } catch (RuntimeException e) {
            return code;
        }
    }

    private static String join(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.isBlank()) {
                if (!sb.isEmpty()) {
                    sb.append(", ");
                }
                sb.append(p);
            }
        }
        return sb.toString();
    }
}
