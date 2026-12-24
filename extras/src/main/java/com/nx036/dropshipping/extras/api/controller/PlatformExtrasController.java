package com.nx036.dropshipping.extras.api.controller;

import com.nx036.dropshipping.catalog.api.dto.out.WarehouseDtoOut;
import com.nx036.dropshipping.catalog.api.dto.out.WarehouseStockDtoOut;
import com.nx036.dropshipping.catalog.api.mapper.WarehouseDtoMapper;
import com.nx036.dropshipping.catalog.application.usecase.WarehouseUseCase;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.extras.api.PlatformExtrasApi;
import com.nx036.dropshipping.extras.api.dto.in.OdmProjectCreateDtoIn;
import com.nx036.dropshipping.extras.api.dto.in.OdmStatusUpdateDtoIn;
import com.nx036.dropshipping.extras.api.dto.in.PodAiGenerateDtoIn;
import com.nx036.dropshipping.extras.api.dto.in.PodDesignCreateDtoIn;
import com.nx036.dropshipping.extras.api.dto.out.OdmProjectDtoOut;
import com.nx036.dropshipping.extras.api.dto.out.PodAiGenerateDtoOut;
import com.nx036.dropshipping.extras.api.dto.out.PodBlankProductDtoOut;
import com.nx036.dropshipping.extras.api.dto.out.PodDesignDtoOut;
import com.nx036.dropshipping.extras.api.mapper.OdmProjectDtoMapper;
import com.nx036.dropshipping.extras.api.mapper.PodDesignDtoMapper;
import com.nx036.dropshipping.extras.application.usecase.OdmProjectUseCase;
import com.nx036.dropshipping.extras.application.usecase.PodDesignUseCase;
import com.nx036.dropshipping.messaging.api.dto.in.SupportTicketCreateDtoIn;
import com.nx036.dropshipping.messaging.api.dto.in.SupportTicketResolveDtoIn;
import com.nx036.dropshipping.messaging.api.dto.out.PlatformNotificationDtoOut;
import com.nx036.dropshipping.messaging.api.dto.out.SupportReplyDtoOut;
import com.nx036.dropshipping.messaging.api.dto.out.SupportTicketDtoOut;
import com.nx036.dropshipping.messaging.api.dto.out.UnreadCountDtoOut;
import com.nx036.dropshipping.messaging.api.mapper.NotificationDtoMapper;
import com.nx036.dropshipping.messaging.api.mapper.SupportTicketDtoMapper;
import com.nx036.dropshipping.messaging.application.service.LocalizedNotice;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.messaging.application.usecase.SupportTicketUseCase;
import com.nx036.dropshipping.messaging.domain.enums.MessagingErrorCode;
import com.nx036.dropshipping.messaging.domain.model.SupportTicketReply;
import com.nx036.dropshipping.shipping.api.dto.in.ShippingCalculatorDtoIn;
import com.nx036.dropshipping.shipping.api.dto.out.CarbonFootprintDtoOut;
import com.nx036.dropshipping.shipping.api.dto.out.ShippingRateDtoOut;
import com.nx036.dropshipping.shipping.api.mapper.ShippingDtoMapper;
import com.nx036.dropshipping.shipping.application.usecase.ShippingUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Hosts the remaining DROP-6 (POD), DROP-7 (ODM), DROP-11 (Tickets / Notifications),
 * DROP-13 (Warehouses / Shipping calculator / ESG) endpoints. Pure implementation
 * of {@link PlatformExtrasApi}: no routing/documentation annotations and no
 * business logic here — each endpoint maps DtoIn -> domain -> DtoOut and delegates
 * to the per-aggregate use case.
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class PlatformExtrasController implements PlatformExtrasApi {

    private final PodDesignDtoMapper podMapper;
    private final PodDesignUseCase podUseCase;

    private final OdmProjectDtoMapper odmMapper;
    private final OdmProjectUseCase odmUseCase;

    private final SupportTicketDtoMapper ticketMapper;
    private final SupportTicketUseCase ticketUseCase;

    private final NotificationDtoMapper notificationMapper;
    private final NotificationUseCase notificationUseCase;
    private final LocalizedNotice localizedNotice;

    private final WarehouseDtoMapper warehouseMapper;
    private final WarehouseUseCase warehouseUseCase;

    private final ShippingDtoMapper shippingMapper;
    private final ShippingUseCase shippingUseCase;

    /* ============================== DROP-6 POD ============================== */

    @Override
    public List<PodBlankProductDtoOut> podBlanks(String lang) {
        return podMapper.toBlankDtoOutList(podUseCase.blanks(lang));
    }

    @Override
    public PodDesignDtoOut createDesign(Authentication auth, PodDesignCreateDtoIn req) {
        return podMapper.toDtoOut(podUseCase.create(UUID.fromString(auth.getName()), podMapper.toDomain(req)));
    }

    @Override
    public List<PodDesignDtoOut> myDesigns(Authentication auth) {
        return podMapper.toDtoOutList(podUseCase.myDesigns(UUID.fromString(auth.getName())));
    }

    @Override
    public PodAiGenerateDtoOut aiGenerate(PodAiGenerateDtoIn req) {
        return podMapper.toAiDtoOut(podUseCase.aiGenerate(req.getPrompt()));
    }

    @Override
    public PodDesignDtoOut renameDesign(Authentication auth, UUID id, String name) {
        return podMapper.toDtoOut(podUseCase.renameDesign(UUID.fromString(auth.getName()), id, name));
    }

    @Override
    public ResponseEntity<Void> deleteDesign(Authentication auth, UUID id) {
        podUseCase.deleteDesign(UUID.fromString(auth.getName()), id);
        return ResponseEntity.noContent().build();
    }

    /* ============================== DROP-7 ODM/OEM ============================== */

    @Override
    public OdmProjectDtoOut createOdm(Authentication auth, OdmProjectCreateDtoIn req) {
        return odmMapper.toDtoOut(odmUseCase.create(UUID.fromString(auth.getName()), odmMapper.toDomain(req)));
    }

    @Override
    public List<OdmProjectDtoOut> myOdm(Authentication auth) {
        return odmMapper.toDtoOutList(odmUseCase.myProjects(UUID.fromString(auth.getName())));
    }

    @Override
    public List<OdmProjectDtoOut> adminOdm(String status) {
        return odmMapper.toDtoOutList(odmUseCase.adminList(status));
    }

    @Override
    public OdmProjectDtoOut setOdmStatus(UUID id, OdmStatusUpdateDtoIn req) {
        return odmMapper.toDtoOut(odmUseCase.setStatus(id, req.getStatus()));
    }

    @Override
    public OdmProjectDtoOut getOdm(Authentication auth, UUID id) {
        return odmMapper.toDtoOut(odmUseCase.getById(UUID.fromString(auth.getName()), id));
    }

    @Override
    public OdmProjectDtoOut updateOdm(Authentication auth, UUID id, OdmProjectCreateDtoIn req) {
        return odmMapper.toDtoOut(odmUseCase.update(UUID.fromString(auth.getName()), id, odmMapper.toDomain(req)));
    }

    @Override
    public ResponseEntity<Void> deleteOdm(Authentication auth, UUID id) {
        odmUseCase.delete(UUID.fromString(auth.getName()), id);
        return ResponseEntity.noContent().build();
    }

    /* ============================== DROP-11 Tickets ============================== */

    @Override
    public SupportTicketDtoOut openTicket(Authentication auth, SupportTicketCreateDtoIn req) {
        return ticketMapper.toDtoOut(ticketUseCase.open(UUID.fromString(auth.getName()), ticketMapper.toDomain(req)));
    }

    @Override
    public List<SupportTicketDtoOut> myTickets(Authentication auth) {
        return ticketMapper.toDtoOutList(ticketUseCase.myTickets(UUID.fromString(auth.getName())));
    }

    @Override
    public List<SupportTicketDtoOut> adminTickets(String status) {
        return ticketMapper.toDtoOutList(ticketUseCase.adminList(status));
    }

    @Override
    public SupportTicketDtoOut resolve(UUID id, SupportTicketResolveDtoIn req) {
        return ticketMapper.toDtoOut(ticketUseCase.resolve(id, req.getResolution()));
    }

    @Override
    public List<SupportReplyDtoOut> myTicketReplies(Authentication auth, UUID id) {
        return toReplyDtos(ticketUseCase.listReplies(id, UUID.fromString(auth.getName()), false));
    }

    @Override
    public SupportReplyDtoOut myTicketReply(Authentication auth, UUID id, Map<String, String> body) {
        return toReplyDto(ticketUseCase.addReply(id, UUID.fromString(auth.getName()), false, body.get("body")));
    }

    @Override
    public List<SupportReplyDtoOut> adminTicketReplies(UUID id) {
        return toReplyDtos(ticketUseCase.listReplies(id, null, true));
    }

    @Override
    public SupportReplyDtoOut adminTicketReply(Authentication auth, UUID id, Map<String, String> body) {
        return toReplyDto(ticketUseCase.addReply(id, UUID.fromString(auth.getName()), true, body.get("body")));
    }

    private static List<SupportReplyDtoOut> toReplyDtos(List<SupportTicketReply> replies) {
        return replies.stream().map(PlatformExtrasController::toReplyDto).toList();
    }

    private static SupportReplyDtoOut toReplyDto(SupportTicketReply r) {
        return SupportReplyDtoOut.builder().id(r.id()).fromSupport(r.fromSupport()).body(r.body())
                .createdAt(r.createdAt()).build();
    }

    /* ============================== DROP-11 Notifications ============================== */

    @Override
    public List<PlatformNotificationDtoOut> notifications(Authentication auth, String folder) {
        NotificationUseCase.Folder f;
        try {
            f = NotificationUseCase.Folder.valueOf(folder == null ? "INBOX" : folder.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            f = NotificationUseCase.Folder.INBOX;
        }
        return notificationMapper.toDtoOutList(localizedNotice.en(LocaleHolder.get(),
                notificationUseCase.myNotifications(UUID.fromString(auth.getName()), f)));
    }

    @Override
    public void archiveNotification(Authentication auth, UUID id) {
        notificationUseCase.archive(id, UUID.fromString(auth.getName()));
    }

    @Override
    public void unarchiveNotification(Authentication auth, UUID id) {
        notificationUseCase.unarchive(id, UUID.fromString(auth.getName()));
    }

    @Override
    public void trashNotification(Authentication auth, UUID id) {
        notificationUseCase.moveToTrash(id, UUID.fromString(auth.getName()));
    }

    @Override
    public void restoreNotification(Authentication auth, UUID id) {
        notificationUseCase.restore(id, UUID.fromString(auth.getName()));
    }

    @Override
    public void deleteNotificationPermanently(Authentication auth, UUID id) {
        notificationUseCase.deletePermanently(id, UUID.fromString(auth.getName()));
    }

    @Override
    public void setNotificationStatus(Authentication auth, UUID id, String value) {
        NotificationUseCase.Status s;
        try {
            s = NotificationUseCase.Status.valueOf(value == null ? "RECEIVED" : value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(MessagingErrorCode.NOTIFICATION_STATUS_INVALID, value);
        }
        notificationUseCase.setStatus(id, UUID.fromString(auth.getName()), s);
    }

    @Override
    public UnreadCountDtoOut unreadCount(Authentication auth) {
        return notificationMapper.toUnreadDtoOut(notificationUseCase.unreadCount(UUID.fromString(auth.getName())));
    }

    @Override
    public void markRead(Authentication auth, UUID id) {
        notificationUseCase.markRead(id, UUID.fromString(auth.getName()));
    }

    @Override
    public void markAllRead(Authentication auth) {
        notificationUseCase.markAllRead(UUID.fromString(auth.getName()));
    }

    /* ============================== DROP-13 Warehouses / Shipping calc / ESG ============================== */

    @Override
    public List<WarehouseDtoOut> warehouses() {
        return warehouseMapper.toDtoOutList(warehouseUseCase.listActive());
    }

    @Override
    public List<WarehouseStockDtoOut> stockPerWarehouse(UUID id) {
        return warehouseMapper.toStockDtoOutList(warehouseUseCase.stockPerWarehouse(id));
    }

    @Override
    public List<ShippingRateDtoOut> shippingCalculator(ShippingCalculatorDtoIn req) {
        return shippingMapper.toRateDtoOutList(shippingUseCase.calculate(req.effectiveWeight(), req.effectiveQty()));
    }

    @Override
    public CarbonFootprintDtoOut carbonFootprint(ShippingCalculatorDtoIn req) {
        return shippingMapper
                .toCarbonDtoOut(shippingUseCase.carbonFootprint(req.effectiveWeight(), req.effectiveQty()));
    }
}
