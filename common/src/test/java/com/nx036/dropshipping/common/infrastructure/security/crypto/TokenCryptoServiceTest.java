package com.nx036.dropshipping.common.infrastructure.security.crypto;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class TokenCryptoServiceTest {

    private static String kek() {
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        return Base64.getEncoder().encodeToString(raw);
    }

    /** Builds a service with the given comma-separated KEK list and runs @PostConstruct. */
    private static TokenCryptoService service(String keks) {
        TokenCryptoService svc = new TokenCryptoService(keks, false);
        ReflectionTestUtils.invokeMethod(svc, "init");
        return svc;
    }

    @Test
    void encryptThenDecrypt_roundTrips() {
        TokenCryptoService svc = service(kek());
        String plaintext = "shpat_abc123-token";

        String encrypted = svc.encrypt(plaintext);

        assertThat(svc.decrypt(encrypted)).isEqualTo(plaintext);
    }

    @Test
    void encrypt_producesModernGcmPrefixDistinctFromPlaintext() {
        TokenCryptoService svc = service(kek());
        String plaintext = "super-secret";

        String encrypted = svc.encrypt(plaintext);

        assertThat(encrypted).startsWith("gcm:").doesNotContain(plaintext);
        assertThat(svc.isModern(encrypted)).isTrue();
    }

    @Test
    void encrypt_usesFreshIvEachTimeSoCiphertextDiffers() {
        TokenCryptoService svc = service(kek());
        String plaintext = "same-input";

        String a = svc.encrypt(plaintext);
        String b = svc.encrypt(plaintext);

        assertThat(a).isNotEqualTo(b);
        assertThat(svc.decrypt(a)).isEqualTo(plaintext);
        assertThat(svc.decrypt(b)).isEqualTo(plaintext);
    }

    @Test
    void decrypt_usesOlderKekAfterRotation() {
        String oldKek = kek();
        String newKek = kek();

        // Encrypted while oldKek was the only/active key.
        TokenCryptoService before = service(oldKek);
        String encrypted = before.encrypt("rotated-token");

        // Old key still first (not rotated yet): its records keep decrypting.
        TokenCryptoService after = service(oldKek + "," + newKek);

        assertThat(after.decrypt(encrypted)).isEqualTo("rotated-token");
    }

    /*-
     * Rotar la clave maestra es poner la NUEVA delante (la que cifra) y dejar la vieja detrás (solo
     * descifra). Todo registro lleva keyId 0 —la posición de la activa al cifrar—, así que tras la
     * rotación su 0 apunta a la clave nueva. Sin probar las demás, ningún secreto guardado antes de
     * rotar se podía leer: claves de firma JWK, secretos 2FA, tokens de tiendas e IBAN de afiliados.
     */
    @Test
    void after_rotating_with_the_new_key_first_old_ciphertext_is_still_read() {
        String oldOne = kek();
        String newOne = kek();
        String encryptedBefore = service(oldOne).encrypt("ES9121000418450200051332");

        TokenCryptoService rotated = service(newOne + "," + oldOne);

        assertThat(rotated.decrypt(encryptedBefore)).isEqualTo("ES9121000418450200051332");
        assertThat(service(newOne).decrypt(rotated.encrypt("nuevo"))).isEqualTo("nuevo");
    }

    @Test
    void with_no_key_that_opens_it_decryption_fails_and_returns_no_garbage() {
        String encrypted = service(kek()).encrypt("secreto");

        TokenCryptoService other = service(kek() + "," + kek());

        assertThatExceptionOfType(TokenCryptoService.CryptoException.class).isThrownBy(() -> other.decrypt(encrypted));
    }

    /*-
     * En PRE y PRO la clave maestra es obligatoria. Con la efímera el servicio arrancaba y cifraba
     * normal, y en el siguiente reinicio todo lo guardado (IBAN, 2FA, claves de firma) quedaba ilegible.
     */
    @Test
    void with_the_key_required_and_not_configured_it_does_not_start() {
        TokenCryptoService svc = new TokenCryptoService("", true);

        assertThatIllegalStateException().isThrownBy(() -> ReflectionTestUtils.invokeMethod(svc, "init"))
                .withMessageContaining("NX_TOKEN_KEKS");
    }

    @Test
    void with_the_key_required_and_configured_it_starts_normally() {
        TokenCryptoService svc = new TokenCryptoService(kek(), true);
        ReflectionTestUtils.invokeMethod(svc, "init");

        assertThat(svc.decrypt(svc.encrypt("x"))).isEqualTo("x");
    }

    @Test
    void decrypt_legacyEncPlaceholderIsBase64Decoded() {
        TokenCryptoService svc = service(kek());
        String legacy = "enc:" + Base64.getEncoder().encodeToString("legacy-value".getBytes(StandardCharsets.UTF_8));

        assertThat(svc.decrypt(legacy)).isEqualTo("legacy-value");
        assertThat(svc.isModern(legacy)).isFalse();
    }

    @Test
    void decrypt_unrecognisedValueReturnedAsPlaintext() {
        TokenCryptoService svc = service(kek());

        assertThat(svc.decrypt("already-plain")).isEqualTo("already-plain");
    }

    @Test
    void encryptAndDecrypt_handleNullAndEmpty() {
        TokenCryptoService svc = service(kek());

        assertThat(svc.encrypt(null)).isNull();
        assertThat(svc.decrypt(null)).isNull();
        assertThat(svc.decrypt("")).isNull();
    }

    @Test
    void decrypt_corruptedCiphertextThrowsCryptoException() {
        TokenCryptoService svc = service(kek());
        String encrypted = svc.encrypt("tamper-me");
        // Flip a Base64 char in the body so the GCM auth tag check fails.
        String corrupted = "gcm:" + (encrypted.charAt(4) == 'A' ? "B" : "A") + encrypted.substring(5);

        assertThatExceptionOfType(TokenCryptoService.CryptoException.class).isThrownBy(() -> svc.decrypt(corrupted));
    }

    @Test
    void init_rejectsKekWithWrongLength() {
        String shortKek = Base64.getEncoder().encodeToString(new byte[16]);

        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> service(shortKek))
                .withMessageContaining("32 bytes");
    }

    @Test
    void emptyConfig_generatesEphemeralKekAndStillRoundTrips() {
        TokenCryptoService svc = service("");

        String encrypted = svc.encrypt("dev-token");

        assertThat(svc.decrypt(encrypted)).isEqualTo("dev-token");
    }
}
