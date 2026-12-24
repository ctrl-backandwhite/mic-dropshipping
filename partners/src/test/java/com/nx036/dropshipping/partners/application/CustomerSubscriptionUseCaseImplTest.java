package com.nx036.dropshipping.partners.application;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.orders.infrastructure.integration.stripe.StripeService;
import com.nx036.dropshipping.partners.application.mapper.CustomerSubscriptionUpdateMapper;
import com.nx036.dropshipping.partners.application.usecase.SubscriptionPlanUseCase;
import com.nx036.dropshipping.partners.application.usecase.impl.CustomerSubscriptionUseCaseImpl;
import com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus;
import com.nx036.dropshipping.partners.domain.model.CustomerSubscription;
import com.nx036.dropshipping.partners.domain.model.SubscribeResult;
import com.nx036.dropshipping.partners.domain.model.SubscriptionPlan;
import com.nx036.dropshipping.partners.domain.repository.CustomerSubscriptionRepository;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.SubscriptionPlanEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.SubscriptionPlanRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link CustomerSubscriptionUseCaseImpl}. Mockito drives the ports:
 * the domain subscription repository, the legacy plan Spring Data repository (used
 * for code/Stripe lookups), the delegated {@link SubscriptionPlanUseCase} and the
 * {@link StripeService}. Replaces the old {@code SubscriptionServiceAdminTest}.
 */
@ExtendWith(MockitoExtension.class)
class CustomerSubscriptionUseCaseImplTest {

    @Mock
    CustomerSubscriptionRepository customerSubscriptionRepository;
    @Mock
    CustomerSubscriptionUpdateMapper customerSubscriptionUpdateMapper;
    @Mock
    SubscriptionPlanRepository planRepository;
    @Mock
    SubscriptionPlanUseCase subscriptionPlanUseCase;
    @Mock
    StripeService stripeService;
    @Mock
    com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository userRepository;
    @Mock
    com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService currencyService;
    @Mock
    com.nx036.dropshipping.customs.application.service.CountryTaxService countryTaxService;
    @Mock
    com.nx036.dropshipping.orders.application.service.InvoiceService invoiceService;
    @Mock
    com.nx036.dropshipping.partners.application.service.SubscriptionNotificationService subscriptionNotificationService;

    @InjectMocks
    CustomerSubscriptionUseCaseImpl useCase;

    @Captor
    ArgumentCaptor<SubscriptionPlan> mergedCaptor;

