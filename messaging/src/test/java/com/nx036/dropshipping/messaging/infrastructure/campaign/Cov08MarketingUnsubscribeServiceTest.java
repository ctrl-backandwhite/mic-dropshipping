package com.nx036.dropshipping.messaging.infrastructure.campaign;

import com.nx036.dropshipping.common.infrastructure.security.crypto.HmacVerifier;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Baja de marketing por enlace de un clic, sin login.
 *
 * <p>El enlace del correo es la ÚNICA credencial: si el token se pudiera falsificar o manipular,
 * cualquiera podría dar de baja (o volver a suscribir) a otra persona desde su navegador. Por eso se
 * verifica la firma HMAC antes de tocar nada y cualquier token deforme se descarta en silencio.
 */
class Cov08MarketingUnsubscribeServiceTest {

    private static final String SECRET = "secreto-de-pruebas";

    private UserRepository userRepository;
    private MarketingUnsubscribeService service;

    private final UUID userId = UUID.fromString("88888888-8888-8888-8888-888888888888");

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        // HmacVerifier real: la firma es la garantía que se quiere fijar, no un detalle a simular.
        service = new MarketingUnsubscribeService(userRepository, new HmacVerifier(), SECRET);
    }

    private UserEntity existingUser(boolean initialOptOut) {
        UserEntity u = new UserEntity();
        u.setId(userId);
        u.setEmail("cliente@nx.local");
        u.setMarketingOptOut(initialOptOut);
        when(userRepository.findById(userId)).thenReturn(Optional.of(u));
        return u;
    }

    private static String base64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void theEmailLinkUnsubscribesTheSigningUser() {
        UserEntity user = existingUser(false);

        Optional<UserEntity> result = service.unsubscribe(service.tokenFor(userId));

        assertThat(result).containsSame(user);
        assertThat(user.isMarketingOptOut()).isTrue();
        verify(userRepository).save(user);
    }

    @Test
    void theSameLinkServesToReceiveCampaignsAgain() {
        UserEntity user = existingUser(true);

        service.resubscribe(service.tokenFor(userId));

        assertThat(user.isMarketingOptOut()).isFalse();
        verify(userRepository).save(user);
    }

    @Test
    void aTokenWithAChangedSignatureUnsubscribesNobody() {
        // Es el ataque directo: coger el enlace propio y cambiar el identificador manteniendo la firma.
        String token = service.tokenFor(userId);
        String signature = token.substring(token.lastIndexOf('.') + 1);
        String tampered = base64(UUID.randomUUID().toString()) + "." + signature;

        assertThat(service.unsubscribe(tampered)).isEmpty();
        verify(userRepository, never()).save(any());
    }

    @Test
    void aTokenSignedWithAnotherSecretIsNotValid() {
        MarketingUnsubscribeService otherEnvironment = new MarketingUnsubscribeService(userRepository,
                new HmacVerifier(), "otro-secreto");
        String foreignToken = otherEnvironment.tokenFor(userId);

        assertThat(service.unsubscribe(foreignToken)).isEmpty();
        verify(userRepository, never()).findById(any());
    }

    @Test
    void aTokenWithoutSeparatorIsDiscarded() {
        assertThat(service.unsubscribe("token-sin-punto")).isEmpty();
    }

    @Test
    void aMissingTokenIsDiscarded() {
        assertThat(service.unsubscribe(null)).isEmpty();
    }

    @Test
    void aTokenWithInvalidBase64IsDiscardedWithoutException() {
        assertThat(service.unsubscribe("!!no-es-base64!!.deadbeef")).isEmpty();
    }

    @Test
    void aWellSignedTokenWithoutAnIdentifierIsDiscarded() {
        // El contenido va firmado, pero un token antiguo (o un secreto filtrado) podría traer basura:
        // convertirla a UUID reventaría con un 500 en un enlace público.
        String content = "no-soy-un-uuid";
        String signature = new HmacVerifier().sign(SECRET, content.getBytes(StandardCharsets.UTF_8));

        assertThat(service.unsubscribe(base64(content) + "." + signature)).isEmpty();
    }

    @Test
    void aValidTokenOfADeletedUserDoesNotBreakTheLink() {
        when(userRepository.findById(userId)).thenReturn(Optional.empty());

        assertThat(service.unsubscribe(service.tokenFor(userId))).isEmpty();
        verify(userRepository, never()).save(any());
    }

    @Test
    void theTokenCarriesTheEncodedIdentifierAndItsSignature() {
        String token = service.tokenFor(userId);

        assertThat(token).contains(".");
        assertThat(token.substring(0, token.lastIndexOf('.'))).isEqualTo(base64(userId.toString()));
    }
}
