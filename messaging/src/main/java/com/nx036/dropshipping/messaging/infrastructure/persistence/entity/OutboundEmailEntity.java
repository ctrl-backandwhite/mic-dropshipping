package com.nx036.dropshipping.messaging.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "outbound_email")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OutboundEmailEntity {

    @Id
    @GeneratedValue
    @Column(columnDefinition = "uuid")
    private UUID id;

    @Column(name = "to_address", nullable = false, length = 254)
    private String toAddress;

    @Column(name = "reply_to", length = 254)
    private String replyTo;

    @Column(nullable = false, length = 300)
    private String subject;

    @Column(name = "body_html", nullable = false, columnDefinition = "TEXT")
    private String bodyHtml;

    @Column(length = 80)
    private String template;

    /**
     * Imágenes a adjuntar como inline (Content-ID), serializadas como JSON {@code {cid: urlPublica}}.
     * El HTML las referencia con {@code src="cid:<clave>"} y el dispatcher las descarga del storage al
     * enviar. Null o vacío = el correo no lleva imágenes propias (solo, si acaso, iconos del classpath).
     */
    @Column(name = "inline_images", columnDefinition = "TEXT")
    private String inlineImages;

    // Adjunto opcional (PDF de la factura del plan). Los bytes viajan con el correo hasta que el envío
    // diferido los adjunta como fichero.
    @Column(name = "attachment_bytes")
    private byte[] attachmentBytes;

    @Column(name = "attachment_filename", length = 200)
    private String attachmentFilename;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "attempt_count")
    private int attemptCount;

    @Column(name = "sent_at")
    private Instant sentAt;

    /**
     * Momento a partir del cual el barrido puede volver a intentar enviar este correo. Null = puede
     * salir ya. Al fallar por causa temporal (p. ej. rate-limit del proveedor) se aplaza aquí con
     * backoff creciente, en lugar de reintentar cada 15 s y agotar los intentos dentro de la misma
     * ventana de bloqueo.
     */
    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "error_message", length = 2000)
    private String errorMessage;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
