package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentMessage;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.EmailFooter;
import com.nx036.dropshipping.messaging.domain.enums.OpsMessage;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Avisa por correo a los administradores de algo que el almacén de Yunfulfillment ha dicho de una orden
 * (una incidencia, una anulación). Es el mismo canal y la misma plantilla que el resumen diario
 * ({@link PackOrderAlertService}); al comprador NUNCA llega nada de esto.
 *
 * <p>Nunca lanza: un correo que no sale no puede deshacer el seguimiento que lo provocó.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WarehouseStaffNotifier {

    private final UserRepository userRepository;
    private final EmailQueueService emailQueue;

    /**
     * @param titleIn  el asunto en el idioma que se le pida: cada administrador lo recibe en el suyo
     * @param detailIn el cuerpo, igual
     * @return cuántos correos se encolaron
     */
    public int notifyAdmins(UnaryOperator<String> titleIn, UnaryOperator<String> detailIn) {
        int sent = 0;
        try {
            List<User> admins = userRepository.findAll().stream().filter(u -> u.getRole() == UserRole.ADMIN).toList();
            for (User admin : admins) {
                if (admin.getEmail() == null || admin.getEmail().isBlank()) {
                    continue;
                }
                String lang = Languages.shortened(admin.getLanguage());
                String title = titleIn.apply(lang);
                Map<String, Object> vars = new HashMap<>();
                vars.put("title", title);
                vars.put("preheader", title);
                vars.put("bodyHtml", "<p>" + escape(detailIn.apply(lang)) + "</p>");
                vars.put("details", List.of());
                vars.put("footer", OpsMessage.PANEL_FOOTER.of(lang));
                vars.put("footerNote", FulfillmentMessage.STAFF_FOOTER_NOTE.of(lang));
                emailQueue.enqueue(admin.getEmail(), title, "emails/notification", EmailFooter.inLanguage(vars, lang));
                sent++;
            }
        } catch (RuntimeException e) {
            log.warn("Almacén: no se pudo avisar al personal: {}", e.getMessage());
        }
        return sent;
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
