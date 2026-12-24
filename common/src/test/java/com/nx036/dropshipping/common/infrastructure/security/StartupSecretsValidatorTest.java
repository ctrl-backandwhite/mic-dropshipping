package com.nx036.dropshipping.common.infrastructure.security;

import com.nx036.dropshipping.testsupport.SourceTree;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.FileSystemResource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * El validador aborta el arranque en pro/pre, así que un error suyo no se manifiesta como un fallo de
 * prueba sino como un entorno que no levanta. Estas pruebas cubren las dos formas de equivocarse: leer una
 * propiedad que no existe, y no distinguir un secreto inseguro de uno bueno.
 */
class StartupSecretsValidatorTest {

    /** Clave de juguete: el validador sólo mira que no esté vacía, no descifra nada con ella. */
    private static final String VALID_KEK = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";

    /**
     * La prueba que faltaba. {@code crypto.token-keks} no existía —la propiedad cuelga de {@code nexadrop:}—
     * así que el validador la leía vacía SIEMPRE y tumbaba el arranque en pre/pro por un secreto que estaba
     * bien configurado. Ninguna prueba de comportamiento lo habría visto: con {@code @Value} inyectado a mano
     * el nombre de la clave da igual. Hay que confrontarlo con el fichero de configuración real.
     */
    @Test
    @DisplayName("cada @Value del validador apunta a una clave que existe en application.yml")
    void theValidatorPropertiesExistInTheConfiguration() throws Exception {
        Properties configuration = loadApplicationYml();
        List<String> keys = keysReadBy(StartupSecretsValidator.class);

        assertThat(keys).isNotEmpty();
        assertThat(keys).allSatisfy(clave -> assertThat(configuration)
                .as("el validador lee '%s', que no está definida en application.yml", clave).containsKey(clave));
    }

    @Test
    @DisplayName("en dev no se exige nada: el arranque local sigue siendo cómodo")
    void isNotValidatedInDev() {
        StartupSecretsValidator validator = validator("dev", "", "", "", "");

        assertThatCode(validator::validate).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("en pre, con los cuatro secretos bien puestos, el arranque continúa")
    void startsInPreWithGoodSecrets() {
        StartupSecretsValidator validator = validator("pre", VALID_KEK, "hmac-propio-de-produccion",
                "nxpre9169321edbf4963d", "clave-de-almacenamiento-propia");

        assertThatCode(validator::validate).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("en pre, una KEK vacía aborta el arranque antes de servir tráfico")
    void abortsInPreWithoutKek() {
        StartupSecretsValidator validator = validator("pre", "", "hmac-propio", "acceso-propio", "secreta");

        assertThatThrownBy(validator::validate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("NX_TOKEN_KEKS");
    }

    @Test
    @DisplayName("en pro, el secreto de baja por defecto aborta el arranque")
    void abortsInProWithDefaultUnsubscribe() {
        StartupSecretsValidator validator = validator("pro", VALID_KEK, "dev-unsubscribe-secret-change-me",
                "acceso-propio", "secreta");

        assertThatThrownBy(validator::validate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EMAIL_UNSUBSCRIBE_SECRET");
    }

    /** El access key trivial es tan inseguro como uno vacío: es el que trae el fichero de ejemplo. */
    @Test
    @DisplayName("en pre, el access key de almacenamiento por defecto aborta el arranque")
    void abortsInPreWithDefaultAccessKey() {
        StartupSecretsValidator validator = validator("pre", VALID_KEK, "hmac-propio", "nexadrop", "secreta");

        assertThatThrownBy(validator::validate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("STORAGE_ACCESS_KEY");
    }

    /**
     * Sin clave de CAPTCHA cada réplica se firma la suya: el reto se emite en un pod y se rechaza en otro.
     *
     * <p>Con dos o más réplicas —producción autoescala— eso deja el registro, el contacto, el
     * restablecimiento y el boletín fallando para una parte de la gente, con un {@code CAPTCHA_FAILED} que
     * no explica nada. El comentario del código contempló el reinicio, no la existencia de N procesos a la
     * vez. Y con la clave puesta pero compartida, la prueba de trabajo vale una vez POR RÉPLICA.
     */
    @Test
    @DisplayName("en pro, la clave del captcha vacía aborta el arranque")
    void abortsInProWithoutCaptchaKey() {
        StartupSecretsValidator validator = validator("pro", VALID_KEK, "hmac-propio", "acceso-propio", "secreta");
        ReflectionTestUtils.setField(validator, "captchaHmacKey", "");

        assertThatThrownBy(validator::validate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CAPTCHA_HMAC_KEY");
    }

    /**
     * Sin secreto de borde, la geolocalización se cree cualquier cabecera.
     *
     * <p>{@code CdnGeolocation} exige {@code X-Nexadrop-Edge} para creerse {@code CF-IPCountry}…
     * salvo que el secreto esté en blanco, en cuyo caso vuelve a confiar en todo. Y el origen se alcanza
     * sin pasar por el CDN. Quien lo haga elige su país: margen, IVA y arancel de otro destino, con el
     * pedido enviándose igualmente a la dirección real. El {@code application.yml} ya dice que en pre y
     * producción «TIENE que estar puesto»; esto es lo que lo hace cierto.
     */
    @Test
    @DisplayName("en pre, el secreto compartido con el CDN vacío aborta el arranque")
    void abortsInPreWithoutCdnSecret() {
        StartupSecretsValidator validator = validator("pre", VALID_KEK, "hmac-propio", "acceso-propio", "secreta");
        ReflectionTestUtils.setField(validator, "cdnSharedSecret", "");

        assertThatThrownBy(validator::validate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CDN_SHARED_SECRET");
    }

    private static StartupSecretsValidator validator(String profile, String kek, String unsubscribe, String accessKey,
            String secretKey) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        StartupSecretsValidator validator = new StartupSecretsValidator(environment);
        ReflectionTestUtils.setField(validator, "tokenKeks", kek);
        ReflectionTestUtils.setField(validator, "unsubscribeSecret", unsubscribe);
        ReflectionTestUtils.setField(validator, "storageAccessKey", accessKey);
        ReflectionTestUtils.setField(validator, "storageSecretKey", secretKey);
        ReflectionTestUtils.setField(validator, "captchaHmacKey", "hmac-captcha-propio");
        ReflectionTestUtils.setField(validator, "cdnSharedSecret", "secreto-de-borde-propio");
        return validator;
    }

    private static Properties loadApplicationYml() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource(SourceTree.configuration("application.yml")));
        yaml.afterPropertiesSet();
        Properties properties = yaml.getObject();
        assertThat(properties).as("no se pudo leer application.yml").isNotNull();
        return properties;
    }

    /** Las claves de los {@code @Value} de la clase, ya sin el {@code ${...}} ni el valor por defecto. */
    private static List<String> keysReadBy(Class<?> kind) {
        List<String> keys = new ArrayList<>();
        for (Field campo : kind.getDeclaredFields()) {
            Value annotation = campo.getAnnotation(Value.class);
            if (annotation == null) {
                continue;
            }
            keys.add(claveDe(annotation.value()));
        }
        return keys;
    }

    private static String claveDe(String expression) {
        String interior = expression.substring(2, expression.length() - 1);
        int separator = interior.indexOf(':');
        return separator >= 0 ? interior.substring(0, separator) : interior;
    }
}
