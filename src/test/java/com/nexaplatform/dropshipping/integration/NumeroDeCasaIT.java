package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.UUID;

/**
 * El numero de casa y el email son campos propios de la direccion guardada: se guardan y se devuelven, son
 * opcionales, el numero no pasa de 50 caracteres y, sin email, se rellena con el de la cuenta.
 */
class NumeroDeCasaIT extends BaseIntegration {

    private static final String DIRECCIONES = "/api/me/addresses";
    private static final String CUENTA = "casa@nx036.local";

    private String token;

    @BeforeEach
    void prepararUsuario() {
        UUID userId = UUID.randomUUID();
        token = jwt.userToken(userId, CUENTA, "USER");
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', now(), now())", userId, CUENTA);
    }

    @Test
    @DisplayName("la direccion guarda y devuelve el numero de casa y el email indicado")
    void guardaYDevuelveNumeroYEmail() {
        crear("\"houseNumber\":\"221B\",\"email\":\"otro@nx036.local\"").expectStatus().isCreated().expectBody()
                .jsonPath("$.houseNumber").isEqualTo("221B").jsonPath("$.email").isEqualTo("otro@nx036.local");
    }

    @Test
    @DisplayName("sin numero de casa se guarda igual, y sin email se rellena con el de la cuenta")
    void sonOpcionalesYElEmailPorDefectoEsElDeLaCuenta() {
        crear("\"line2\":\"\"").expectStatus().isCreated().expectBody().jsonPath("$.houseNumber").isEmpty()
                .jsonPath("$.email").isEqualTo(CUENTA);
    }

    @Test
    @DisplayName("un numero de casa de mas de 50 caracteres se rechaza")
    void masDeCincuentaSeRechaza() {
        crear("\"houseNumber\":\"" + "9".repeat(51) + "\"").expectStatus().isBadRequest();
    }

    @Test
    @DisplayName("un email mal formado se rechaza")
    void emailMalFormadoSeRechaza() {
        crear("\"email\":\"no-es-un-email\"").expectStatus().isBadRequest();
    }

    private WebTestClient.ResponseSpec crear(String extra) {
        String cuerpo = """
                {"fullName":"Comprador de prueba","phone":"+34600000000","line1":"Gran Via",
                 "city":"Madrid","postalCode":"28001","country":"ES","isDefault":false,%s}
                """.formatted(extra);
        return client.post().uri(DIRECCIONES).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(cuerpo).exchange();
    }
}
