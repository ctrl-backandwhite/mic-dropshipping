package com.nx036.dropshipping.messaging.api.controller;

import com.nx036.dropshipping.messaging.api.dto.NewsletterRequests;
import com.nx036.dropshipping.messaging.application.service.NewsletterService;
import com.nx036.dropshipping.messaging.application.service.NewsletterService.SubscribeResult;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Public newsletter subscribe / unsubscribe. */
@RestController
@RequestMapping("/api/newsletter")
@RequiredArgsConstructor
public class NewsletterController {

    private final NewsletterService newsletterService;

    @PostMapping("/subscribe")
    public ResponseEntity<Map<String, Object>> subscribe(@Valid @RequestBody NewsletterRequests.Subscribe body,
            Authentication auth) {
        UUID userId = auth != null && auth.getName() != null ? safeUuid(auth.getName()) : null;
        SubscribeResult result = newsletterService.subscribe(body.email(), userId, "storefront");
        return ResponseEntity.ok(Map.of("status", result.status(), "alreadySubscribed", result.alreadySubscribed()));
    }

    /** El enlace del correo. Va por GET porque se abre desde el propio mensaje, con un clic. */
    @GetMapping("/confirm")
    public ResponseEntity<Map<String, Object>> confirm(@RequestParam String token) {
        return ResponseEntity.ok(Map.of("confirmed", newsletterService.confirm(token)));
    }

    @PostMapping("/unsubscribe")
    public ResponseEntity<Map<String, Object>> unsubscribe(@Valid @RequestBody NewsletterRequests.Unsubscribe body) {
        boolean ok = newsletterService.unsubscribe(body.token());
        return ResponseEntity.ok(Map.of("unsubscribed", ok));
    }

    private static UUID safeUuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (Exception e) {
            return null;
        }
    }
}
