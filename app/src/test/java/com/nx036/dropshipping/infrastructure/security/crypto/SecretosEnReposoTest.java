package com.nx036.dropshipping.infrastructure.security.crypto;

import com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SecretosEnReposoTest {

    private static final TokenCryptoService CIFRADO = new TokenCryptoService("", false);

    @BeforeAll
    static void clave() {
        ReflectionTestUtils.invokeMethod(CIFRADO, "init");
    }

    @Test
    @DisplayName("el secreto de entrada de una tienda se guarda cifrado y se lee en claro; lo demás no cambia")
    void secretoDeTienda() {
        MetadatosDeTiendaConverter conversor = new MetadatosDeTiendaConverter(CIFRADO);
        Map<String, Object> metadatos = new HashMap<>(Map.of("inboundSecret", "el-secreto", "moneda", "EUR"));

        String guardado = conversor.convertToDatabaseColumn(metadatos);

        assertThat(guardado).doesNotContain("el-secreto").contains("gcm:").contains("EUR");
        assertThat(conversor.convertToEntityAttribute(guardado)).isEqualTo(metadatos);
        assertThat(metadatos).containsEntry("inboundSecret", "el-secreto");
    }

    @Test
    @DisplayName("un secreto antiguo en claro se sigue leyendo")
    void secretoAntiguo() {
        assertThat(new MetadatosDeTiendaConverter(CIFRADO).convertToEntityAttribute("{\"inboundSecret\":\"antiguo\"}"))
                .containsEntry("inboundSecret", "antiguo");
    }

    @Test
    @DisplayName("sin metadatos, un mapa vacío al leer y nada al escribir")
    void vacio() {
        MetadatosDeTiendaConverter conversor = new MetadatosDeTiendaConverter(CIFRADO);

        assertThat(conversor.convertToDatabaseColumn(null)).isNull();
        assertThat(conversor.convertToEntityAttribute(null)).isEmpty();
    }
}
