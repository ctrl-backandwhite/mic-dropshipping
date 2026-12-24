package com.nx036.dropshipping.identity.api.controller;

import com.nx036.dropshipping.identity.api.TotpApi;
import com.nx036.dropshipping.identity.api.dto.in.TotpDisableDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.TotpReauthDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.TotpVerifyDtoIn;
import com.nx036.dropshipping.identity.api.dto.out.TotpBackupCodesDtoOut;
import com.nx036.dropshipping.identity.api.dto.out.TotpEnableDtoOut;
import com.nx036.dropshipping.identity.api.dto.out.TotpSetupDtoOut;
import com.nx036.dropshipping.identity.api.dto.out.TotpStatusDtoOut;
import com.nx036.dropshipping.identity.api.mapper.TotpDtoMapper;
import com.nx036.dropshipping.identity.application.usecase.TotpUseCase;
import com.nx036.dropshipping.identity.infrastructure.security.jwt.UserTokenService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * TOTP two-factor authentication controller. Pure implementation of
 * {@link TotpApi}: injects the {@link TotpDtoMapper} + {@link TotpUseCase};
 * delegates each operation and maps the result to the DtoOut. No business logic,
 * no manual mapping.
 */
@RestController
@RequestMapping("/api/me/2fa")
@RequiredArgsConstructor
public class TotpController implements TotpApi {

    private final TotpDtoMapper mapper;
    private final TotpUseCase useCase;

    @Override
    public ResponseEntity<TotpSetupDtoOut> setup(Authentication auth, TotpReauthDtoIn req) {
        String password = req == null ? null : req.getPassword();
        return new ResponseEntity<>(
                mapper.toSetupDtoOut(
                        useCase.setup(UUID.fromString(auth.getName()), password, UserTokenService.deviceOf(auth))),
                HttpStatus.OK);
    }

    @Override
    public ResponseEntity<TotpEnableDtoOut> verifyAndEnable(Authentication auth, TotpVerifyDtoIn req) {
        return new ResponseEntity<>(mapper.toEnableDtoOut(useCase.verifyAndEnable(UUID.fromString(auth.getName()),
                req.getOtp(), req.getPassword(), UserTokenService.deviceOf(auth))), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<Void> disable(Authentication auth, TotpDisableDtoIn req) {
        useCase.disableWithPassword(UUID.fromString(auth.getName()), req.getPassword());
        return new ResponseEntity<>(HttpStatus.NO_CONTENT);
    }

    @Override
    public ResponseEntity<TotpBackupCodesDtoOut> regenerate(Authentication auth, TotpReauthDtoIn req) {
        TotpReauthDtoIn data = req == null ? new TotpReauthDtoIn() : req;
        return new ResponseEntity<>(mapper.toBackupCodesDtoOut(
                useCase.regenerateBackupCodes(UUID.fromString(auth.getName()), data.getPassword(), data.getOtp())),
                HttpStatus.OK);
    }

    @Override
    public ResponseEntity<TotpStatusDtoOut> status(Authentication auth) {
        return new ResponseEntity<>(mapper.toStatusDtoOut(useCase.isEnabled(UUID.fromString(auth.getName()))),
                HttpStatus.OK);
    }
}
