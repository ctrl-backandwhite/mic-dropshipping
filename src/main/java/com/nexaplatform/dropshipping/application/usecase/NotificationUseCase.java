package com.nexaplatform.dropshipping.application.usecase;

import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import com.nexaplatform.dropshipping.domain.enums.SourcingStage;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.domain.model.UnreadCount;

import java.util.List;
import java.util.UUID;

/**
 * Use-case port for the notification aggregate (DROP-11). Operates on the
 * {@link PlatformNotification} domain model; operations are scoped to the owning
 * {@code userId}.
 */
public interface NotificationUseCase {

    /** Carpeta del buzón. INBOX = ni archivada ni en papelera; ARCHIVED = archivada; TRASH = papelera. */
    enum Folder {
        INBOX, ARCHIVED, TRASH
    }

    /** Flujo de gestión tipo ticket: NEW → RECEIVED → IN_PROGRESS ⇄ WAITING → RESOLVED. */
    enum Status {
        NEW, RECEIVED, IN_PROGRESS, WAITING, RESOLVED
    }

    /** Cambia el estado de gestión de una notificación (transición manual del gestor). */
    void setStatus(UUID id, UUID ownerUserId, Status status);

    /**
     * Deja en el buzón de la aplicación el aviso de que un pedido ha quedado pagado.
     *
     * <p>Hasta ahora el pago solo salía por correo y por Kafka hacia el servicio de notificaciones:
     * quien pagaba desde la aplicación abría «Avisos» y lo encontraba VACÍO, con el pedido ya cobrado.
     *
     * <p>No puede tumbar el cobro: se llama best-effort desde el checkout y su fallo se registra.
     */
    void orderPaid(UUID userId, String orderNumber, String lang);

    /**
     * Deja en el buzón (y, por el evento del buzón, en el móvil) el aviso de que el pedido salió o llegó, o de
     * que un bulto cambió de fase: {@code eventType} es uno de {@code ORDER_SHIPPED}, {@code ORDER_IN_CUSTOMS},
     * {@code ORDER_IN_DESTINATION}, {@code ORDER_OUT_FOR_DELIVERY},
     * {@code ORDER_DELIVERED}, {@code ORDER_SHIPMENT_INCIDENT} u {@code ORDER_RETURNED}. El pedido va en
     * {@code payload.orderId}. Con {@code taxesOnDelivery} el texto recuerda que el impuesto se paga al recibir.
     *
     * <p>No puede tumbar el seguimiento: se llama best-effort.
     */
    void orderShipmentPhase(UUID userId, UUID orderId, String orderNumber, ShipmentPhase phase, String lang,
            boolean taxesOnDelivery);

    /**
     * Deja en el buzón ({@code ORDER_PARCEL_DELIVERED}, y por él en el móvil) que uno de los paquetes de un pedido
     * que viaja en varios ya se entregó. {@code parcel} es el texto «Paquete 2 de 3» en el idioma del comprador.
     * Se llama best-effort.
     */
    void orderParcelDelivered(UUID userId, UUID orderId, String orderNumber, String parcel, String lang);

    /**
     * Deja en el buzón (y, por el evento del buzón, en el móvil) el aviso de que el pedido va camino del
     * almacén o ha llegado a él: {@code ORDER_TO_WAREHOUSE} u {@code ORDER_AT_WAREHOUSE}. El pedido va en
     * {@code payload.orderId}. Una etapa que no se avisa no deja nada. Se llama best-effort.
     */
    void orderSourcingStage(UUID userId, UUID orderId, String orderNumber, SourcingStage stage, String lang);

    /** Lists the user's notifications in a folder, newest first. */
    List<PlatformNotification> myNotifications(UUID userId, Folder folder);

    // Las mutaciones sobre una notificación concreta llevan el {@code ownerUserId} del usuario autenticado:
    // la implementación rechaza (404) si la notificación no le pertenece — evita IDOR entre buzones.

    /** Archiva (saca de Recibidos) una notificación del usuario. */
    void archive(UUID id, UUID ownerUserId);

    /** Devuelve una notificación archivada a Recibidos. */
    void unarchive(UUID id, UUID ownerUserId);

    /** Envía una notificación a la papelera (borrado lógico). */
    void moveToTrash(UUID id, UUID ownerUserId);

    /** Restaura una notificación desde la papelera. */
    void restore(UUID id, UUID ownerUserId);

    /** Elimina definitivamente una notificación (solo desde la papelera). */
    void deletePermanently(UUID id, UUID ownerUserId);

    /** Returns the user's unread-notification count. */
    UnreadCount unreadCount(UUID userId);

    /** Marks a single notification as read (no-op if already read or missing). */
    void markRead(UUID id, UUID ownerUserId);

    /** Marks all of the user's notifications as read. */
    void markAllRead(UUID userId);

    /**
     * Admin: sends a notification. {@code target} = "all" (or blank) broadcasts to every
     * user; otherwise it is treated as a recipient email. Returns the number created.
     */
    int sendAdminNotification(String target, String title, String body);
}
