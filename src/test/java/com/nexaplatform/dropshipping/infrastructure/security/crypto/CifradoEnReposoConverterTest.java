package com.nexaplatform.dropshipping.infrastructure.security.crypto;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.SecureRandom;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class CifradoEnReposoConverterTest {

    private static final String IBAN = "ES9121000418450200051332";
    private static final CifradoEnReposoConverter CONVERTER = new CifradoEnReposoConverter(servicio());

    private static TokenCryptoService servicio() {
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        TokenCryptoService svc = new TokenCryptoService(Base64.getEncoder().encodeToString(raw), true);
        ReflectionTestUtils.invokeMethod(svc, "init");
        return svc;
    }

    @Test
    void lo_que_llega_a_la_base_va_cifrado_y_no_contiene_el_dato() {
        String guardado = CONVERTER.convertToDatabaseColumn(IBAN);

        assertThat(guardado).startsWith("gcm:").doesNotContain(IBAN).doesNotContain("1332");
    }

    @Test
    void lo_guardado_se_lee_igual_que_se_escribio() {
        assertThat(CONVERTER.convertToEntityAttribute(CONVERTER.convertToDatabaseColumn(IBAN))).isEqualTo(IBAN);
        assertThat(CONVERTER.convertToEntityAttribute(CONVERTER.convertToDatabaseColumn("Yuris Mendoza Ñúñez")))
                .isEqualTo("Yuris Mendoza Ñúñez");
    }

    /*-
     * Si el mismo IBAN diera siempre el mismo texto cifrado, quien viera la base sabría qué afiliados
     * cobran en la misma cuenta. Cada escritura lleva su propio IV.
     */
    @Test
    void el_mismo_iban_guardado_dos_veces_no_se_parece() {
        assertThat(CONVERTER.convertToDatabaseColumn(IBAN)).isNotEqualTo(CONVERTER.convertToDatabaseColumn(IBAN));
    }

    /*-
     * Un valor escrito antes de cifrar la columna tiene que seguir leyéndose: si no, el afiliado perdería
     * su método de cobro el día del despliegue.
     */
    @Test
    void un_valor_antiguo_en_claro_se_lee_tal_cual() {
        assertThat(CONVERTER.convertToEntityAttribute(IBAN)).isEqualTo(IBAN);
    }

    @Test
    void nulo_y_vacio_pasan_sin_cifrar() {
        assertThat(CONVERTER.convertToDatabaseColumn(null)).isNull();
        assertThat(CONVERTER.convertToDatabaseColumn("")).isEmpty();
        assertThat(CONVERTER.convertToEntityAttribute(null)).isNull();
        assertThat(CONVERTER.convertToEntityAttribute("")).isEmpty();
    }
}
