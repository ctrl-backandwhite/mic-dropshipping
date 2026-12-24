package com.nx036.dropshipping.common.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * El país por IP que pone el CDN, y CUÁNDO puede creerse.
 *
 * <p>Existe porque esas cabeceras no son de fiar por sí solas. El servidor de origen responde 200 si se le
 * llama directamente con {@code --resolve} y el {@code Host} correcto, saltándose Cloudflare por completo
 * —comprobado el 27-ago-2026 y de nuevo el 4-sep—, así que {@code CF-IPCountry} es una cabecera como
 * cualquier otra: quien alcanza el origen se declara del país que le convenga.
 *
 * <p>Y no es cosmético. El país decide el margen y los costes de aduana, y en el alta social decide el país
 * que queda GRABADO en la ficha, que es justo la fuente en la que más se confía después.
 *
 * <p><b>Por qué un secreto y no la IP</b>: Traefik ya ha traducido a la IP real del comprador antes de que
 * la petición llegue aquí, así que una lista blanca con los rangos de Cloudflare responde 403 a todo el
 * mundo (probado). Los pull certificados con mTLS también se descartaron: Cloudflare devolvía 520. Lo que
 * sí funciona es que el CDN inyecte una cabecera con un secreto compartido y el origen la exija.
 *
 * <p>Sin secreto configurado se mantiene el comportamiento de siempre: en local y en cualquier despliegue
 * sin CDN delante no hay nada que demostrar, y exigirlo dejaría la geolocalización muerta en desarrollo.
 */
@Slf4j
@Component
public class GeolocalizacionDelCdn {

    /** Cabecera con la que el CDN demuestra que la petición ha pasado por él. */
    public static final String HEADER_CDN = "X-Nexadrop-Edge";

    /** Cabeceras de país por IP que inyectan los CDN/proxys. Las pone la infraestructura, no el cliente. */
    private static final String[] GEO_HEADERS = {"CF-IPCountry", "X-Vercel-IP-Country", "X-Geo-Country",
            "X-Country-Code"};

    private static final long INTERVALO_DE_AVISO = Duration.ofMinutes(10).toMillis();

    private final AtomicLong ultimoAvisoSinPrueba = new AtomicLong();
    private final AtomicLong ultimoAvisoSinSecreto = new AtomicLong();

    @Value("${nexadrop.security.cdn-shared-secret:}")
    private String secreto;

    /**
     * El país ISO-2 según el CDN, o {@code null} si no viene, si es desconocido o si la petición NO
     * demuestra haber pasado por el CDN.
     */
    public String paisDeConfianza(HttpServletRequest req) {
        if (!vieneDelCdn(req)) {
            return null;
        }
        for (String h : GEO_HEADERS) {
            String v = req.getHeader(h);
            // Algunos CDN mandan "XX" o "T1" (Tor) cuando no saben el país: se ignoran.
            if (v != null && v.length() == 2 && !"XX".equalsIgnoreCase(v) && !"T1".equalsIgnoreCase(v)) {
                return v;
            }
        }
        return null;
    }

    /**
     * ¿Ha pasado esta petición por el CDN?
     *
     * <p>La comparación es en tiempo constante: un {@code equals} corriente delata por su duración cuántos
     * caracteres del prefijo se han acertado, y aquí el atacante puede reintentar cuanto quiera.
     */
    public boolean vieneDelCdn(HttpServletRequest req) {
        if (secreto == null || secreto.isBlank()) {
            return true;
        }
        String presentado = req.getHeader(HEADER_CDN);
        if (presentado == null) {
            return false;
        }
        return MessageDigest.isEqual(presentado.getBytes(StandardCharsets.UTF_8),
                secreto.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Llega {@code CF-Connecting-IP} sin la prueba del CDN: o alguien llama al origen por detrás, o la regla de
     * Cloudflare no está poniendo el secreto, y entonces los límites por IP se cuentan sobre la IP del proxy y
     * muchos compradores pueden compartir cupo. Las dos cosas hay que verlas en el registro.
     */
    void avisaDePeticionSinPrueba() {
        if (toca(ultimoAvisoSinPrueba)) {
            log.warn(
                    "::> [CDN] CF-Connecting-IP sin la cabecera {} válida: se cuenta por la IP del proxy de "
                            + "confianza. Si le pasa a todo el tráfico, la regla del CDN no está poniendo el secreto.",
                    HEADER_CDN);
        }
    }

    /** Sin secreto se cree la cabecera: vale en local, pero en un entorno publicado los límites se esquivan. */
    void avisaSiNoHaySecreto() {
        if ((secreto == null || secreto.isBlank()) && toca(ultimoAvisoSinSecreto)) {
            log.warn("::> [CDN] nexadrop.security.cdn-shared-secret vacío: CF-Connecting-IP se cree sin prueba. "
                    + "En PRE y PRO tiene que estar definido (CDN_SHARED_SECRET).");
        }
    }

    /** Un aviso cada diez minutos: la condición la provoca quien llama y no puede inundar el registro. */
    private static boolean toca(AtomicLong ultimo) {
        long ahora = System.currentTimeMillis();
        long antes = ultimo.get();
        return ahora - antes >= INTERVALO_DE_AVISO && ultimo.compareAndSet(antes, ahora);
    }
}
