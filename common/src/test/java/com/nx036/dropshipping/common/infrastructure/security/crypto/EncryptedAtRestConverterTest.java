package com.nx036.dropshipping.common.infrastructure.security.crypto;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.SecureRandom;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class EncryptedAtRestConverterTest {

    private static final String IBAN = "ES9121000418450200051332";
    private static final EncryptedAtRestConverter CONVERTER = new EncryptedAtRestConverter(service());

    private static TokenCryptoService service() {
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        TokenCryptoService svc = new TokenCryptoService(Base64.getEncoder().encodeToString(raw), true);
        ReflectionTestUtils.invokeMethod(svc, "init");
        return svc;
    }

    @Test
    void what_reaches_the_database_is_encrypted_and_does_not_contain_the_data() {
        String stored = CONVERTER.convertToDatabaseColumn(IBAN);

        assertThat(stored).startsWith("gcm:").doesNotContain(IBAN).doesNotContain("1332");
    }

    @Test
    void what_is_stored_reads_back_as_written() {
        assertThat(CONVERTER.convertToEntityAttribute(CONVERTER.convertToDatabaseColumn(IBAN))).isEqualTo(IBAN);
        assertThat(CONVERTER.convertToEntityAttribute(CONVERTER.convertToDatabaseColumn("Yuris Mendoza Ñúñez")))
                .isEqualTo("Yuris Mendoza Ñúñez");
    }

    /*-
     * Si el mismo IBAN diera siempre el mismo texto cifrado, quien viera la base sabría qué afiliados
     * cobran en la misma cuenta. Cada escritura lleva su propio IV.
     */
    @Test
    void the_same_iban_stored_twice_does_not_look_alike() {
        assertThat(CONVERTER.convertToDatabaseColumn(IBAN)).isNotEqualTo(CONVERTER.convertToDatabaseColumn(IBAN));
    }

    /*-
     * Un valor escrito antes de cifrar la columna tiene que seguir leyéndose: si no, el afiliado perdería
     * su método de cobro el día del despliegue.
     */
    @Test
    void an_old_plaintext_value_is_read_as_is() {
        assertThat(CONVERTER.convertToEntityAttribute(IBAN)).isEqualTo(IBAN);
    }

    @Test
    void null_and_empty_pass_through_unencrypted() {
        assertThat(CONVERTER.convertToDatabaseColumn(null)).isNull();
        assertThat(CONVERTER.convertToDatabaseColumn("")).isEmpty();
        assertThat(CONVERTER.convertToEntityAttribute(null)).isNull();
        assertThat(CONVERTER.convertToEntityAttribute("")).isEmpty();
    }
}
