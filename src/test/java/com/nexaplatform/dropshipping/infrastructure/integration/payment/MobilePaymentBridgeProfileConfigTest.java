package com.nexaplatform.dropshipping.infrastructure.integration.payment;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El puente de retorno de los pagos de la app tiene que apuntar al API público de CADA entorno.
 *
 * <p>El default de {@code application.yml} es {@code http://10.0.2.2:18082} —la ruta del emulador al
 * backend local—, correcto solo en local. Si un perfil DESPLEGADO no lo sobreescribe, Stripe devuelve
 * el cobro hecho desde el móvil a esa dirección: el teléfono no sabe abrirla, el cobro queda hecho y la
 * app no se entera (la recarga se queda en {@code REQUIRES_ACTION} y el saldo no se acredita). Pasó en
 * preproducción al apuntar la app a PRE. Esta prueba fija que pre/pro/des traen su propio dominio y
 * nunca el local.
 */
class MobilePaymentBridgeProfileConfigTest {

    private static final String CLAVE = "nexadrop.mobile.payment-bridge-base-url";

    private String valorEn(String fichero) throws IOException {
        List<PropertySource<?>> fuentes = new YamlPropertySourceLoader().load(fichero, new ClassPathResource(fichero));
        for (PropertySource<?> fuente : fuentes) {
            Object valor = fuente.getProperty(CLAVE);
            if (valor != null) {
                return valor.toString();
            }
        }
        return null;
    }

    @Test
    @DisplayName("pre apunta el puente de pago al API de preproduccion, no al local")
    void pre() throws IOException {
        assertThat(valorEn("application-pre.yml"))
                .isEqualTo("${MOBILE_PAYMENT_BRIDGE_BASE_URL:https://api-pre.nx036.com}").doesNotContain("10.0.2.2");
    }

    @Test
    @DisplayName("pro apunta el puente de pago al API de produccion, no al local")
    void pro() throws IOException {
        assertThat(valorEn("application-pro.yml")).isEqualTo("${MOBILE_PAYMENT_BRIDGE_BASE_URL:https://api.nx036.com}")
                .doesNotContain("10.0.2.2");
    }

    @Test
    @DisplayName("des apunta el puente de pago al API de desarrollo, no al local")
    void des() throws IOException {
        assertThat(valorEn("application-des.yml"))
                .isEqualTo("${MOBILE_PAYMENT_BRIDGE_BASE_URL:https://api-dev.nx036.com}").doesNotContain("10.0.2.2");
    }
}
