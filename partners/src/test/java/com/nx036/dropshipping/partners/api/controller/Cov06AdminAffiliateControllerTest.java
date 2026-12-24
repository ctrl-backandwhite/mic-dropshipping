package com.nx036.dropshipping.partners.api.controller;

import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.AdminAffiliateRow;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.ApprovePayoutRequest;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.PendingPayoutView;
import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.StatusRequest;
import com.nx036.dropshipping.partners.api.mapper.AffiliateViewMapper;
import com.nx036.dropshipping.partners.application.service.AdminAffiliateQueryService;
import com.nx036.dropshipping.partners.application.service.AffiliateProgramService;
import com.nx036.dropshipping.partners.infrastructure.integration.search.AffiliateIndexer;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliatePayoutEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateProgramConfigEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Panel de afiliados del administrador: paginación, bandeja de pagos e identificación del beneficiario.
 * Un pago mal identificado se transfiere a la persona equivocada, así que el nombre que se enseña en la
 * bandeja es tan crítico como el importe.
 */
@ExtendWith(MockitoExtension.class)
class Cov06AdminAffiliateControllerTest {

    @Mock
    AffiliateProgramService service;
    @Mock
    AffiliateViewMapper mapper;
    @Mock
    AdminAffiliateQueryService affiliateQuery;
    @Mock
    AffiliateIndexer affiliateIndexer;
    @Mock
    CurrencyRateService currencyRateService;

    @InjectMocks
    AdminAffiliateController controller;

    /* ------------------------------ listado ------------------------------ */

    /** El número de páginas se redondea HACIA ARRIBA: si no, la última página quedaría inalcanzable. */
    @Test
    void theTotalPagesRoundsUp() {
        when(affiliateQuery.page(null, null, 0, 20))
                .thenReturn(new AdminAffiliateQueryService.AffiliatePage(List.of(), 41));

        ResponseEntity<PageResponse<AdminAffiliateRow>> resp = controller.list(null, null, 0, 20);

        assertThat(resp.getBody().totalPages()).isEqualTo(3);
        assertThat(resp.getBody().totalElements()).isEqualTo(41);
    }

    /** Tamaño de página 0 (parámetro manipulado): no puede provocar una división por cero. */
    @Test
    void aZeroPageSizeDoesNotBreakTheCalculation() {
        when(affiliateQuery.page(null, null, 0, 0))
                .thenReturn(new AdminAffiliateQueryService.AffiliatePage(List.of(), 5));

        ResponseEntity<PageResponse<AdminAffiliateRow>> resp = controller.list(null, null, 0, 0);

        assertThat(resp.getBody().totalPages()).isEqualTo(5);
    }

    @Test
    void reindexingReturnsHowManyAffiliatesWereIndexed() {
        when(affiliateIndexer.reindexAll()).thenReturn(12);

        ResponseEntity<Map<String, Object>> resp = controller.reindex();

        assertThat(resp.getBody()).containsEntry("indexed", 12);
    }

    /* ------------------------------ detalle ------------------------------ */

    @Test
    void theDetailOfAMissingAffiliateIs404() {
        UUID id = UUID.randomUUID();
        when(service.config()).thenReturn(config());
        when(service.allAffiliates()).thenReturn(List.of());

        assertThatThrownBy(() -> controller.detail(id)).isInstanceOf(NotFoundException.class);
    }

    /* ------------------------------ bandeja de pagos ------------------------------ */

    /**
     * Manda el nombre que el propio usuario eligió; si no tiene ninguno se cae a su email, y un pago sin
     * usuario asociado se queda sin nombre en vez de reventar la bandeja entera.
     */
    @Test
    void thePayeeNamePrefersDisplayNameAndFallsBackToEmail() {
        UUID withName = UUID.randomUUID();
        UUID emailOnly = UUID.randomUUID();
        UUID withoutUser = UUID.randomUUID();
        when(service.allAffiliates()).thenReturn(List.of(affiliate(withName, user("Ana", "ana@x.com")),
                affiliate(emailOnly, user("   ", "bob@x.com")), affiliate(withoutUser, null)));
        when(service.pendingPayouts()).thenReturn(List.of(payout(withName), payout(emailOnly), payout(withoutUser)));
        when(currencyRateService.formatDisplay(any(), eq("EUR"))).thenReturn("25,00 €");

        List<PendingPayoutView> vistas = controller.pendingPayouts().getBody();

        assertThat(vistas).extracting(PendingPayoutView::affiliateName).containsExactly("Ana", "bob@x.com", null);
    }

    /** El importe se enseña formateado por el backend a partir de los céntimos (2500 → "25,00 €"). */
    @Test
    void thePayoutAmountIsFormattedFromCents() {
        UUID affiliateId = UUID.randomUUID();
        when(service.allAffiliates()).thenReturn(List.of(affiliate(affiliateId, user("Ana", "ana@x.com"))));
        when(service.pendingPayouts()).thenReturn(List.of(payout(affiliateId)));
        when(currencyRateService.formatDisplay(new BigDecimal("25.00"), "EUR")).thenReturn("25,00 €");

        List<PendingPayoutView> vistas = controller.pendingPayouts().getBody();

        assertThat(vistas.get(0).amountFormatted()).isEqualTo("25,00 €");
        assertThat(vistas.get(0).amountCents()).isEqualTo(2500);
    }

