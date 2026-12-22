package com.nexaplatform.dropshipping.infrastructure.security.sesion;

import com.nexaplatform.dropshipping.application.service.SesionWebService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Las dos cookies de la sesión web.
 *
 * <ul>
 *   <li>{@link #SESION}: el identificador. {@code HttpOnly}, así que ningún script la lee.</li>
 *   <li>{@link #CSRF}: el testigo contra peticiones de otros sitios. La web SÍ la lee, para devolverla en
 *       {@link #CABECERA_CSRF}; de paso le dice que hay sesión. Se deriva del identificador con HMAC, de modo que solo
 *       vale para esa sesión y no revela nada de ella.</li>
 * </ul>
 *
 * <p>El prefijo {@code __Host-} hace que el navegador exija {@code Secure}, {@code Path=/} y ningún {@code Domain}:
 * un subdominio no puede plantar una de estas. En {@code http://localhost} los navegadores las aceptan igual.
 */
public final class CookiesDeSesionWeb {

    public static final String SESION = "__Host-nx_sesion";
    public static final String CSRF = "__Host-nx_csrf";
    public static final String CABECERA_CSRF = "X-XSRF-TOKEN";

    private CookiesDeSesionWeb() {
    }

    public static void pon(HttpServletResponse res, String id) {
        escribe(res, SESION, id, true, SesionWebService.TOTAL);
        escribe(res, CSRF, csrfDe(id), false, SesionWebService.TOTAL);
    }

    public static void quita(HttpServletResponse res) {
        escribe(res, SESION, "", true, Duration.ZERO);
        escribe(res, CSRF, "", false, Duration.ZERO);
    }

    /** El identificador que trae la petición, o {@code null}. */
    public static String lee(HttpServletRequest req) {
        if (req.getCookies() == null) {
            return null;
        }
        for (Cookie c : req.getCookies()) {
            if (SESION.equals(c.getName())) {
                return c.getValue();
            }
        }
        return null;
    }

    static String csrfDe(String id) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(id.getBytes(StandardCharsets.US_ASCII), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal("nx036:csrf".getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void escribe(HttpServletResponse res, String nombre, String valor, boolean httpOnly, Duration vida) {
        res.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(nombre, valor).httpOnly(httpOnly).secure(true)
                .sameSite("Strict").path("/").maxAge(vida).build().toString());
    }
}
