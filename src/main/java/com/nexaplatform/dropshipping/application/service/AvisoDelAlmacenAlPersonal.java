package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.BrandTagline;
import com.nexaplatform.dropshipping.domain.enums.UserRole;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import com.nexaplatform.dropshipping.infrastructure.integration.locale.LocaleHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
public class AvisoDelAlmacenAlPersonal {

    private final UserRepository userRepository;
    private final EmailQueueService emailQueue;

    /**
     * @return cuántos correos se encolaron
     */
    public int avisa(String titulo, String detalle) {
        int sent = 0;
        try {
            List<User> admins = userRepository.findAll().stream().filter(u -> u.getRole() == UserRole.ADMIN).toList();
            for (User admin : admins) {
                if (admin.getEmail() == null || admin.getEmail().isBlank()) {
                    continue;
                }
                Map<String, Object> vars = new HashMap<>();
                vars.put("title", titulo);
                vars.put("preheader", titulo);
                vars.put("bodyHtml", "<p>" + escape(detalle) + "</p>");
                vars.put("details", List.of());
                vars.put("footer", "NX036 · Panel de administración");
                vars.put("footerNote", "Aviso del seguimiento automático del almacén. Entra en Logística → Compras.");
                vars.put("tagline", BrandTagline.of(LocaleHolder.get()));
                emailQueue.enqueue(admin.getEmail(), titulo, "emails/notification", vars);
                sent++;
            }
        } catch (RuntimeException e) {
            log.warn("Almacén: no se pudo avisar al personal ({}): {}", titulo, e.getMessage());
        }
        return sent;
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
