package com.nx036.dropshipping.messaging.api.controller;

import com.nx036.dropshipping.messaging.api.AdminNotificationApi;
import com.nx036.dropshipping.messaging.api.dto.in.AdminNotificationSendDtoIn;
import com.nx036.dropshipping.messaging.api.dto.out.AdminNotificationSentDtoOut;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin Notifications controller — pure delegation to {@link NotificationUseCase}. */
@RestController
@RequestMapping("/api/admin/notifications")
@RequiredArgsConstructor
public class AdminNotificationController implements AdminNotificationApi {

    private final NotificationUseCase useCase;

    @Override
    public ResponseEntity<AdminNotificationSentDtoOut> send(AdminNotificationSendDtoIn body) {
        int sent = useCase.sendAdminNotification(body.getTarget(), body.getTitle(), body.getBody());
        return ResponseEntity.ok(new AdminNotificationSentDtoOut(sent));
    }
}
