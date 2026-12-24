package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.fulfillment.api.controller.YunExpressWebhookController;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Blinda el ORDEN de operaciones del webhook de YunExpress: verificar la firma ANTES de descifrar.
 *
 * <p>Find Security Bugs marca {@code CIPHER_INTEGRITY} sobre {@link YunExpressEventCipher} porque usa
 * AES-CBC sin MAC. El modo lo impone el contrato del proveedor y no se puede cambiar a GCM por nuestra
 * cuenta, así que lo que sostiene que ese aviso sea un FALSO POSITIVO es exactamente esto: una firma
 * SHA-256 con clave secreta compartida que cubre el cuerpo crudo —criptograma incluido— y que se
 * comprueba antes de tocar el descifrado (construcción encrypt-then-MAC).
 *
 * <p>Ese razonamiento se cae en cuanto alguien reordene el controller o descifre para «echar un vistazo»
 * antes de validar. Estos tests fallan si eso ocurre: el falso positivo dejaría de estar justificado y
 * habría que volver a mirarlo.
 *
 * <p>Complementa a {@code YunExpressEventCipherTest}, que cubre el componente por dentro (vector oficial,
 * firmas alteradas); aquí lo que se prueba es cómo lo USA el controller.
 */
class YunExpressWebhookIntegrityOrderTest {

    /** Clave del ejemplo de la documentación oficial de YunExpress. */
    private static final String KEY = "test key";
    private static final String TIMESTAMP = "1785356088184";
    /** Criptograma del ejemplo oficial: descifra a "hello world" con {@link #KEY}. */
    private static final String CIPHERTEXT_B64 = "P37w+VZImNgPEO1RBhJ6RtKl7n6zymIbEG1pReEzghk=";

    private YunExpressEventCipher cipher;
    private FulfillmentService fulfillment;
    private YunExpressWebhookController controller;

    @BeforeEach
    void setUp() {
        YunExpressEventCipher real = new YunExpressEventCipher();
        ReflectionTestUtils.setField(real, "encryptKey", KEY);
        // Espía sobre el componente REAL: la firma y el descifrado se ejecutan de verdad, pero podemos
        // comprobar qué se llamó y en qué orden.
        cipher = spy(real);
        fulfillment = mock(FulfillmentService.class);
        controller = new YunExpressWebhookController(cipher, fulfillment);
    }

    private static String envelope(String ciphertext) {
        return "{\"encrypt\":\"" + ciphertext + "\"}";
    }

    private static String signatureOf(String body) {
        return YunExpressEventCipher.signature(TIMESTAMP, body, KEY);
    }

    /**
     * Con firma válida: PRIMERO se verifica, y solo DESPUÉS se abre el sobre y se entrega el cuerpo al
     * servicio. El {@link InOrder} es lo que fija el orden; sin él, un controller que descifrara primero
     * pasaría igual.
     *
     * <p>Este caso decía antes «el controller nunca descifra por su cuenta» ({@code never().decrypt()}).
     * Dejó de ser cierto el 17-ago-2026, cuando se implementó el saludo con el que YunExpress comprueba
     * la dirección del webhook: ese saludo llega firmado y cifrado como cualquier aviso, y reconocerlo
     * obliga a abrir el sobre ({@code cipher.ackOf}). <b>El invariante que sostiene el falso positivo de
     * CIPHER_INTEGRITY no ha cambiado</b> —no se descifra nada cuya firma no se haya comprobado—, así
     * que lo que se fija aquí es exactamente eso, y no un detalle de quién llama a quién: cualquier
     * descifrado ocurre DESPUÉS de la verificación. Es más estricto que la formulación anterior, porque
     * también cubre el descifrado que hace el propio controller.
     */
    @Test
    void withValidSignatureVerifiesBeforeHandingTheBodyToDecryption() {
        String body = envelope(CIPHERTEXT_B64);
        String signature = signatureOf(body);

        ResponseEntity<String> reply = controller.receive(TIMESTAMP, signature, body);

        assertThat(reply.getStatusCode().value()).isEqualTo(200);
        InOrder order = inOrder(cipher, fulfillment);
        order.verify(cipher).verify(TIMESTAMP, body, signature);
        // Todo lo que toca el criptograma va después de la firma: primero abrir el sobre, luego procesar.
        order.verify(cipher).decrypt(CIPHERTEXT_B64);
        order.verify(fulfillment).applyYunExpressPush(body);
    }

    /** Con firma inválida NADA se descifra ni se procesa: 401 y punto. */
    @Test
    void withInvalidSignatureItIsNeitherDecryptedNorProcessed() {
        String body = envelope(CIPHERTEXT_B64);
        String fakeSignature = "0".repeat(64);

        ResponseEntity<String> reply = controller.receive(TIMESTAMP, fakeSignature, body);

        assertThat(reply.getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(fulfillment);
        verify(cipher, never()).decrypt(anyString());
    }

    /**
     * ESTE es el test que sostiene el veredicto de {@code CIPHER_INTEGRITY}: manipular el CRIPTOGRAMA
     * —el ataque que el aviso teme, bit flipping sobre CBC— invalida la firma, porque la firma se calcula
     * sobre el cuerpo crudo y el criptograma va dentro. Quien intercepte un push legítimo y voltee un bit
     * no puede recalcular la firma sin la clave, así que su push se rechaza sin llegar a descifrarse.
     */
    @Test
    void tamperingTheCiphertextInvalidatesTheSignatureAndRejectsUndecrypted() {
        String legitimateBody = envelope(CIPHERTEXT_B64);
        String interceptedSignature = signatureOf(legitimateBody);
        // Un solo carácter del Base64: mismo tamaño, sigue siendo Base64 válido, otro texto cifrado.
        String tamperedBody = envelope("Q" + CIPHERTEXT_B64.substring(1));
        assertThat(tamperedBody).isNotEqualTo(legitimateBody);

        ResponseEntity<String> reply = controller.receive(TIMESTAMP, interceptedSignature, tamperedBody);

        assertThat(reply.getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(fulfillment);
        verify(cipher, never()).decrypt(anyString());
    }

    /** Sin clave configurada el webhook es fail-closed: mejor perder eventos que procesar uno sin verificar. */
    @Test
    void withoutConfiguredKeyRejectsThePush() {
        YunExpressEventCipher withoutKey = new YunExpressEventCipher();
        ReflectionTestUtils.setField(withoutKey, "encryptKey", "");
        YunExpressWebhookController controllerWithoutKey = new YunExpressWebhookController(withoutKey, fulfillment);
        String body = envelope(CIPHERTEXT_B64);

        ResponseEntity<String> reply = controllerWithoutKey.receive(TIMESTAMP, signatureOf(body), body);

        assertThat(reply.getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(fulfillment);
    }

    /**
     * La otra mitad de {@code CIPHER_INTEGRITY} es el oráculo de padding, y aquí no existe: se descifra con
     * {@code AES/CBC/NoPadding}, así que el JCE ni valida ni delata el relleno. Un criptograma manipulado
     * sale por el mismo camino, sin excepción distinguible que un atacante pudiera interrogar.
     */
    @Test
    void decryptionWithoutPaddingDoesNotLeakThePadding() {
        assertThat(YunExpressEventCipher.decrypt(CIPHERTEXT_B64, KEY)).isEqualTo("hello world");

        assertThatCode(() -> YunExpressEventCipher.decrypt("Q" + CIPHERTEXT_B64.substring(1), KEY))
                .doesNotThrowAnyException();
    }
}
