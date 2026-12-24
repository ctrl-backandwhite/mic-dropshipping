package com.nx036.dropshipping.identity.api.controller;

import com.nx036.dropshipping.identity.api.AuthApi;
import com.nx036.dropshipping.identity.api.dto.in.ActivateDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.GoogleIdTokenDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.LoginDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.PasswordResetConfirmDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.PasswordResetRequestDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.RefreshTokenDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.RegisterDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.ResendActivationDtoIn;
import com.nx036.dropshipping.identity.api.dto.out.LoginDtoOut;
import com.nx036.dropshipping.identity.api.dto.out.RegisterDtoOut;
import com.nx036.dropshipping.identity.application.usecase.AuthUseCase;
import com.nx036.dropshipping.identity.infrastructure.security.sesion.WebSessionCookies;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authentication controller. Pure implementation of {@link AuthApi}: no business
 * logic and no manual mapping — delegates to {@link AuthUseCase} and wraps the
 * result in a {@link ResponseEntity}.
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController implements AuthApi {

    private final AuthUseCase authUseCase;

    @Override
    public ResponseEntity<RegisterDtoOut> register(RegisterDtoIn req) {
        return new ResponseEntity<>(authUseCase.register(req), HttpStatus.CREATED);
    }

    @Override
    public ResponseEntity<LoginDtoOut> login(LoginDtoIn req, HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        return new ResponseEntity<>(authUseCase.login(req, httpRequest, httpResponse), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<LoginDtoOut> loginWithGoogle(GoogleIdTokenDtoIn req, HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        return new ResponseEntity<>(authUseCase.loginWithGoogle(req, httpRequest, httpResponse), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<LoginDtoOut> refresh(RefreshTokenDtoIn req, HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        return new ResponseEntity<>(authUseCase.refresh(req, httpRequest, httpResponse), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<Void> logout(Authentication authentication, HttpServletResponse httpResponse) {
        authUseCase.logout(authentication);
        WebSessionCookies.remove(httpResponse);
        return new ResponseEntity<>(HttpStatus.NO_CONTENT);
    }

    @Override
    public ResponseEntity<Void> activate(ActivateDtoIn req) {
        authUseCase.activate(req);
        return new ResponseEntity<>(HttpStatus.NO_CONTENT);
    }

    @Override
    public ResponseEntity<Void> resendActivation(ResendActivationDtoIn req) {
        authUseCase.resendActivation(req);
        return new ResponseEntity<>(HttpStatus.NO_CONTENT);
    }

    @Override
    public ResponseEntity<Void> requestReset(PasswordResetRequestDtoIn req) {
        authUseCase.requestReset(req);
        return new ResponseEntity<>(HttpStatus.ACCEPTED);
    }

    @Override
    public ResponseEntity<Void> confirmReset(PasswordResetConfirmDtoIn req) {
        authUseCase.confirmReset(req);
        return new ResponseEntity<>(HttpStatus.NO_CONTENT);
    }
}
