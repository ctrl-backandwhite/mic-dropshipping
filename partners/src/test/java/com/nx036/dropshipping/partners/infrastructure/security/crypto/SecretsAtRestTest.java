package com.nx036.dropshipping.partners.infrastructure.security.crypto;

import com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SecretsAtRestTest {

    private static final TokenCryptoService ENCRYPTION = new TokenCryptoService("", false);

    @BeforeAll
    static void clave() {
        ReflectionTestUtils.invokeMethod(ENCRYPTION, "init");
    }

    @Test
    @DisplayName("el secreto de entrada de una tienda se guarda cifrado y se lee en claro; lo demás no cambia")
    void shopSecret() {
        ShopMetadataConverter converter = new ShopMetadataConverter(ENCRYPTION);
        Map<String, Object> metadata = new HashMap<>(Map.of("inboundSecret", "el-secreto", "moneda", "EUR"));

        String stored = converter.convertToDatabaseColumn(metadata);

        assertThat(stored).doesNotContain("el-secreto").contains("gcm:").contains("EUR");
        assertThat(converter.convertToEntityAttribute(stored)).isEqualTo(metadata);
        assertThat(metadata).containsEntry("inboundSecret", "el-secreto");
    }

    @Test
    @DisplayName("un secreto antiguo en claro se sigue leyendo")
    void oldSecret() {
        assertThat(new ShopMetadataConverter(ENCRYPTION).convertToEntityAttribute("{\"inboundSecret\":\"antiguo\"}"))
                .containsEntry("inboundSecret", "antiguo");
    }

    @Test
    @DisplayName("sin metadatos, un mapa vacío al leer y nada al escribir")
    void empty() {
        ShopMetadataConverter converter = new ShopMetadataConverter(ENCRYPTION);

        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToEntityAttribute(null)).isEmpty();
    }
}