    /* ------------------------------ aprobar / rechazar ------------------------------ */

    /** Aprobar sin cuerpo (pago por wallet, sin referencia externa) no puede fallar por el body ausente. */
    @Test
    void approvingAPayoutWithoutBodyHasNoReference() {
        UUID adminId = UUID.randomUUID();
        UUID payoutId = UUID.randomUUID();
        Authentication auth = auth(adminId);
        AffiliatePayoutEntity paid = AffiliatePayoutEntity.builder().status("PAID").build();
        when(service.approvePayout(payoutId, adminId, null)).thenReturn(paid);

        ResponseEntity<Map<String, Object>> resp = controller.approvePayout(auth, payoutId, null);

        assertThat(resp.getBody()).containsEntry("status", "PAID");
        // Map.of no admite valores nulos: sin referencia se devuelve cadena vacía, no null.
        assertThat(resp.getBody()).containsEntry("reference", "");
    }

    @Test
    void approvingAPayoutWithReferenceReturnsItToTheAdmin() {
        UUID adminId = UUID.randomUUID();
        UUID payoutId = UUID.randomUUID();
        AffiliatePayoutEntity paid = AffiliatePayoutEntity.builder().status("PAID").paidReference("TRF-99").build();
        when(service.approvePayout(payoutId, adminId, "TRF-99")).thenReturn(paid);

        ResponseEntity<Map<String, Object>> resp = controller.approvePayout(auth(adminId), payoutId,
                new ApprovePayoutRequest("TRF-99"));

        assertThat(resp.getBody()).containsEntry("reference", "TRF-99");
    }

    @Test
    void rejectingAPayoutWithoutBodyHasNoReason() {
        UUID payoutId = UUID.randomUUID();

        ResponseEntity<Void> resp = controller.rejectPayout(payoutId, null);

        assertThat(resp.getStatusCode().value()).isEqualTo(204);
        verify(service).rejectPayout(payoutId, null);
    }

    @Test
    void rejectingAPayoutPassesTheReasonToTheService() {
        UUID payoutId = UUID.randomUUID();

        controller.rejectPayout(payoutId, Map.of("reason", "datos bancarios erróneos"));

        verify(service).rejectPayout(payoutId, "datos bancarios erróneos");
    }

    /* ------------------------------ estado y comisiones ------------------------------ */

    @Test
    void changingTheAffiliateStatusDelegatesToTheService() {
        UUID id = UUID.randomUUID();

        ResponseEntity<Void> resp = controller.setStatus(id, new StatusRequest("SUSPENDED"));

        assertThat(resp.getStatusCode().value()).isEqualTo(204);
        verify(service).setAffiliateStatus(id, "SUSPENDED");
    }

    @Test
    void resolvingAFraudReviewPassesTheDecision() {
        UUID commissionId = UUID.randomUUID();

        controller.resolveReview(commissionId, false);

        verify(service).resolveReview(commissionId, false);
    }

    @Test
    void theManualPayoutReturnsThePaidAmountInCents() {
        UUID id = UUID.randomUUID();
        when(service.payoutApproved(id, true)).thenReturn(7500L);

        ResponseEntity<Map<String, Long>> resp = controller.payout(id);

        assertThat(resp.getBody()).containsEntry("paidCents", 7500L);
    }

    @Test
    void approvingDueCommissionsReturnsHowManyWereApproved() {
        when(service.approveDueCommissions()).thenReturn(4);

        ResponseEntity<Map<String, Integer>> resp = controller.approveDue();

        assertThat(resp.getBody()).containsEntry("approved", 4);
    }

    /* ------------------------------ helpers ------------------------------ */

    private static AffiliateProgramConfigEntity config() {
        return AffiliateProgramConfigEntity.builder().currency("EUR").returnPeriodDays(14)
                .defaultPercent(new BigDecimal("5.000")).build();
    }

    private static UserEntity user(String displayName, String email) {
        UserEntity u = new UserEntity();
        u.setDisplayName(displayName);
        u.setEmail(email);
        return u;
    }

    private static AffiliateEntity affiliate(UUID id, UserEntity user) {
        AffiliateEntity a = new AffiliateEntity();
        a.setId(id);
        a.setUser(user);
        return a;
    }

    private static AffiliatePayoutEntity payout(UUID affiliateId) {
        return AffiliatePayoutEntity.builder().affiliateId(affiliateId).amountCents(2500).currency("EUR").method("BANK")
                .build();
    }

    private static Authentication auth(UUID userId) {
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn(userId.toString());
        return auth;
    }
}
