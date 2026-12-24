package com.nx036.dropshipping.partners.api.controller;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.AddCodeRequest;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.AffiliateDashboardView;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.BindRequest;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.PayoutProfileUpdateRequest;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.PayoutProfileView;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.PayoutRequest;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.ReferralCodeView;
import com.nx036.dropshipping.partners.api.mapper.AffiliateViewMapper;
import com.nx036.dropshipping.partners.application.service.AffiliateProgramService;
import com.nx036.dropshipping.partners.domain.enums.PartnerErrorCode;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateCommissionEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateConversionEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliatePayoutEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateProgramConfigEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateReferralCodeEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reglas del área de afiliado del cliente: quién puede pedir el cobro, qué porcentaje se le muestra y
 * de dónde sale el usuario (siempre del token, nunca del cuerpo de la petición).
 *
 * <p>Se usa el {@link AffiliateViewMapper} real: el cuadro de mando es sobre todo agregación, y con un
 * mapper simulado los importes no probarían nada.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov02MeAffiliateControllerTest {

    private static final UUID USER_ID = UUID.randomUUID();

    @Mock
    private AffiliateProgramService service;

    @Mock
    private Authentication auth;

    private MeAffiliateController controller;
    private AffiliateEntity affiliate;
    private AffiliateProgramConfigEntity config;
    private List<AffiliateCommissionEntity> commissions;
    private List<AffiliatePayoutEntity> charges;

    @BeforeEach
    void setUp() {
        controller = new MeAffiliateController(service, new AffiliateViewMapper());
        when(auth.getName()).thenReturn(USER_ID.toString());

        affiliate = AffiliateEntity.builder().code("ana01").status("ACTIVE").build();
        affiliate.setId(UUID.randomUUID());
        config = AffiliateProgramConfigEntity.builder().defaultPercent(new BigDecimal("10.000"))
                .attributionWindowDays(30).returnPeriodDays(14).minPayoutCents(5000).currency("EUR").build();
        commissions = new ArrayList<>();
        charges = new ArrayList<>();

        when(service.getOrCreateForUser(USER_ID)).thenReturn(affiliate);
        when(service.config()).thenReturn(config);
        when(service.listCodes(affiliate.getId())).thenReturn(List.of(code("ana01", 7)));
        when(service.conversionsForAffiliate(affiliate.getId())).thenReturn(List.of());
        when(service.commissionsForAffiliate(affiliate.getId())).thenAnswer(inv -> commissions);
        when(service.payoutsForAffiliate(affiliate.getId())).thenAnswer(inv -> charges);
    }

    private static AffiliateReferralCodeEntity code(String code, int clicks) {
        AffiliateReferralCodeEntity c = AffiliateReferralCodeEntity.builder().code(code).label("Principal").active(true)
                .clicks(clicks).build();
        c.setId(UUID.randomUUID());
        return c;
    }

    private static AffiliateCommissionEntity commission(String status, long cents) {
        AffiliateCommissionEntity c = AffiliateCommissionEntity.builder().amountCents(cents).currency("EUR")
                .percentage(new BigDecimal("10.000")).status(status).conversionId(UUID.randomUUID()).build();
        c.setId(UUID.randomUUID());
        c.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        return c;
    }

    /* ============ cuadro de mando ============ */

    @Test
    void theDashboardSumsCommissionsByStatus() {
        commissions.add(commission("PENDING", 1000));
        commissions.add(commission("APPROVED", 2000));
        commissions.add(commission("PAID", 500));

        AffiliateDashboardView vista = controller.dashboard(auth).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.stats().pendingCents()).isEqualTo(1000);
        assertThat(vista.stats().approvedCents()).isEqualTo(2000);
        assertThat(vista.stats().paidCents()).isEqualTo(500);
        assertThat(vista.stats().currency()).isEqualTo("EUR");
    }

    @Test
    void withoutAcceptingTheTermsTheAffiliateDoesNotShowAsJoined() {
        AffiliateDashboardView vista = controller.dashboard(auth).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.joined()).isFalse();
    }

    @Test
    void joiningTheProgramRecordsAcceptanceAndReturnsTheDashboard() {
        // Sin la marca de aceptación no hay consentimiento explícito de las condiciones del programa.
        affiliate.setAcceptedTermsAt(Instant.now());

        AffiliateDashboardView vista = controller.join(auth).getBody();

        verify(service).joinProgram(USER_ID);
        assertThat(vista).isNotNull();
        assertThat(vista.joined()).isTrue();
    }

    @Test
    void theAffiliatesOwnPercentageOverridesTheProgramOne() {
        affiliate.setCommissionPercentOverride(new BigDecimal("25.000"));

        AffiliateDashboardView vista = controller.dashboard(auth).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.commissionPercent()).isEqualByComparingTo("25.000");
    }

    @Test
    void withoutAnOwnPercentageTheProgramOneIsShown() {
        AffiliateDashboardView vista = controller.dashboard(auth).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.commissionPercent()).isEqualByComparingTo("10.000");
    }

    @Test
    void thePayoutCannotBeRequestedBelowTheMinimum() {
        commissions.add(commission("APPROVED", 4999));

        AffiliateDashboardView vista = controller.dashboard(auth).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.canRequestPayout()).isFalse();
        assertThat(vista.minPayoutCents()).isEqualTo(5000);
    }

    @Test
    void reachingTheMinimumEnablesThePayoutRequest() {
        commissions.add(commission("APPROVED", 5000));

        AffiliateDashboardView vista = controller.dashboard(auth).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.canRequestPayout()).isTrue();
    }

    @Test
    void withAPayoutAlreadyRequestedAnotherCannotBeRequested() {
        // Dos peticiones abiertas del mismo afiliado pagarían dos veces las mismas comisiones.
        commissions.add(commission("APPROVED", 20000));
        AffiliatePayoutEntity pending = AffiliatePayoutEntity.builder().affiliateId(affiliate.getId())
                .amountCents(20000).currency("EUR").status("REQUESTED").method("WALLET").build();
        charges.add(pending);

        AffiliateDashboardView vista = controller.dashboard(auth).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.payoutRequested()).isTrue();
        assertThat(vista.canRequestPayout()).isFalse();
    }

    @Test
    void anAlreadyPaidPayoutDoesNotBlockTheNextRequest() {
        commissions.add(commission("APPROVED", 20000));
        charges.add(AffiliatePayoutEntity.builder().affiliateId(affiliate.getId()).amountCents(9000).currency("EUR")
                .status("PAID").method("BANK").build());

        AffiliateDashboardView vista = controller.dashboard(auth).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.payoutRequested()).isFalse();
        assertThat(vista.canRequestPayout()).isTrue();
    }

    @Test
    void theDashboardOnlyShowsTheTwentyMostRecentCommissions() {
        // La vista del cliente no puede arrastrar el historial completo en cada carga.
        for (int i = 0; i < 25; i++) {
            commissions.add(commission("PAID", 100));
        }

        AffiliateDashboardView vista = controller.dashboard(auth).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.recentCommissions()).hasSize(20);
        assertThat(vista.stats().paidCents()).isEqualTo(2500);
    }

    @Test
    void clicksCanNeverBeFewerThanConversions() {
        // Dato heredado: contadores de clic a 0 con comisiones cobradas ("0 clics pero pagado").
        AffiliateConversionEntity conv1 = AffiliateConversionEntity.builder().affiliateId(affiliate.getId())
                .baseAmountCents(1000).currency("EUR").build();
        conv1.setId(UUID.randomUUID());
        AffiliateConversionEntity conv2 = AffiliateConversionEntity.builder().affiliateId(affiliate.getId())
                .baseAmountCents(2000).currency("EUR").build();
        conv2.setId(UUID.randomUUID());
        when(service.listCodes(affiliate.getId())).thenReturn(List.of(code("ana01", 0)));
        when(service.conversionsForAffiliate(affiliate.getId())).thenReturn(List.of(conv1, conv2));

        AffiliateDashboardView vista = controller.dashboard(auth).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.stats().conversions()).isEqualTo(2);
        assertThat(vista.stats().clicks()).isEqualTo(2);
    }

    /* ============ cobro y perfil ============ */

    @Test
    void requestingPayoutWithoutBodyUsesWalletAsDefaultMethod() {
        AffiliatePayoutEntity created = AffiliatePayoutEntity.builder().affiliateId(affiliate.getId()).amountCents(9000)
                .currency("EUR").status("REQUESTED").method("WALLET").build();
        created.setId(UUID.randomUUID());
        when(service.requestPayout(USER_ID, "WALLET")).thenReturn(created);

        Map<String, Object> body = controller.requestPayout(auth, null).getBody();

        assertThat(body).containsEntry("status", "REQUESTED").containsEntry("method", "WALLET");
        verify(service).requestPayout(USER_ID, "WALLET");
    }

    @Test
    void requestingPayoutWithNullMethodInBodyAlsoFallsBackToWallet() {
        AffiliatePayoutEntity created = AffiliatePayoutEntity.builder().affiliateId(affiliate.getId()).amountCents(9000)
                .currency("EUR").status("REQUESTED").method("WALLET").build();
        created.setId(UUID.randomUUID());
        when(service.requestPayout(USER_ID, "WALLET")).thenReturn(created);

        controller.requestPayout(auth, new PayoutRequest(null));

        verify(service).requestPayout(USER_ID, "WALLET");
    }

    @Test
    void requestingPayoutRespectsTheChosenMethod() {
        AffiliatePayoutEntity created = AffiliatePayoutEntity.builder().affiliateId(affiliate.getId()).amountCents(9000)
                .currency("EUR").status("REQUESTED").method("BANK").build();
        created.setId(UUID.randomUUID());
        when(service.requestPayout(USER_ID, "BANK")).thenReturn(created);

        Map<String, Object> body = controller.requestPayout(auth, new PayoutRequest("BANK")).getBody();

        assertThat(body).containsEntry("method", "BANK");
    }

    @Test
    void updatingThePayoutProfileReturnsTheSavedProfile() {
        PayoutProfileView stored = new PayoutProfileView("BANK", "Ana", "ES** **** 1234", "BIC", null, true, false);
        when(service.getPayoutProfile(USER_ID)).thenReturn(stored);
        PayoutProfileUpdateRequest req = new PayoutProfileUpdateRequest("Ana", "ES1234", "BIC", null, "BANK", "clave");

        PayoutProfileView vista = controller.updatePayoutProfile(auth, req).getBody();

        verify(service).updatePayoutProfile(USER_ID, req);
        assertThat(vista).isNotNull();
        // El IBAN vuelve enmascarado: la respuesta del guardado no puede revelarlo entero.
        assertThat(vista.bankIbanMasked()).isEqualTo("ES** **** 1234");
    }

    @Test
    void readingThePayoutProfileAlwaysUsesTheTokenUser() {
        PayoutProfileView profile = new PayoutProfileView("WALLET", null, null, null, null, false, false);
        when(service.getPayoutProfile(USER_ID)).thenReturn(profile);

        assertThat(controller.payoutProfile(auth).getBody()).isSameAs(profile);
        verify(service).getPayoutProfile(USER_ID);
    }

    /* ============ códigos y vinculación ============ */

    @Test
    void creatingACodeLinksItToTheAuthenticatedUsersAffiliate() {
        AffiliateReferralCodeEntity newOne = code("ana02", 0);
        when(service.addCode(affiliate.getId(), "Instagram")).thenReturn(newOne);

        ReferralCodeView vista = controller.addCode(auth, new AddCodeRequest("Instagram")).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.code()).isEqualTo("ana02");
        // El enlace que se comparte se construye a partir del código, no lo elige el cliente.
        assertThat(vista.url()).isEqualTo("/?ref=ana02");
    }

    @Test
    void deactivatingACodeReturnsItsNewStatus() {
        AffiliateReferralCodeEntity deactivated = AffiliateReferralCodeEntity.builder().code("ana01").label("Principal")
                .active(false).clicks(3).build();
        deactivated.setId(UUID.randomUUID());
        when(service.setCodeActive(USER_ID, deactivated.getId(), false)).thenReturn(deactivated);

        ReferralCodeView vista = controller.toggle(auth, deactivated.getId(), false).getBody();

        assertThat(vista).isNotNull();
        assertThat(vista.active()).isFalse();
    }

    @Test
    void anotherAffiliatesCodeCannotBeDisabled() {
        // El sujeto sale del token y el servicio comprueba propiedad: sin eso bastaba conocer un
        // identificador de código para apagar el enlace de otro y cortarle las comisiones futuras.
        UUID foreignCode = UUID.randomUUID();
        when(service.setCodeActive(USER_ID, foreignCode, false))
                .thenThrow(new NotFoundException(PartnerErrorCode.AFFILIATE_CODE_NOT_FOUND));

        assertThatThrownBy(() -> controller.toggle(auth, foreignCode, false)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void linkingTheAnonymousCookieReturnsNoBody() {
        ResponseEntity<Void> reply = controller.bind(auth, new BindRequest("visitor-token-1"));

        assertThat(reply.getStatusCode().value()).isEqualTo(204);
        verify(service).bindVisitorToUser("visitor-token-1", USER_ID);
    }
}
