package com.nx036.dropshipping.api.exception;

import com.nx036.dropshipping.common.api.dto.ApiResponseDtoOut;
import com.nx036.dropshipping.common.api.exception.ArgumentException;
import com.nx036.dropshipping.common.api.exception.BaseException;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.DomainException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.api.exception.ErrorMessages;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.api.exception.RateLimitExceededException;
import com.nx036.dropshipping.common.api.exception.SessionRequiredException;
import com.nx036.dropshipping.common.domain.enums.ValidationMessage;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.identity.api.exception.AccountNotActivatedException;
import com.nx036.dropshipping.identity.api.exception.GoogleSignInRejectedException;
import com.nx036.dropshipping.identity.api.exception.TwoFactorInvalidException;
import com.nx036.dropshipping.identity.api.exception.TwoFactorRequiredException;
import com.nx036.dropshipping.storefront.api.exception.ReviewImageException;
import com.nx036.dropshipping.storefront.api.exception.ReviewRateLimitedException;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Global exception handler. Mirrors the core's contract: each exception type
 * maps to an HTTP status and a uniform {@link ApiResponseDtoOut} body carrying
 * {@code code}, {@code message}, {@code details} and {@code timestamp}.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static ApiResponseDtoOut<?> body(BaseException ex) {
        return response(ex.getCode(), ex.localizedText(LocaleHolder.get()), ex.getDetail());
    }

    /** Los fallos que no lanza nuestro código (los de Spring, la base de datos…): su código publicado y sus datos. */
    private static ApiResponseDtoOut<?> body(ErrorCode code, List<String> details, Object... params) {
        return response(code.name(), code.of(LocaleHolder.get(), params), details);
    }

    private static ApiResponseDtoOut<?> response(String code, String message, List<String> details) {
        return ApiResponseDtoOut.builder().code(code).message(message).details(details)
                .timestamp(ZonedDateTime.now(ZoneOffset.UTC)).build();
    }

    // ---------------- Domain hierarchy ----------------

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleNotFound(NotFoundException ex) {
        log.warn("Entity not found: {} - Code: {}", ex.getMessage(), ex.getCode());
        return new ResponseEntity<>(body(ex), HttpStatus.NOT_FOUND);
    }

    @ExceptionHandler(ArgumentException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleArgument(ArgumentException ex) {
        log.warn("Argument exception: {} - Code: {}", ex.getMessage(), ex.getCode());
        return new ResponseEntity<>(body(ex), HttpStatus.BAD_REQUEST);
    }

    /** Covers {@link DomainException} and its subclass {@link ConflictException}. */
    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleDomain(DomainException ex) {
        log.warn("Domain exception: {} - Code: {}", ex.getMessage(), ex.getCode());
        return new ResponseEntity<>(body(ex), HttpStatus.CONFLICT);
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleBusiness(BusinessException ex) {
        log.warn("Business exception: {} - Code: {}", ex.getMessage(), ex.getCode());
        return new ResponseEntity<>(body(ex), HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleRateLimit(RateLimitExceededException ex) {
        log.warn("Rate limit exceeded: {} - Code: {}", ex.getMessage(), ex.getCode());
        return new ResponseEntity<>(body(ex), HttpStatus.TOO_MANY_REQUESTS);
    }

    /** Límite de publicación de reseñas: 429 humanizado con {@code Retry-After}. */
    @ExceptionHandler(ReviewRateLimitedException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleReviewRateLimited(ReviewRateLimitedException ex) {
        log.warn("Review rate limit: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(ex.getRetryAfterSeconds()))
                .body(response(ex.getCode(), ex.localizedText(LocaleHolder.get()), List.of()));
    }

    /** Fotos de reseña rechazadas: el estado (422, 413 o 503) lo lleva la propia excepción. */
    @ExceptionHandler(ReviewImageException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleReviewImage(ReviewImageException ex) {
        log.warn("Review image rejected: {} - Code: {}", ex.getMessage(), ex.getCode());
        return new ResponseEntity<>(body(ex), ex.getStatus());
    }

    /**
     * Spring corta la petición multipart al pasar de 5 MB por fichero o de 10 MB en total, ANTES de llegar al
     * controlador. Sin este manejador salía un 500 genérico. Hoy el único endpoint multipart son las reseñas.
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleUploadTooLarge(MaxUploadSizeExceededException ex) {
        log.warn("Subida por encima del límite multipart: {}", ex.getMessage());
        return new ResponseEntity<>(body(ErrorCode.REVIEW_IMAGE_TOO_LARGE, List.of()), HttpStatus.PAYLOAD_TOO_LARGE);
    }

    /** Multipart mal formado o parte obligatoria ausente (p. ej. falta la parte {@code review}): 400, no 500. */
    @ExceptionHandler({MultipartException.class, MissingServletRequestPartException.class})
    public ResponseEntity<ApiResponseDtoOut<?>> handleMultipart(Exception ex) {
        log.warn("Petición multipart inválida: {}", ex.getMessage());
        return new ResponseEntity<>(body(ErrorCode.VE007, List.of(String.valueOf(ex.getMessage()))),
                HttpStatus.BAD_REQUEST);
    }

    /** Catch-all for any other {@link BaseException} → 500. */
    @ExceptionHandler(BaseException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleBase(BaseException ex) {
        log.error("Base exception: {} - Code: {}", ex.getMessage(), ex.getCode(), ex);
        return new ResponseEntity<>(body(ex), HttpStatus.INTERNAL_SERVER_ERROR);
    }

    // ---------------- Framework / validation ----------------

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
        // DROP-682: el mensaje indica el/los campo(s) que fallan, no un genérico "Validation error".
        List<String> details = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + validationText(fe.getDefaultMessage())).toList();
        // Una restricción cuyo mensaje es un código de ErrorCode responde con él, ya traducido.
        ErrorCode code = ex.getBindingResult().getFieldErrors().stream().map(FieldError::getDefaultMessage)
                .map(ErrorCode::find).flatMap(Optional::stream).findFirst().orElse(ErrorCode.VE001);
        if (details.isEmpty()) {
            return new ResponseEntity<>(response(code.name(), ErrorCode.BR001.of(LocaleHolder.get()), details),
                    HttpStatus.BAD_REQUEST);
        }
        return new ResponseEntity<>(body(code, details, String.join("; ", details)), HttpStatus.BAD_REQUEST);
    }

    /** El mensaje de una restricción nuestra es el nombre de un {@link ValidationMessage}; los de Jakarta ya vienen traducidos. */
    private static String validationText(String message) {
        return Stream.of(ValidationMessage.values()).filter(v -> v.name().equals(message)).findFirst()
                .map(v -> v.of(LocaleHolder.get())).orElse(message);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleConstraintViolation(ConstraintViolationException ex) {
        List<String> details = ex.getConstraintViolations().stream().map(v -> validationText(v.getMessage())).toList();
        return new ResponseEntity<>(body(ErrorCode.VE001, details, String.join("; ", details)), HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleMissingParam(MissingServletRequestParameterException ex) {
        return new ResponseEntity<>(body(ErrorCode.VE002, List.of(ex.getMessage()), ex.getParameterName()),
                HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return new ResponseEntity<>(body(ErrorCode.VE003, List.of(ex.getMessage()), ex.getName()),
                HttpStatus.BAD_REQUEST);
    }

    // Cabecera requerida ausente (p. ej. el webhook inbound sin X-NX-Signature): 400, no un 500 genérico.
    @ExceptionHandler(org.springframework.web.bind.MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleMissingHeader(
            org.springframework.web.bind.MissingRequestHeaderException ex) {
        return new ResponseEntity<>(body(ErrorCode.VE001, List.of(ex.getHeaderName()), ex.getHeaderName()),
                HttpStatus.BAD_REQUEST);
    }

    // Content-Type no soportado (p. ej. text/plain en un endpoint JSON): 415, no un 500 genérico.
    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleMediaType(
            org.springframework.web.HttpMediaTypeNotSupportedException ex) {
        return new ResponseEntity<>(body(ErrorCode.VE006, List.of(ex.getMessage())), HttpStatus.UNSUPPORTED_MEDIA_TYPE);
    }

    // Se pide un formato que la ruta no da (JSON en una página de baja). Sin cuerpo: tampoco se podría escribir en él.
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<Void> handleNotAcceptable(HttpMediaTypeNotAcceptableException ex) {
        return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleNotReadable(HttpMessageNotReadableException ex) {
        // El cliente solo recibe "JSON inválido" (no se le filtra el detalle interno), pero sin dejar
        // rastro en el log un cuerpo que Jackson no sabe leer es indiagnosticable desde fuera.
        log.warn("::> [API] Cuerpo de petición ilegible: {}", ex.getMostSpecificCause().getMessage());
        return new ResponseEntity<>(body(ErrorCode.VE004, List.of()), HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleDataIntegrity(DataIntegrityViolationException ex) {
        // Nunca exponer el SQL crudo: se traduce a un mensaje claro y accionable para el usuario.
        String human = ErrorMessages.humanize(ex);
        log.warn("Data integrity violation ({}): {}", human, ex.getMostSpecificCause().getMessage());
        return new ResponseEntity<>(response("DB001", human, List.of(human)), HttpStatus.CONFLICT);
    }

    @ExceptionHandler({AccessDeniedException.class, AuthorizationDeniedException.class})
    public ResponseEntity<ApiResponseDtoOut<?>> handleForbidden(RuntimeException ex) {
        return new ResponseEntity<>(body(ErrorCode.SE001, List.of(ex.getMessage())), HttpStatus.FORBIDDEN);
    }

    /**
     * 2FA: la contraseña era correcta pero falta el segundo factor. Se distingue del 401 genérico con un
     * código propio para que el front sepa que debe pedir el OTP. No abre oráculo de enumeración: solo se
     * llega aquí tras validar la contraseña.
     */
    @ExceptionHandler(TwoFactorRequiredException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleTwoFactorRequired(TwoFactorRequiredException ex) {
        return new ResponseEntity<>(body(ErrorCode.MFA_REQUIRED, List.of(ex.getMessage())), HttpStatus.UNAUTHORIZED);
    }

    /** 2FA: contraseña correcta pero el código TOTP / de recuperación es inválido. */
    @ExceptionHandler(TwoFactorInvalidException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleTwoFactorInvalid(TwoFactorInvalidException ex) {
        return new ResponseEntity<>(body(ErrorCode.MFA_INVALID, List.of(ex.getMessage())), HttpStatus.UNAUTHORIZED);
    }

    /**
     * Acceso con Google desde la app: aquí el motivo SÍ se dice (segundo factor, cuenta por vincular…),
     * porque solo se llega con un token que Google firmó para esa persona. Ver
     * {@link GoogleSignInRejectedException}.
     */
    /** Contraseña buena, cuenta sin activar: 403 con su código para que la web y la app pidan el de 6 cifras. */
    @ExceptionHandler(AccountNotActivatedException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleAccountNotActivated(AccountNotActivatedException ex) {
        return new ResponseEntity<>(body(ErrorCode.ACCOUNT_NOT_ACTIVATED, List.of()), HttpStatus.FORBIDDEN);
    }

    @ExceptionHandler(GoogleSignInRejectedException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleGoogleSignInRejected(GoogleSignInRejectedException ex) {
        ErrorCode code = ex.getCodigo();
        // Se registra (sin el token): un fallo de configuración en Google o un ataque solo se ven aquí, porque la
        // app enseña el aviso al usuario y nadie más se entera.
        log.info("::> [GOOGLE] Acceso con Google desde la app rechazado: {}", code);
        return new ResponseEntity<>(body(code, List.of()), HttpStatus.UNAUTHORIZED);
    }

    /** Un invitado ha pedido más allá de la primera página del catálogo. */
    @ExceptionHandler(SessionRequiredException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleSessionRequired(SessionRequiredException ex) {
        return new ResponseEntity<>(body(ex), HttpStatus.UNAUTHORIZED);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleUnauthorized(AuthenticationException ex) {
        // Respuesta UNIFORME: nunca se expone el motivo real (credenciales malas, cuenta no
        // activada, bloqueada, usuario inexistente, token caído…) para no permitir enumeración
        // de cuentas ni dar pistas a un atacante. El detalle se queda en logs, no en la respuesta.
        log.debug("Authentication failed: {}", ex.getMessage());
        return new ResponseEntity<>(body(ErrorCode.SE002, List.of("Invalid credentials")), HttpStatus.UNAUTHORIZED);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleNoRoute(NoResourceFoundException ex) {
        return new ResponseEntity<>(body(ErrorCode.ENF002, List.of(), ex.getResourcePath()), HttpStatus.NOT_FOUND);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex) {
        return new ResponseEntity<>(body(ErrorCode.ME001, List.of(), ex.getMethod()), HttpStatus.METHOD_NOT_ALLOWED);
    }

    /**
     * Parámetros que la aplicación rechaza por inválidos (p.ej. {@code size=-1} o {@code page=-1}, que
     * hacen fallar a {@code PageRequest}). Es culpa de la PETICIÓN, no del servidor: devolverlos como 500
     * ensuciaba los logs de errores reales y daba a cualquiera una forma trivial de provocar fallos.
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("::> [API] Parámetro inválido: {}", ex.getMessage());
        return new ResponseEntity<>(body(ErrorCode.VE005, List.of(ex.getMessage() == null ? "" : ex.getMessage())),
                HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponseDtoOut<?>> handleGlobal(Exception ex) {
        log.error("Unhandled exception: {}", ex.getMessage(), ex);
        return new ResponseEntity<>(body(ErrorCode.IS001, List.of()), HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
