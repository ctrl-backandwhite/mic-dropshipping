package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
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
        Map<UUID, String> numbers = new HashMap<>();
        StringBuilder body = new StringBuilder();
        appendSection(body,
                "Pendientes de enviar al almacén (más de " + registrationService.pendingAlertDays() + " días)",
                pending.stream().map(r -> line(numbers, r.getOrderId(), guias(r),
                        registrationService.daysPending(r) + " días pendiente")).toList());
        appendSection(body, "Envíos fallidos (no se reintentan solos)",
                failed.stream().map(
                        r -> line(numbers, r.getOrderId(), guias(r), r.getLastError() == null ? "" : r.getLastError()))
                        .toList());
        appendSection(body, "Bultos en riesgo de destrucción (20 días o más en el almacén sin orden)",
                atRisk.stream()
                        .map(p -> line(numbers, p.getOrderId(), p.getDomesticTracking(),
                                Duration.between(p.getReceivedAt(), Instant.now()).toDays() + " días en el almacén"))
                        .toList());
        appendSection(body, "Incidencias en el almacén",
                incidents.stream().map(r -> line(numbers, r.getOrderId(), guias(r), r.getExceptionInfo())).toList());
        appendSection(body, "El almacén no responde a la consulta de estado (más de 6 h)",
                withoutReply.stream().map(r -> line(numbers, r.getOrderId(), guias(r),
                        Duration.between(r.getCheckFailingSince(), Instant.now()).toHours() + " h sin respuesta"))
                        .toList());

        String title = "Almacén de Yunfulfillment: "
                + (pending.size() + failed.size() + atRisk.size() + incidents.size() + withoutReply.size())
                + " aviso(s) por revisar";
        int sent = 0;
        for (User admin : admins) {
            if (admin.getEmail() == null || admin.getEmail().isBlank()) {
                continue;
            }
            Map<String, Object> vars = new HashMap<>();
            vars.put("title", title);
            vars.put("preheader", "Hay pedidos del almacén que requieren tu atención");
            vars.put("bodyHtml", body.toString());
            vars.put("details",
                    List.of(List.of("Pendientes de enviar", String.valueOf(pending.size())),
                            List.of("Envíos fallidos", String.valueOf(failed.size())),
                            List.of("Bultos en riesgo de destrucción", String.valueOf(atRisk.size())),
                            List.of("Incidencias en el almacén", String.valueOf(incidents.size())),
                            List.of("Sin respuesta del almacén", String.valueOf(withoutReply.size()))));
            vars.put("footer", "NX036 · Panel de administración");
            vars.put("footerNote", "Resumen diario. Entra en Logística → Compras para enviar o cancelar.");
            emailQueue.enqueue(admin.getEmail(), title, "emails/notification", vars);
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
    private static String guias(PackOrderRegistrationEntity r) {
        return r.getYtNumber() == null ? null : r.getYtNumber().replace(",", ", ");
    }

    private String line(Map<UUID, String> numbers, UUID orderId, String reference, String note) {
        String number = numbers.computeIfAbsent(orderId,
                id -> orderRepository.findById(id).map(Order::getOrderNumber).orElse(String.valueOf(id)));
        return escape(number) + (reference == null || reference.isBlank() ? "" : " · " + escape(reference)) + " — "
                + escape(note);
    }

    private static void appendSection(StringBuilder body, String heading, List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        body.append("<p><strong>").append(escape(heading)).append("</strong></p><ul>");
        List<String> shown = new ArrayList<>(lines.subList(0, Math.min(lines.size(), MAX_LINES)));
        for (String l : shown) {
            body.append("<li>").append(l).append("</li>");
        }
        if (lines.size() > MAX_LINES) {
            body.append("<li>… y ").append(lines.size() - MAX_LINES).append(" más</li>");
        }
        body.append("</ul>");
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
