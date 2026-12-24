package com.nx036.dropshipping.orders.application;

import com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.orders.api.dto.out.PaymentMethodDtoOut;
import com.nx036.dropshipping.orders.application.service.SavedPaymentMethodsService;
import com.nx036.dropshipping.orders.infrastructure.integration.stripe.StripeService;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.PayPalPaymentMethodEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.UserDefaultPaymentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.PayPalPaymentMethodRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.UserDefaultPaymentRepository;
import com.stripe.exception.StripeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SavedPaymentMethodsService}: el correo de PayPal se guarda CIFRADO y se devuelve ENMASCARADO,
 * el único método es el predeterminado de facto, y borrar el predeterminado limpia el puntero.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SavedPaymentMethodsServiceTest {

    @Mock
    StripeService stripeService;
    @Mock
    PayPalPaymentMethodRepository paypalRepository;
    @Mock
    UserDefaultPaymentRepository defaultRepository;
    @Mock
    UserRepository userRepository;
    @Mock
    TokenCryptoService crypto;
    @Mock
    com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService emailQueue;

    @InjectMocks
    SavedPaymentMethodsService service;

    private final UUID userId = UUID.randomUUID();

    private void noCards() {
        UserEntity u = new UserEntity();
        when(userRepository.findById(userId)).thenReturn(Optional.of(u));
        when(stripeService.isEnabled()).thenReturn(false); // solo PayPal en estos tests
    }

    @Test
    void savingPaypalEncryptsTheEmailAndIfItIsTheOnlyOneMakesItDefault() throws StripeException {
        noCards();
        when(crypto.encrypt("john@example.com")).thenReturn("gcm:ENC");
        when(paypalRepository.countByUserId(userId)).thenReturn(1L);
        when(defaultRepository.findById(userId)).thenReturn(Optional.empty());

        service.addPayPal(userId, "john@example.com");

        // Se persiste el correo CIFRADO, nunca en claro.
        ArgumentCaptor<PayPalPaymentMethodEntity> row = ArgumentCaptor.forClass(PayPalPaymentMethodEntity.class);
        verify(paypalRepository).save(row.capture());
        assertThat(row.getValue().getPaypalEmailEnc()).isEqualTo("gcm:ENC");
        // Único método → se fija como predeterminado.
        verify(defaultRepository).save(any(UserDefaultPaymentEntity.class));
    }

    @Test
    void listingReturnsTheMaskedEmailAndMarksTheOnlyOneAsDefault() throws StripeException {
        noCards();
        UUID ppId = UUID.randomUUID();
        PayPalPaymentMethodEntity pp = PayPalPaymentMethodEntity.builder().id(ppId).userId(userId)
                .paypalEmailEnc("gcm:ENC").build();
        when(paypalRepository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of(pp));
        when(crypto.decrypt("gcm:ENC")).thenReturn("john.doe@example.com");
        when(defaultRepository.findById(userId)).thenReturn(Optional.empty());

        List<PaymentMethodDtoOut> out = service.list(userId);

        assertThat(out).hasSize(1);
        assertThat(out.get(0).getType()).isEqualTo("PAYPAL");
        assertThat(out.get(0).getId()).isEqualTo("paypal:" + ppId);
        // Enmascarado: primera letra + *** + dominio; nunca el correo completo.
        assertThat(out.get(0).getPaypalEmail()).isEqualTo("j***@example.com");
        assertThat(out.get(0).getPaypalEmail()).doesNotContain("ohn.doe");
        // Único método → por defecto aunque no haya puntero explícito.
        assertThat(out.get(0).isDefault()).isTrue();
    }

    @Test
    void deletingTheDefaultMethodWithValidCodeClearsThePointer() throws StripeException {
        UUID ppId = UUID.randomUUID();
        String ref = "paypal:" + ppId;
        // El usuario tiene un código de borrado VÁLIDO para esa referencia (paso 1 ya hecho).
        UserEntity u = new UserEntity();
        u.setPmDeleteCode("123456");
        u.setPmDeleteRef(ref);
        u.setPmDeleteCodeAt(java.time.Instant.now());
        when(userRepository.findById(userId)).thenReturn(Optional.of(u));
        when(paypalRepository.findById(ppId))
                .thenReturn(Optional.of(PayPalPaymentMethodEntity.builder().id(ppId).userId(userId).build()));
        when(defaultRepository.findById(userId))
                .thenReturn(Optional.of(UserDefaultPaymentEntity.builder().userId(userId).ref(ref).build()));

        service.delete(userId, ref, "123456");

        verify(paypalRepository).deleteById(ppId);
        verify(defaultRepository).deleteById(userId);
    }

    @Test
    void deletingWithInvalidCodeFails() throws StripeException {
        UUID ppId = UUID.randomUUID();
        String ref = "paypal:" + ppId;
        UserEntity u = new UserEntity(); // sin código pendiente
        when(userRepository.findById(userId)).thenReturn(Optional.of(u));
        when(paypalRepository.findById(ppId))
                .thenReturn(Optional.of(PayPalPaymentMethodEntity.builder().id(ppId).userId(userId).build()));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.delete(userId, ref, "000000"))
                .isInstanceOf(com.nx036.dropshipping.common.api.exception.BusinessException.class);
        verify(paypalRepository, never()).deleteById(any());
    }

    @Test
    void anotherUsersPaypalCannotBeDeleted() throws StripeException {
        noCards();
        UUID ppId = UUID.randomUUID();
        when(paypalRepository.findById(ppId)).thenReturn(
                Optional.of(PayPalPaymentMethodEntity.builder().id(ppId).userId(UUID.randomUUID()).build())); // otro dueño

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.delete(userId, "paypal:" + ppId, "123456"))
                .isInstanceOf(com.nx036.dropshipping.common.api.exception.NotFoundException.class);
        verify(paypalRepository, never()).deleteById(any());
    }
}