    @Test
    void pageAdminSubscriptions_parsesStatusAndFiltersOnServer() {
        // El filtro por estado se resuelve en la consulta (findAdminPage), no en memoria: aquí basta con
        // comprobar que el texto del admin se traduce a enum (minúsculas incluidas) y se delega paginado.
        var active = CustomerSubscription.builder().status(SubscriptionStatus.ACTIVE).build();
        ArgumentCaptor<SubscriptionStatus> status = ArgumentCaptor.forClass(SubscriptionStatus.class);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        when(customerSubscriptionRepository.findAdminPage(any(), any())).thenReturn(new PageImpl<>(List.of(active)));

        Page<CustomerSubscription> result = useCase.pageAdminSubscriptions("active", 0, 25);

        verify(customerSubscriptionRepository).findAdminPage(status.capture(), pageable.capture());
        assertThat(status.getValue()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(pageable.getValue().getPageSize()).isEqualTo(25);
        assertThat(result.getContent()).containsExactly(active);
    }

    @Test
    void pageAdminSubscriptions_blankStatusDoesNotFilter() {
        var active = CustomerSubscription.builder().status(SubscriptionStatus.ACTIVE).build();
        var canceled = CustomerSubscription.builder().status(SubscriptionStatus.CANCELED).build();
        ArgumentCaptor<SubscriptionStatus> status = ArgumentCaptor.forClass(SubscriptionStatus.class);
        when(customerSubscriptionRepository.findAdminPage(any(), any()))
                .thenReturn(new PageImpl<>(List.of(active, canceled)));

        Page<CustomerSubscription> result = useCase.pageAdminSubscriptions(null, 0, 25);

        verify(customerSubscriptionRepository).findAdminPage(status.capture(), any(Pageable.class));
        assertThat(status.getValue()).isNull(); // null = no filtra
        assertThat(result.getContent()).containsExactly(active, canceled);
    }

    @Test
    void pageAdminSubscriptions_invalidSizeFallsBackToDefault() {
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        when(customerSubscriptionRepository.findAdminPage(any(), any())).thenReturn(new PageImpl<>(List.of()));

        useCase.pageAdminSubscriptions(null, 0, 0);

        verify(customerSubscriptionRepository).findAdminPage(any(), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(25);
    }

    @Test
    void updatePlan_resolvesByCodeMergesEditableFieldsAndDelegates() {
        UUID planId = UUID.randomUUID();
        var planEntity = SubscriptionPlanEntity.builder().code("pro").name("Pro").build();
        planEntity.setId(planId);
        when(planRepository.findByCode("pro")).thenReturn(Optional.of(planEntity));
        var current = SubscriptionPlan.builder().id(planId).code("pro").name("Pro").currency("USD").position(1)
                .priceMonthlyCents(1000).priceYearlyCents(10000).build();
        when(subscriptionPlanUseCase.getById(planId)).thenReturn(current);
        var changes = SubscriptionPlan.builder().name("Pro+").priceMonthlyCents(4900).build();
        var updated = SubscriptionPlan.builder().id(planId).name("Pro+").build();
        when(subscriptionPlanUseCase.update(mergedCaptor.capture(), eq(planId))).thenReturn(updated);

        SubscriptionPlan result = useCase.updatePlan("pro", changes);

        assertThat(result).isSameAs(updated);
        SubscriptionPlan merged = mergedCaptor.getValue();
        // Editable fields applied, non-editable columns preserved from the current plan.
        assertThat(merged.getName()).isEqualTo("Pro+");
        assertThat(merged.getPriceMonthlyCents()).isEqualTo(4900);
        assertThat(merged.getPriceYearlyCents()).isEqualTo(10000);
        assertThat(merged.getCode()).isEqualTo("pro");
        assertThat(merged.getCurrency()).isEqualTo("USD");
        assertThat(merged.getPosition()).isEqualTo(1);
    }

    @Test
    void updatePlan_throwsWhenPlanNotFound() {
        when(planRepository.findByCode("ghost")).thenReturn(Optional.empty());
        var changes = SubscriptionPlan.builder().build();

        assertThatThrownBy(() -> useCase.updatePlan("ghost", changes)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void subscribe_devMode_createsSubscriptionAndReturnsLocalUrl() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        UUID subId = UUID.randomUUID();
        var planEntity = SubscriptionPlanEntity.builder().code("pro").build();
        planEntity.setId(planId);
        when(planRepository.findByCode("pro")).thenReturn(Optional.of(planEntity));
        when(userRepository.findById(userId)).thenReturn(
                Optional.of(mock(com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity.class)));
        when(stripeService.isEnabled()).thenReturn(false);
        var saved = CustomerSubscription.builder().id(subId).planId(planId).userId(userId)
                .status(SubscriptionStatus.ACTIVE).build();
        when(customerSubscriptionRepository.save(any())).thenReturn(saved);

        SubscribeResult result = useCase.subscribe(userId, "pro", "MONTHLY");

        assertThat(result.getCheckoutUrl()).isEqualTo("/billing/success?dev=1");
        assertThat(result.getSessionId()).isEqualTo(subId.toString());
        verify(customerSubscriptionRepository).save(any(CustomerSubscription.class));
    }

    @Test
    void createSubscription_buildsActiveModelWithResolvedPlanId() {
        UUID userId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        // Plan de PAGO (con precio) → no cae en la prueba gratis; honra el periodo YEARLY solicitado.
        var planEntity = SubscriptionPlanEntity.builder().code("pro").priceMonthlyCents(999).priceYearlyCents(9999)
                .build();
        planEntity.setId(planId);
        when(planRepository.findByCode("pro")).thenReturn(Optional.of(planEntity));
        when(customerSubscriptionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        CustomerSubscription result = useCase.createSubscription(userId, "pro", "YEARLY");

        assertThat(result.getUserId()).isEqualTo(userId);
        assertThat(result.getPlanId()).isEqualTo(planId);
        assertThat(result.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(result.getBillingPeriod()).isEqualTo("YEARLY");
    }

    @Test
    void listForUser_delegatesToRepository() {
        UUID userId = UUID.randomUUID();
        var sub = CustomerSubscription.builder().id(UUID.randomUUID()).userId(userId).build();
        when(customerSubscriptionRepository.findByUserId(userId)).thenReturn(List.of(sub));

        assertThat(useCase.listForUser(userId)).containsExactly(sub);
    }

    @Test
    void listAdminPlans_sortsByPosition() {
        var p2 = SubscriptionPlan.builder().code("b").position(2).build();
        var p1 = SubscriptionPlan.builder().code("a").position(1).build();
        when(subscriptionPlanUseCase.findAll()).thenReturn(List.of(p2, p1));

        assertThat(useCase.listAdminPlans()).containsExactly(p1, p2);
    }

    @Test
    void listPublicPlans_delegatesToLegacyPlanRepository() {
        var plan = SubscriptionPlanEntity.builder().code("pro").build();
        // listPublicPlans usa findActiveWithFeatures() (JOIN FETCH de features) para evitar el
        // LazyInitializationException al mapear plan.features fuera de la transacción.
        when(planRepository.findActiveWithFeatures()).thenReturn(List.of(plan));

        assertThat(useCase.listPublicPlans()).containsExactly(plan);
    }

    @Test
    void update_appliesPartialUpdateOntoExisting() {
        UUID id = UUID.randomUUID();
        var existing = CustomerSubscription.builder().id(id).status(SubscriptionStatus.ACTIVE).build();
        var changes = CustomerSubscription.builder().status(SubscriptionStatus.PAUSED).build();
        when(customerSubscriptionRepository.getById(id)).thenReturn(existing);
        when(customerSubscriptionRepository.update(existing)).thenReturn(existing);

        useCase.update(changes, id);

        verify(customerSubscriptionUpdateMapper).updateFromModel(changes, existing);
        verify(customerSubscriptionRepository).update(existing);
    }

    @Test
    void getById_throwsWhenMissing() {
        UUID id = UUID.randomUUID();
        when(customerSubscriptionRepository.getById(id)).thenReturn(null);

        assertThatThrownBy(() -> useCase.getById(id)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void sendPlanCancelReminders_withinWindowAndNotSentToday_sends() {
        UUID userId = UUID.randomUUID();
        // Cancelación dentro de 2 días (dentro de la ventana de 3 días previos), sin recordatorio hoy.
        CustomerSubscription sub = CustomerSubscription.builder().id(UUID.randomUUID()).userId(userId)
                .status(SubscriptionStatus.ACTIVE).planCode("PRO").cancelAt(Instant.now().plusSeconds(2 * 86400))
                .cancelReminderLastAt(null).build();
        when(customerSubscriptionRepository.findAll()).thenReturn(List.of(sub));

        useCase.sendPlanCancelReminders();

        verify(subscriptionNotificationService).planCancelReminder(eq(userId), eq("PRO"), any());
        verify(customerSubscriptionRepository).save(any(CustomerSubscription.class));
    }

    @Test
    void sendPlanCancelReminders_withoutCancellation_doesNotSend() {
        CustomerSubscription sub = CustomerSubscription.builder().id(UUID.randomUUID()).userId(UUID.randomUUID())
                .status(SubscriptionStatus.ACTIVE).planCode("PRO").cancelAt(null).build();
        when(customerSubscriptionRepository.findAll()).thenReturn(List.of(sub));

        useCase.sendPlanCancelReminders();

        verify(subscriptionNotificationService, never()).planCancelReminder(any(), any(), any());
    }

    @Test
    void sendPlanCancelReminders_alreadySentToday_doesNotRepeat() {
        CustomerSubscription sub = CustomerSubscription.builder().id(UUID.randomUUID()).userId(UUID.randomUUID())
                .status(SubscriptionStatus.ACTIVE).planCode("PRO").cancelAt(Instant.now().plusSeconds(2 * 86400))
                .cancelReminderLastAt(Instant.now()).build();
        when(customerSubscriptionRepository.findAll()).thenReturn(List.of(sub));

        useCase.sendPlanCancelReminders();

        verify(subscriptionNotificationService, never()).planCancelReminder(any(), any(), any());
    }
}
