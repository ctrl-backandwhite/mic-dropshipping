package com.nx036.dropshipping.messaging.api.controller;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.api.dto.in.PushPreferencesDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Los interruptores de push de la app: «ofertas y novedades» (marketing) y «mis pedidos» (orders).
 *
 * <p>Son independientes de la baja del correo ({@code users.marketing_opt_out}): el push de marketing sale
 * solo si NO hay baja de correo Y el interruptor está encendido. Apagar uno no borra ningún aviso del buzón.
 */
@Tag(name = "Me · preferencias de push")
@RestController
@RequestMapping("/api/me/push-preferences")
@RequiredArgsConstructor
public class MePushPreferencesController {

    private final UserRepository userRepository;

    @Operation(summary = "Interruptores de push de la persona autenticada")
    @GetMapping
    @Transactional(readOnly = true)
    public ResponseEntity<PushPreferencesDto> get(Authentication auth) {
        return ResponseEntity.ok(vista(user(auth)));
    }

    @Operation(summary = "Guarda los interruptores de push (los dos campos son obligatorios)")
    @PutMapping
    @Transactional
    public ResponseEntity<PushPreferencesDto> update(Authentication auth, @Valid @RequestBody PushPreferencesDto body) {
        UserEntity u = user(auth);
        u.setPushMarketing(body.marketing());
        u.setPushOrders(body.orders());
        return ResponseEntity.ok(vista(userRepository.save(u)));
    }

    private UserEntity user(Authentication auth) {
        return userRepository.findById(UUID.fromString(auth.getName()))
                .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND));
    }

    private static PushPreferencesDto vista(UserEntity u) {
        return new PushPreferencesDto(u.isPushMarketing(), u.isPushOrders());
    }
}
