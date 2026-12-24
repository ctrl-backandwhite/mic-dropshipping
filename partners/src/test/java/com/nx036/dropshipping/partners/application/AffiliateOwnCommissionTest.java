package com.nx036.dropshipping.partners.application;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.notifications.NotificationsPublisher;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.NotificationJpaRepositoryAdapter;
import com.nx036.dropshipping.orders.application.usecase.WalletUseCase;
import com.nx036.dropshipping.partners.application.service.AffiliateProgramService;
import com.nx036.dropshipping.partners.infrastructure.integration.search.AffiliateIndexer;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateAttributionEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateCommissionEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateProgramConfigEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.AffiliateAttributionRepository;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.AffiliateCommissionRepository;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.AffiliateConversionRepository;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.AffiliateJpaRepositoryAdapter;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.AffiliatePayoutRepository;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.AffiliateProgramConfigRepository;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.AffiliateReferralCodeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El porcentaje de comisión propio de UN afiliado.
 *
 * <p>Regla del titular (25-sep-2026): una vez aprobado, el afiliado cobra el 10 % base de la venta, y
 * se le puede subir el porcentaje <b>solo a su cuenta y a su código, no al resto</b>.
 *
 * <p><b>Qué estaba roto.</b> La columna {@code commission_percent_override} existía, se leía al
 * calcular cada comisión y se pintaba en el listado del panel, pero <b>nadie podía escribirla</b>: no
 * había endpoint ni método. Valía nulo siempre, así que todos cobraban el porcentaje global y la única
 * palanca era la configuración general, que lo cambia para TODOS — justo lo contrario de la regla. Es
 * la peor forma de faltar una función: la columna en la base hace creer que está hecha.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AffiliateOwnCommissionTest {

    @Mock
    AffiliateJpaRepositoryAdapter affiliateRepo;
    @Mock
    AffiliateReferralCodeRepository codeRepo;
    @Mock
    AffiliateAttributionRepository attrRepo;
    @Mock
    AffiliateConversionRepository conversionRepo;
    @Mock
    AffiliateCommissionRepository commissionRepo;
    @Mock
    AffiliateProgramConfigRepository configRepo;
    @Mock
    AffiliatePayoutRepository payoutRepo;
    @Mock
    UserRepository userRepository;
    @Mock
    PasswordEncoder passwordEncoder;
    @Mock
    NotificationJpaRepositoryAdapter notificationRepo;
    @Mock
    NotificationsPublisher notificationsPublisher;
    @Mock
    WalletUseCase walletUseCase;
    @Mock
    AffiliateIndexer affiliateIndexer;

    @InjectMocks
    AffiliateProgramService service;

    private final UUID goodReferrer = UUID.randomUUID();
    private final UUID otherAffiliate = UUID.randomUUID();
    private final UUID comprador = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();

    @BeforeEach
    void setup() {
        when(configRepo.findFirstByOrderByCreatedAtAsc()).thenReturn(Optional.of(AffiliateProgramConfigEntity.builder()
                .defaultPercent(new BigDecimal("10.000")).attributionWindowDays(30).returnPeriodDays(14)
                .minPayoutCents(5000).currency("EUR").attributionModel("LAST_CLICK").build()));
        when(conversionRepo.save(any())).thenAnswer(i -> {
            var c = i.<com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateConversionEntity>getArgument(
                    0);
            if (c.getId() == null) {
                c.setId(UUID.randomUUID());
            }
            return c;
        });
        when(commissionRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(affiliateRepo.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    @DisplayName("aprobado y sin porcentaje propio, cobra el 10 % base del programa")
    void withoutOwnPercentageEarnsTen() {
        AffiliateEntity a = affiliate(goodReferrer, null);
        prepareSale(a);

        service.onOrderPlaced(order, comprador, 10_000, "EUR"); // 100,00 EUR de venta

        assertThat(savedCommission().getAmountCents()).isEqualTo(1_000); // 10,00 EUR
        assertThat(savedCommission().getPercentage()).isEqualByComparingTo("10.000");
    }

    @Test
    @DisplayName("con porcentaje propio, cobra el suyo y no el del programa")
    void withOwnPercentageEarnsTheirOwn() {
        AffiliateEntity a = affiliate(goodReferrer, new BigDecimal("18.000"));
        prepareSale(a);

        service.onOrderPlaced(order, comprador, 10_000, "EUR");

        assertThat(savedCommission().getAmountCents()).isEqualTo(1_800); // 18,00 EUR
        assertThat(savedCommission().getPercentage()).isEqualByComparingTo("18.000");
    }

    @Test
    @DisplayName("subirle el porcentaje a uno NO se lo sube a los demás")
    void raisingOneDoesNotAffectTheOthers() {
        // El corazón de la regla. Sin esta prueba, la forma fácil de «subir el porcentaje» es tocar la
        // configuración general, que paga de más a TODO el programa sin que nadie lo note hasta la
        // liquidación del mes.
        AffiliateEntity raised = affiliate(goodReferrer, null);
        when(affiliateRepo.findById(goodReferrer)).thenReturn(Optional.of(raised));
        service.setCommissionPercent(goodReferrer, new BigDecimal("25.000"));
        assertThat(raised.getCommissionPercentOverride()).isEqualByComparingTo("25.000");

        // El otro afiliado, intacto: sigue cobrando el 10 % del programa.
        AffiliateEntity rest = affiliate(otherAffiliate, null);
        prepareSale(rest);
        service.onOrderPlaced(order, comprador, 10_000, "EUR");

        assertThat(rest.getCommissionPercentOverride()).isNull();
        assertThat(savedCommission().getAmountCents()).isEqualTo(1_000);
        assertThat(savedCommission().getPercentage()).isEqualByComparingTo("10.000");
    }

    @Test
    @DisplayName("poner el porcentaje a nulo devuelve al afiliado al del programa")
    void settingNullRevertsToTheProgramOne() {
        AffiliateEntity a = affiliate(goodReferrer, new BigDecimal("25.000"));
        when(affiliateRepo.findById(goodReferrer)).thenReturn(Optional.of(a));

        service.setCommissionPercent(goodReferrer, null);

        assertThat(a.getCommissionPercentOverride()).isNull();
        prepareSale(a);
        service.onOrderPlaced(order, comprador, 10_000, "EUR");
        assertThat(savedCommission().getAmountCents()).isEqualTo(1_000);
    }

    @Test
    @DisplayName("cero por ciento se puede escribir: no es lo mismo que no tener porcentaje propio")
    void zeroIsNotNull() {
        // «Nulo o cero» es la confusión que más veces ha costado dinero en este repositorio. Aquí
        // significa dejar de pagar a un afiliado sin expulsarlo, y tiene que poder escribirse.
        AffiliateEntity a = affiliate(goodReferrer, null);
        when(affiliateRepo.findById(goodReferrer)).thenReturn(Optional.of(a));

        service.setCommissionPercent(goodReferrer, BigDecimal.ZERO);

        assertThat(a.getCommissionPercentOverride()).isEqualByComparingTo("0");
        prepareSale(a);
        service.onOrderPlaced(order, comprador, 10_000, "EUR");
        assertThat(savedCommission().getAmountCents()).isZero();
    }

    @Test
    @DisplayName("no se admite un porcentaje fuera de 0-100")
    void percentageOutOfRange() {
        // Por encima de 100 la comisión superaría lo cobrado en la venta: cada pedido costaría dinero.
        AffiliateEntity a = affiliate(goodReferrer, null);
        when(affiliateRepo.findById(goodReferrer)).thenReturn(Optional.of(a));

        assertThatThrownBy(() -> service.setCommissionPercent(goodReferrer, new BigDecimal("120")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.setCommissionPercent(goodReferrer, new BigDecimal("-5")))
                .isInstanceOf(BusinessException.class);
        assertThat(a.getCommissionPercentOverride()).isNull();
    }

    @Test
    @DisplayName("sin aprobar no hay comisión, por mucho porcentaje propio que tenga")
    void withoutApprovalThereIsNoCommission() {
        // «Una vez aprobado»: el porcentaje propio no adelanta la aprobación.
        AffiliateEntity pending = affiliate(goodReferrer, new BigDecimal("25.000"));
        pending.setStatus("PENDING");
        pending.setActive(false);
        prepareSale(pending);

        service.onOrderPlaced(order, comprador, 10_000, "EUR");

        verify(commissionRepo, org.mockito.Mockito.never()).save(any());
    }

    /* ---------------- apoyo ---------------- */

    private AffiliateEntity affiliate(UUID id, BigDecimal ownPercentage) {
        UserEntity u = new UserEntity();
        u.setId(UUID.randomUUID());
        AffiliateEntity a = AffiliateEntity.builder().user(u).code("ref-" + id).active(true).status("ACTIVE")
                .commissionPercentOverride(ownPercentage).build();
        a.setId(id);
        return a;
    }

    /** Deja lista una venta atribuida a ese afiliado. */
    private void prepareSale(AffiliateEntity a) {
        when(conversionRepo.existsByOrderId(order)).thenReturn(false);
        when(attrRepo.findTopByReferredUserIdAndExpiresAtAfterOrderByClickedAtDesc(eq(comprador), any()))
                .thenReturn(Optional.of(AffiliateAttributionEntity.builder().affiliateId(a.getId())
                        .referralCodeId(UUID.randomUUID()).referredUserId(comprador).clickedAt(Instant.now())
                        .expiresAt(Instant.now().plusSeconds(86_400)).build()));
        when(affiliateRepo.findById(a.getId())).thenReturn(Optional.of(a));
    }

    private AffiliateCommissionEntity savedCommission() {
        ArgumentCaptor<AffiliateCommissionEntity> cap = ArgumentCaptor.forClass(AffiliateCommissionEntity.class);
        verify(commissionRepo).save(cap.capture());
        return cap.getValue();
    }
}
