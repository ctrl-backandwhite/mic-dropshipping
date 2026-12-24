package com.nx036.dropshipping.messaging.application.service;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.domain.enums.OpsMessage;
import com.nx036.dropshipping.messaging.domain.enums.ServiceNoticeLabel;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Formulario público "Contáctanos": crea una notificación IN_APP en la bandeja de CADA administrador
 * con los datos del contacto y, además, envía un email a cada admin (con Reply-To = email del remitente,
 * para poder responder directamente) y un acuse de recibo profesional al remitente. No expone si el email
 * existe ni requiere sesión.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContactService {

    private static final int MAX_MESSAGE = 4000;

    private final UserRepository userRepository;
    private final NotificationRepository notificationRepository;
    private final EmailQueueService emailQueue;

    @Transactional
    public void submit(String name, String email, String subject, String message) {
        String cleanEmail = email == null ? "" : email.trim();
        String cleanMessage = message == null ? "" : message.trim();
        if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
            throw new BusinessException(ErrorCode.CONTACT_INVALID).because("email");
        }
        if (cleanMessage.isBlank()) {
            throw new BusinessException(ErrorCode.CONTACT_INVALID).because("message");
        }
        if (cleanMessage.length() > MAX_MESSAGE) {
            cleanMessage = cleanMessage.substring(0, MAX_MESSAGE);
        }
        String cleanName = name == null ? "" : name.trim();
        String cleanSubject = subject == null ? "" : subject.trim();

        String sender = cleanName.isBlank() ? cleanEmail : cleanName + " <" + cleanEmail + ">";

        Map<String, Object> payload = new HashMap<>();
        payload.put("name", cleanName);
        payload.put("email", cleanEmail);
        payload.put("subject", cleanSubject);
        payload.put("message", cleanMessage);
        // El idioma en el que escribió: con él se le avisará de los cambios de estado si no tiene cuenta.
        payload.put("lang", LocaleHolder.get());

        List<User> admins = userRepository.findAll().stream().filter(u -> u.getRole() == UserRole.ADMIN).toList();
        for (User admin : admins) {
            String adminLang = Languages.shortened(admin.getLanguage());
            notificationRepository.save(
                    PlatformNotification.builder().userId(admin.getId()).title(requestTitle(cleanSubject, adminLang))
                            .body(OpsMessage.CONTACT_FROM.of(adminLang, sender) + "\n\n" + cleanMessage)
                            .eventType("CONTACT_REQUEST").channel("IN_APP").payload(payload).build());
        }

        notifyAdminsByEmail(admins, cleanName, cleanEmail, cleanSubject, cleanMessage);
        sendAcknowledgement(cleanName, cleanEmail, cleanSubject);

        log.info("::> [CONTACT] Solicitud de {} → notificados {} admin(s)", MaskedEmail.de(cleanEmail), admins.size());
    }

    /**
     * Respuesta del admin al usuario desde el panel: envía un email al {@code email} indicado con el
     * asunto y el mensaje redactados por el administrador. El Reply-To queda en el buzón de soporte.
     */
    @Transactional
    public void replyTo(String email, String subject, String message) {
        String cleanEmail = email == null ? "" : email.trim();
        String cleanSubject = subject == null ? "" : subject.trim();
        String cleanMessage = message == null ? "" : message.trim();
        if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
            throw new BusinessException(ErrorCode.CONTACT_INVALID).because("email");
        }
        if (cleanSubject.isBlank()) {
            throw new BusinessException(ErrorCode.CONTACT_INVALID).because("subject");
        }
        if (cleanMessage.isBlank()) {
            throw new BusinessException(ErrorCode.CONTACT_INVALID).because("message");
        }
        if (cleanMessage.length() > MAX_MESSAGE) {
            cleanMessage = cleanMessage.substring(0, MAX_MESSAGE);
        }

        // El idioma del correo es el de quien lo recibe (su cuenta, si la tiene), NO el del admin que responde.
        String lang = Languages
                .shortened(userRepository.findByEmail(cleanEmail.toLowerCase()).map(User::getLanguage).orElse(null));
        Map<String, Object> vars = new HashMap<>();
        vars.put("title", cleanSubject);
        vars.put("bodyHtml", toHtml(cleanMessage));
        vars.put("footer", "NX036");
        vars.put("footerNote", ServiceNoticeLabel.CONTACT_REPLY_FOOTER.of(lang));
        emailQueue.enqueue(cleanEmail, cleanSubject, "emails/notification", EmailFooter.inLanguage(vars, lang));

        log.info("::> [CONTACT] Respuesta de admin enviada a {}", MaskedEmail.de(cleanEmail));
    }

    /** El asunto en el idioma de quien lo lee, con el motivo que escribió la persona si lo puso. */
    private static String requestTitle(String subject, String lang) {
        return subject.isBlank()
                ? OpsMessage.CONTACT_REQUEST_TITLE.of(lang)
                : OpsMessage.CONTACT_REQUEST_TITLE_WITH_SUBJECT.of(lang, subject);
    }

    private void notifyAdminsByEmail(List<User> admins, String name, String senderEmail, String subject,
            String message) {
        String sender = name.isBlank() ? senderEmail : name + " <" + senderEmail + ">";
        for (User admin : admins) {
            String adminEmail = admin.getEmail();
            if (adminEmail == null || adminEmail.isBlank()) {
                continue;
            }
            String lang = Languages.shortened(admin.getLanguage());
            String title = requestTitle(subject, lang);
            Map<String, Object> vars = new HashMap<>();
            vars.put("title", title);
            vars.put("preheader", OpsMessage.CONTACT_PREHEADER.of(lang, sender));
            vars.put("bodyHtml", toHtml(message));
            List<List<String>> details = new ArrayList<>();
            details.add(List.of(OpsMessage.CONTACT_NAME.of(lang), name.isBlank() ? "—" : escape(name)));
            details.add(List.of("Email", escape(senderEmail)));
            details.add(List.of(OpsMessage.CONTACT_SUBJECT.of(lang), subject.isBlank() ? "—" : escape(subject)));
            vars.put("details", details);
            vars.put("footer", OpsMessage.PANEL_FOOTER.of(lang));
            vars.put("footerNote", OpsMessage.CONTACT_REPLY_NOTE.of(lang, senderEmail));
            // Reply-To = email del remitente: el admin responde desde su bandeja y le llega al usuario.
            emailQueue.enqueue(adminEmail, senderEmail, title, "emails/notification",
                    EmailFooter.inLanguage(vars, lang));
        }
    }

    private void sendAcknowledgement(String name, String senderEmail, String subject) {
        // Quien escribe por el formulario suele ser público: si tiene cuenta manda su idioma; si no, el de la
        // petición (X-Lang o Accept-Language), que es en el que acaba de leer la web.
        String lang = Languages.shortened(userRepository.findByEmail(senderEmail.toLowerCase()).map(User::getLanguage)
                .orElse(LocaleHolder.get()));
        String title = ServiceNoticeLabel.ACK_TITLE.of(lang);
        String[] deadline = ServiceNoticeLabel.ACK_P2.of(lang).split("\\{hours}", 2);
        Map<String, Object> vars = new HashMap<>();
        vars.put("title", title);
        vars.put("preheader", ServiceNoticeLabel.ACK_PREHEADER.of(lang));
        vars.put("greeting",
                name == null || name.isBlank()
                        ? ServiceNoticeLabel.ACK_GREETING.of(lang)
                        : ServiceNoticeLabel.ACK_GREETING_NAME.of(lang, Map.of("name", name)));
        vars.put("intro", ServiceNoticeLabel.ACK_P1.of(lang));
        vars.put("timeBefore", deadline[0]);
        vars.put("hours", ServiceNoticeLabel.ACK_HOURS.of(lang));
        vars.put("timeAfter", deadline.length > 1 ? deadline[1] : "");
        vars.put("subject", subject);
        vars.put("subjectLabel", ServiceNoticeLabel.ACK_SUBJECT_LABEL.of(lang));
        vars.put("bye", ServiceNoticeLabel.ACK_BYE.of(lang));
        vars.put("team", ServiceNoticeLabel.ACK_TEAM.of(lang));
        vars.put("footerNote", ServiceNoticeLabel.ACK_FOOTER.of(lang));
        vars.put("lang", lang);
        emailQueue.enqueue(senderEmail, title + " — NX036", "emails/contact-ack", vars);
    }

    /** Escapa el texto plano del usuario y conserva los saltos de línea para su render en el email. */
    private static String toHtml(String text) {
        return escape(text).replace("\n", "<br/>");
    }

    /** Escapa los caracteres HTML de un valor de usuario (se renderiza con th:utext en la plantilla). */
    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
