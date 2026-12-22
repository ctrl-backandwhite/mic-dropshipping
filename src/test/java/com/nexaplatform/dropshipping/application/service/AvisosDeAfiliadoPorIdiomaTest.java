package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.notifications.NotificationsPublisher;
import com.nexaplatform.dropshipping.application.usecase.WalletUseCase;
import com.nexaplatform.dropshipping.domain.enums.UserRole;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.domain.repository.NotificationRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.search.AffiliateIndexer;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.AffiliateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.AffiliateProgramConfigEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.AffiliateAttributionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.AffiliateCommissionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.AffiliateConversionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.AffiliateJpaRepositoryAdapter;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.AffiliatePayoutRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.AffiliateProgramConfigRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.AffiliateReferralCodeRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Qué se rompía: los avisos al afiliado (solicitud recibida, aprobada, comisión, pago, cambio de porcentaje)
 * estaban escritos en español en el código, así que un afiliado alemán o chino los recibía en español en el
 * buzón, en el push y en el correo, con el botón también en español.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AvisosDeAfiliadoPorIdiomaTest {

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
    NotificationRepository notificationRepo;
    @Mock
    NotificationsPublisher notificationsPublisher;
    @Mock
    WalletUseCase walletUseCase;
    @Mock
    AffiliateIndexer affiliateIndexer;

    @InjectMocks
    AffiliateProgramService service;

    private static final UUID USER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID AFFILIATE_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @BeforeEach
    void setUp() {
        when(affiliateRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(notificationRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(codeRepo.findByAffiliateIdOrderByCreatedAtAsc(any())).thenReturn(java.util.List.of());
        when(codeRepo.existsByCodeIgnoreCase(anyString())).thenReturn(false);
        when(codeRepo.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private UserEntity usuario(String idioma) {
        UserEntity u = new UserEntity();
        u.setId(USER_ID);
        u.setEmail("hans@example.com");
        u.setRole(UserRole.USER);
        u.setDisplayName("Hans Müller");
        u.setLanguage(idioma);
        return u;
    }

    private PlatformNotification avisoGuardado() {
        ArgumentCaptor<PlatformNotification> c = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepo, org.mockito.Mockito.atLeastOnce()).save(c.capture());
        return c.getAllValues().stream().filter(n -> USER_ID.equals(n.getUserId())).findFirst().orElseThrow();
    }

    @Test
    void laSolicitudRecibidaSaleEnElIdiomaDelAfiliado() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(usuario("de")));
        when(affiliateRepo.findByUser_Id(USER_ID)).thenReturn(Optional.empty());

        service.joinProgram(USER_ID);

        PlatformNotification n = avisoGuardado();
        assertThat(n.getTitle()).isEqualTo("Affiliate-Antrag eingegangen");
        assertThat(n.getBody()).startsWith("Wir haben deinen Antrag");
        AvisoEnElIdioma lector = new AvisoEnElIdioma(mock(ProductRepository.class), mock(CategoryRepository.class));
        assertThat(lector.en("es", List.of(n)).getFirst().getTitle()).as("si después cambia la web a español")
                .isEqualTo("Solicitud de afiliado recibida");
    }

    @Test
    @SuppressWarnings("unchecked")
    void elCorreoDelAvisoLlevaElIdiomaYElBotonTraducido() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(usuario("zh")));
        when(affiliateRepo.findByUser_Id(USER_ID)).thenReturn(Optional.empty());

        service.joinProgram(USER_ID);

        ArgumentCaptor<Map<String, Object>> extra = ArgumentCaptor.forClass(Map.class);
        verify(notificationsPublisher).dispatch(eq("AFFILIATE_APPLIED"), eq(USER_ID), eq("hans@example.com"),
                extra.capture(), eq("zh"));
        assertThat(extra.getValue().get("ctaLabel")).isEqualTo("查看我的联盟会员面板");
        assertThat(extra.getValue().get("title")).isEqualTo("已收到您的联盟会员申请");
        assertThat(extra.getValue()).as("los ocho textos son de la bandeja, no del correo").doesNotContainKey("textos");
    }

    @Test
    void sinIdiomaGuardadoElAvisoSaleEnEspanol() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(usuario(null)));
        when(affiliateRepo.findByUser_Id(USER_ID)).thenReturn(Optional.empty());

        service.joinProgram(USER_ID);

        assertThat(avisoGuardado().getTitle()).isEqualTo("Solicitud de afiliado recibida");
    }

    @Test
    void laAprobacionSaleEnPortuguesDePortugal() {
        UserEntity u = usuario("pt");
        AffiliateEntity a = AffiliateEntity.builder().user(u).code("ref").active(false).status("PENDING").build();
        a.setId(AFFILIATE_ID);
        when(affiliateRepo.findById(AFFILIATE_ID)).thenReturn(Optional.of(a));
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(u));

        service.setAffiliateStatus(AFFILIATE_ID, "ACTIVE");

        PlatformNotification n = avisoGuardado();
        assertThat(n.getTitle()).isEqualTo("O seu pedido de afiliado foi aprovado");
        assertThat(n.getBody()).contains("partilhe a sua ligação");
    }

    @Test
    void elCambioDeComisionLlevaLosPorcentajesEnSuIdioma() {
        UserEntity u = usuario("fr");
        AffiliateEntity a = AffiliateEntity.builder().user(u).code("ref").active(true).status("ACTIVE").build();
        a.setId(AFFILIATE_ID);
        a.setCommissionPercentOverride(new BigDecimal("10"));
        when(affiliateRepo.findById(AFFILIATE_ID)).thenReturn(Optional.of(a));
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(u));
        when(configRepo.findAll()).thenReturn(java.util.List.of(AffiliateProgramConfigEntity.builder()
                .defaultPercent(new BigDecimal("10")).attributionWindowDays(30).returnPeriodDays(14)
                .minPayoutCents(5000).currency("EUR").attributionModel("LAST_CLICK").build()));

        service.setCommissionPercent(AFFILIATE_ID, new BigDecimal("15"));

        PlatformNotification n = avisoGuardado();
        assertThat(n.getTitle()).isEqualTo("Votre commission a changé");
        assertThat(n.getBody()).startsWith("Votre commission passe de 10 % à 15 %.");
    }
}
