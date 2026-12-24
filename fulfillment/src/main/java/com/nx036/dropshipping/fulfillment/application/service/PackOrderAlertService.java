package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentMessage;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.EmailFooter;
import com.nx036.dropshipping.messaging.domain.enums.OpsMessage;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * El correo diario a los administradores con lo que, en el tramo del almacén, está a punto de perderse:
 * pedidos PENDIENTES de enviar desde hace más del umbral, envíos FALLIDOS y bultos que llevan 20 días en
 * el almacén sin orden, más las órdenes con incidencia abierta en el almacén y las que llevan más de 6 h sin
 * que el almacén conteste a la consulta de estado. Un bulto sin orden registrada se destruye a los 30 días
 * sin compensación.
 *
 * <p>Va UN solo correo por administrador, y ninguno si no hay nada. Usa la plantilla común
 * {@code emails/notification}, que ya viste con la marca y los colores del tema: aquí no se escribe
 * ningún color.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PackOrderAlertService {

    /** Cuántas líneas de detalle lleva el correo por apartado; el resto se resume en un «y N más». */
    static final int MAX_LINES = 15;

    private final YunfulfillmentPackOrderService registrationService;
    private final SupplierPurchaseService purchaseService;
    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final EmailQueueService emailQueue;

    /**
     * Manda el resumen si hay algo que avisar.
     *
     * @return cuántos correos se encolaron (0 si no había nada o no hay administradores)
     */
    public int sendDailySummary() {
        List<PackOrderRegistrationEntity> pending = registrationService.overduePending();
        List<PackOrderRegistrationEntity> failed = registrationService.failed();
        List<SupplierPurchaseEntity> atRisk = purchaseService.atRiskOfDestruction();
        List<PackOrderRegistrationEntity> incidents = registrationService.withWarehouseIncident();
        List<PackOrderRegistrationEntity> withoutReply = registrationService.withoutWarehouseReply();
        if (pending.isEmpty() && failed.isEmpty() && atRisk.isEmpty() && incidents.isEmpty()
                && withoutReply.isEmpty()) {
            return 0;
        }
        List<User> admins = userRepository.findAll().stream().filter(u -> u.getRole() == UserRole.ADMIN).toList();
        int total = pending.size() + failed.size() + atRisk.size() + incidents.size() + withoutReply.size();
        Map<UUID, String> numbers = new HashMap<>();
        int sent = 0;
        for (User admin : admins) {
            if (admin.getEmail() == null || admin.getEmail().isBlank()) {
                continue;
            }
            String lang = Languages.shortened(admin.getLanguage());
            StringBuilder body = new StringBuilder();
            appendSection(body, lang,
                    FulfillmentMessage.SUMMARY_PENDING_HEADING.of(lang, registrationService.pendingAlertDays()),
                    pending.stream().map(r -> line(numbers, r.getOrderId(), waybills(r),
                            FulfillmentMessage.SUMMARY_DAYS_PENDING.of(lang, registrationService.daysPending(r))))
                            .toList());
            appendSection(body, lang, FulfillmentMessage.SUMMARY_FAILED_HEADING.of(lang), failed.stream().map(
                    r -> line(numbers, r.getOrderId(), waybills(r), r.getLastError() == null ? "" : r.getLastError()))
                    .toList());
            appendSection(
                    body, lang, FulfillmentMessage.SUMMARY_AT_RISK_HEADING.of(lang), atRisk
                            .stream().map(
                                    p -> line(numbers, p.getOrderId(), p.getDomesticTracking(),
                                            FulfillmentMessage.SUMMARY_DAYS_IN_WAREHOUSE.of(lang,
                                                    Duration.between(p.getReceivedAt(), Instant.now()).toDays())))
                            .toList());
            appendSection(body, lang, FulfillmentMessage.SUMMARY_INCIDENTS_HEADING.of(lang), incidents.stream()
                    .map(r -> line(numbers, r.getOrderId(), waybills(r), r.getExceptionInfo())).toList());
            appendSection(body, lang, FulfillmentMessage.SUMMARY_NO_REPLY_HEADING.of(lang), withoutReply
                    .stream().map(
                            r -> line(numbers, r.getOrderId(), waybills(r),
                                    FulfillmentMessage.SUMMARY_HOURS_WITHOUT_REPLY.of(lang,
                                            Duration.between(r.getCheckFailingSince(), Instant.now()).toHours())))
                    .toList());

            String title = FulfillmentMessage.SUMMARY_TITLE.of(lang, total);
            Map<String, Object> vars = new HashMap<>();
            vars.put("title", title);
            vars.put("preheader", FulfillmentMessage.SUMMARY_PREHEADER.of(lang));
            vars.put("bodyHtml", body.toString());
            vars.put("details", List.of(
                    List.of(FulfillmentMessage.SUMMARY_PENDING.of(lang), String.valueOf(pending.size())),
                    List.of(FulfillmentMessage.SUMMARY_FAILED.of(lang), String.valueOf(failed.size())),
                    List.of(FulfillmentMessage.SUMMARY_AT_RISK.of(lang), String.valueOf(atRisk.size())),
                    List.of(FulfillmentMessage.SUMMARY_INCIDENTS_HEADING.of(lang), String.valueOf(incidents.size())),
                    List.of(FulfillmentMessage.SUMMARY_NO_REPLY.of(lang), String.valueOf(withoutReply.size()))));
            vars.put("footer", OpsMessage.PANEL_FOOTER.of(lang));
            vars.put("footerNote", FulfillmentMessage.SUMMARY_FOOTER_NOTE.of(lang));
            emailQueue.enqueue(admin.getEmail(), title, "emails/notification", EmailFooter.inLanguage(vars, lang));
            sent++;
        }
        log.info(
                "::> [YUNFULFILLMENT] Aviso diario: {} pendiente(s), {} fallido(s), {} en riesgo, {} incidencia(s), {} sin respuesta → {} correo(s)",
                pending.size(), failed.size(), atRisk.size(), incidents.size(), withoutReply.size(), sent);
        return sent;
    }

    /**
     * Las guías de la orden del almacén, todas y legibles. Con cada bulto de 2 kg en su propia guía, una orden
     * puede llevar varias, y avisar solo de la primera dejaba al admin buscando el resto.
     */
    private static String waybills(PackOrderRegistrationEntity r) {
        return r.getYtNumber() == null ? null : r.getYtNumber().replace(",", ", ");
    }

    private String line(Map<UUID, String> numbers, UUID orderId, String reference, String note) {
        String number = numbers.computeIfAbsent(orderId,
                id -> orderRepository.findById(id).map(Order::getOrderNumber).orElse(String.valueOf(id)));
        return escape(number) + (reference == null || reference.isBlank() ? "" : " · " + escape(reference)) + " — "
                + escape(note);
    }

    private static void appendSection(StringBuilder body, String lang, String heading, List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        body.append("<p><strong>").append(escape(heading)).append("</strong></p><ul>");
        List<String> shown = new ArrayList<>(lines.subList(0, Math.min(lines.size(), MAX_LINES)));
        for (String l : shown) {
            body.append("<li>").append(l).append("</li>");
        }
        if (lines.size() > MAX_LINES) {
            body.append("<li>").append(FulfillmentMessage.SUMMARY_MORE.of(lang, lines.size() - MAX_LINES))
                    .append("</li>");
        }
        body.append("</ul>");
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
