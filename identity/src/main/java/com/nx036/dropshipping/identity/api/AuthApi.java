package com.nx036.dropshipping.identity.api;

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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * API contract + OpenAPI documentation for the Authentication resource.
 * The controller only implements these methods; all routing and Swagger
 * documentation live here (springdoc "API interface" pattern).
 */
@Tag(name = "Auth")
public interface AuthApi {

    @Operation(summary = "Register a new account")
    @PostMapping("/register")
    ResponseEntity<RegisterDtoOut> register(@Valid @RequestBody RegisterDtoIn req);

    @Operation(summary = "Authenticate and return a Bearer token pair")
    @PostMapping("/login")
    ResponseEntity<LoginDtoOut> login(@Valid @RequestBody LoginDtoIn req, HttpServletRequest httpRequest,
            HttpServletResponse httpResponse);

    @Operation(summary = "Sign in with the Google ID token from the native Android account picker")
    @PostMapping("/google/id-token")
    ResponseEntity<LoginDtoOut> loginWithGoogle(@Valid @RequestBody GoogleIdTokenDtoIn req,
            HttpServletRequest httpRequest, HttpServletResponse httpResponse);

    @Operation(summary = "Exchange a refresh token for a fresh token pair")
    @PostMapping("/refresh")
    ResponseEntity<LoginDtoOut> refresh(@Valid @RequestBody RefreshTokenDtoIn req, HttpServletRequest httpRequest,
            HttpServletResponse httpResponse);

    @Operation(summary = "Close the session on this device (logout)")
    @PostMapping("/logout")
    ResponseEntity<Void> logout(Authentication authentication, HttpServletResponse httpResponse);

    @Operation(summary = "Activate an account with an activation code")
    @PostMapping("/activate")
    ResponseEntity<Void> activate(@Valid @RequestBody ActivateDtoIn req);

    @Operation(summary = "Resend the activation code to an email (neutral response)")
    @PostMapping("/activate/resend")
    ResponseEntity<Void> resendActivation(@Valid @RequestBody ResendActivationDtoIn req);

    @Operation(summary = "Request a password reset email")
    @PostMapping("/password-reset/request")
    ResponseEntity<Void> requestReset(@Valid @RequestBody PasswordResetRequestDtoIn req);

    @Operation(summary = "Confirm a password reset using a token")
    @PostMapping("/password-reset/confirm")
    ResponseEntity<Void> confirmReset(@Valid @RequestBody PasswordResetConfirmDtoIn req);
}
