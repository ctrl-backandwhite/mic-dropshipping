package com.nx036.dropshipping.storefront.infrastructure.campaign;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryView;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.currency.application.service.CountryCurrencyService;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.messaging.infrastructure.campaign.MarketingUnsubscribeService;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.OutboundEmailRepository;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Campaña diaria de "nuevos productos".
 *
 * <p>Es un envío masivo automático: los errores aquí se multiplican por toda la base de usuarios. Las dos
 * reglas que no se pueden romper son no enviar dos veces al mismo usuario el mismo día y no enviar un
 * correo vacío — ambas cosas queman la reputación del dominio y provocan bajas.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov04NewProductsCampaignServiceTest {

    private static final String TEMPLATE = "emails/new-products";
    /**
     * El envío de PRUEBA usa su propia plantilla: la campaña se deduplica por (destinatario, plantilla,
     * día), así que mandar la prueba con el nombre de la real dejaba al destinatario marcado como «ya
     * recibido» y el barrido de ese día se lo saltaba.
     */
    private static final String TEMPLATE_TEST = "emails/new-products-test";
    private static final String STORE = "https://tienda.test";
    private static final String BACKEND = "https://api.test";

    @Mock
    ProductRepository productRepository;
    @Mock
    UserRepository userRepository;
    @Mock
    OutboundEmailRepository outboundEmailRepository;
    @Mock
    CatalogStorefrontReadService storefrontRead;
    @Mock
    EmailQueueService emailQueue;
    @Mock
    MarketingUnsubscribeService unsubscribeService;
    @Mock
    CountryCurrencyService countryCurrencyService;
    @Mock
    NotificationUseCase notificationUseCase;

    private NewProductsCampaignService service;
    private UUID categoryId;

    @BeforeEach
    void setUp() {
        service = new NewProductsCampaignService(productRepository, userRepository, outboundEmailRepository,
                storefrontRead, emailQueue, countryCurrencyService, unsubscribeService, notificationUseCase, STORE,
                BACKEND);
        categoryId = UUID.randomUUID();
        when(unsubscribeService.tokenFor(any(UUID.class))).thenReturn("tok en+/=");
    }

    private static ProductSummaryView producto(String titulo) {
        return new ProductSummaryView(UUID.randomUUID(), "slug", titulo, "https://img/1.jpg", BigDecimal.ONE, "CNY",
                BigDecimal.valueOf(4.5), 0, 10, BigDecimal.ONE, "ACTIVE", BigDecimal.TEN, BigDecimal.TEN, "EUR", "€",
                "10,00 €", 5, 5, true);
    }

    private static CategoryView category(UUID id, String name) {
        return new CategoryView(id, "moda", name, "时尚", null, 0, null, 3, List.of());
    }

    /** Deja el catálogo con UNA categoría que sí tiene novedades hoy. */
    private void catalogWithNewArrivals() {
        when(productRepository.findCategoryIdsWithProductsIngestedSince(eq(ProductStatus.ACTIVE), any(Instant.class)))
                .thenReturn(List.of(categoryId));
        when(storefrontRead.productsByCategory(eq(categoryId.toString()), anyInt(), anyInt(), anyString(),
                eq("newest"))).thenReturn(new PageResponse<>(List.of(producto("Camiseta")), 0, 3, 1, 1));
        when(storefrontRead.categoryDetail(eq(categoryId.toString()), anyString()))
                .thenReturn(category(categoryId, "Moda"));
    }

    private static UserEntity user(String email, String pais, String language) {
        UserEntity u = UserEntity.builder().email(email).country(pais).language(language).active(true).build();
        u.setId(UUID.randomUUID());
        return u;
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Map<String, Object>> varsCaptor() {
        return ArgumentCaptor.forClass(Map.class);
    }

    // ── Cuándo NO se envía ───────────────────────────────────────────────────────────────────────

    @Test
    void withNoCountriesInSendingHoursTheCatalogIsNotEvenQueried() {
        assertThat(service.sendForCountries(null)).isZero();
        assertThat(service.sendForCountries(Set.of())).isZero();
        verifyNoInteractions(productRepository, emailQueue);
    }

    @Test
    void ifNoProductWasIngestedTodayThereIsNoCampaign() {
        when(productRepository.findCategoryIdsWithProductsIngestedSince(eq(ProductStatus.ACTIVE), any(Instant.class)))
                .thenReturn(List.of());

        assertThat(service.sendForCountries(Set.of("ES"))).isZero();
        verifyNoInteractions(emailQueue);
    }

    @Test
    void onlyUsersInCountriesAtTheSendingLocalHourReceiveIt() {
        catalogWithNewArrivals();
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse())
                .thenReturn(List.of(user("es@test", "ES", "es"), user("mx@test", "MX", "es")));

        int sentCount = service.sendForCountries(Set.of("ES"));

        assertThat(sentCount).isEqualTo(1);
        verify(emailQueue).enqueue(eq("es@test"), anyString(), eq(TEMPLATE), any());
    }

    @Test
    void aUserWithoutCountryOrEmailIsNotInTheCampaign() {
        // Sin país no se sabe si le toca ahora; sin correo no hay a dónde enviarlo.
        catalogWithNewArrivals();
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse())
                .thenReturn(List.of(user(null, "ES", "es"), user("sinpais@test", null, "es")));

        assertThat(service.sendForCountries(Set.of("ES"))).isZero();
        verifyNoInteractions(emailQueue);
    }

    @Test
    void theUserCountryIsComparedIgnoringSpacesAndLowercase() {
        catalogWithNewArrivals();
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse())
                .thenReturn(List.of(user("es@test", " es ", "es")));

        assertThat(service.sendForCountries(Set.of("ES"))).isEqualTo(1);
    }

    @Test
    void aUserWhoGotTheCampaignTodayDoesNotGetItTwice() {
        catalogWithNewArrivals();
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse()).thenReturn(List.of(user("es@test", "ES", "es")));
        when(outboundEmailRepository.existsByToAddressAndTemplateAndCreatedAtGreaterThanEqual(eq("es@test"),
                eq(TEMPLATE), any(Instant.class))).thenReturn(true);

        assertThat(service.sendForCountries(Set.of("ES"))).isZero();
        verifyNoInteractions(emailQueue);
    }

    @Test
    void ifThereIsNothingToShowInTheirLanguageNoEmptyEmailIsSent() {
        when(productRepository.findCategoryIdsWithProductsIngestedSince(eq(ProductStatus.ACTIVE), any(Instant.class)))
                .thenReturn(List.of(categoryId));
        when(storefrontRead.productsByCategory(anyString(), anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(new PageResponse<>(List.of(), 0, 3, 0, 0));
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse()).thenReturn(List.of(user("es@test", "ES", "es")));

        assertThat(service.sendForCountries(Set.of("ES"))).isZero();
        verifyNoInteractions(emailQueue);
    }

    // ── El mismo aviso, en el buzón y en el móvil ────────────────────────────────────────────────

    /**
     * Qué se rompía: la campaña salía solo por correo, así que quien usa la app no se enteraba de las
     * novedades. Con un único producto el toque abre esa ficha (target PRODUCT), no la lista.
     */
    @Test
    void withASingleProductTheMailboxNoticeCarriesItsSlug() {
        catalogWithNewArrivals();
        UserEntity u = user("es@test", "ES", "fr");
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse()).thenReturn(List.of(u));

        assertThat(service.sendForCountries(Set.of("ES"))).isEqualTo(1);

        verify(notificationUseCase).newProducts(eq(u.getId()), eq("fr"), eq("slug"), anyList());
    }

    @Test
    void withSeveralProductsTheNoticeOpensTheNewArrivalsList() {
        when(productRepository.findCategoryIdsWithProductsIngestedSince(eq(ProductStatus.ACTIVE), any(Instant.class)))
                .thenReturn(List.of(categoryId));
        when(storefrontRead.productsByCategory(eq(categoryId.toString()), anyInt(), anyInt(), anyString(),
                eq("newest")))
                .thenReturn(new PageResponse<>(List.of(producto("Camiseta"), producto("Pantalon")), 0, 3, 2, 1));
        when(storefrontRead.categoryDetail(eq(categoryId.toString()), anyString()))
                .thenReturn(category(categoryId, "Moda"));
        UserEntity u = user("es@test", "ES", "es");
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse()).thenReturn(List.of(u));

        service.sendForCountries(Set.of("ES"));

        verify(notificationUseCase).newProducts(eq(u.getId()), eq("es"), isNull(), anyList());
    }

    /**
     * Qué se rompía: el aviso de la bandeja solo llevaba texto y la web/app no tenían qué pintar. Ahora lleva
     * los mismos productos del correo, sin URLs del escaparate y con la categoría para enlazarla.
     */
    @Test
    void theNoticeHasTheSameProductsAsTheEmailWithTheirCategory() {
        catalogWithNewArrivals();
        UserEntity u = user("es@test", "ES", "es");
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse()).thenReturn(List.of(u));

        service.sendForCountries(Set.of("ES"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Map<String, Object>>> groups = ArgumentCaptor.forClass(List.class);
        verify(notificationUseCase).newProducts(eq(u.getId()), eq("es"), eq("slug"), groups.capture());
        assertThat(groups.getValue()).hasSize(1);
        Map<String, Object> group = groups.getValue().get(0);
        assertThat(group).containsEntry("name", "Moda").containsEntry("categoryId", categoryId.toString())
                .doesNotContainKey("url");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> products = (List<Map<String, Object>>) group.get("products");
        assertThat(products).hasSize(1);
        assertThat(products.get(0)).containsEntry("slug", "slug").containsEntry("title", "Camiseta")
                .containsEntry("image", "https://img/1.jpg").containsEntry("price", "10,00 €").doesNotContainKey("url");
    }

    @Test
    void ifAlreadyEmailedTodayNoOtherNoticeIsLeftEither() {
        catalogWithNewArrivals();
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse()).thenReturn(List.of(user("es@test", "ES", "es")));
        when(outboundEmailRepository.existsByToAddressAndTemplateAndCreatedAtGreaterThanEqual(eq("es@test"),
                eq(TEMPLATE), any(Instant.class))).thenReturn(true);

        service.sendForCountries(Set.of("ES"));

        verifyNoInteractions(notificationUseCase);
    }

    /** Un fallo del buzón no puede tumbar la campaña: el correo ya está encolado. */
    @Test
    void ifTheNoticeFailsTheEmailIsStillSent() {
        catalogWithNewArrivals();
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse()).thenReturn(List.of(user("es@test", "ES", "es")));
        org.mockito.Mockito.doThrow(new IllegalStateException("buzon caido")).when(notificationUseCase)
                .newProducts(any(), anyString(), any(), any());

        assertThat(service.sendForCountries(Set.of("ES"))).isEqualTo(1);

        verify(emailQueue).enqueue(eq("es@test"), anyString(), eq(TEMPLATE), any());
    }

    // ── Qué se envía ─────────────────────────────────────────────────────────────────────────────

    @Test
    void theEmailHasNewCategoriesTheCtaAndTheUsersUnsubscribeLink() {
        catalogWithNewArrivals();
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse()).thenReturn(List.of(user("es@test", "ES", "es")));

        service.sendForCountries(Set.of("ES"));

        ArgumentCaptor<Map<String, Object>> captor = varsCaptor();
        verify(emailQueue).enqueue(eq("es@test"), anyString(), eq(TEMPLATE), captor.capture());
        Map<String, Object> vars = captor.getValue();
        assertThat(vars).containsEntry("ctaUrl", STORE + "/catalog?sort=newest");
        assertThat((List<?>) vars.get("categories")).hasSize(1);
        // El token va URL-encoded: sin codificar, un '+' del HMAC llegaría como espacio y la baja fallaría.
        assertThat((String) vars.get("unsubscribeUrl")).startsWith(BACKEND + "/api/campaigns/unsubscribe")
                .contains("lang=es").contains("token=tok+en%2B%2F%3D");
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachCategoryAndProductCarryTheirStorefrontLink() {
        // El correo agrupaba las novedades por categoría pero no dejaba entrar en ninguna: el único enlace
        // era el botón final, que lleva al catálogo entero y obliga a buscar otra vez lo que ya se enseñaba.
        catalogWithNewArrivals();
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse()).thenReturn(List.of(user("es@test", "ES", "es")));

        service.sendForCountries(Set.of("ES"));

        ArgumentCaptor<Map<String, Object>> captor = varsCaptor();
        verify(emailQueue).enqueue(eq("es@test"), anyString(), eq(TEMPLATE), captor.capture());
        List<Map<String, Object>> categorias = (List<Map<String, Object>>) captor.getValue().get("categories");
        assertThat(categorias).hasSize(1);
        assertThat(categorias.get(0)).containsEntry("url", STORE + "/catalog?categoryId=" + categoryId);
        List<Map<String, Object>> products = (List<Map<String, Object>>) categorias.get(0).get("products");
        assertThat(products).hasSize(1);
        assertThat(products.get(0)).containsEntry("url", STORE + "/catalog/slug");
    }

    @Test
    void theEmailUsesTheUserLanguageElseSpanish() {
        catalogWithNewArrivals();
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse())
                .thenReturn(List.of(user("en@test", "ES", "EN"), user("sin@test", "ES", null)));

        service.sendForCountries(Set.of("ES"));

        ArgumentCaptor<String> subjects = ArgumentCaptor.forClass(String.class);
        verify(emailQueue, times(2)).enqueue(anyString(), subjects.capture(), eq(TEMPLATE), any());
        assertThat(subjects.getAllValues().get(0)).isEqualTo("New products at NX036 · Today's arrivals");
        assertThat(subjects.getAllValues().get(1)).isEqualTo("Nuevos productos en NX036 · Novedades de hoy");
    }

    @Test
    void theCategoryModelIsBuiltOncePerLanguageNotPerUser() {
        // Cada construcción es una consulta de productos por categoría: repetirla por usuario convierte
        // una campaña de 10.000 correos en 10.000 barridos del catálogo.
        catalogWithNewArrivals();
        when(userRepository.findByActiveTrueAndMarketingOptOutFalse())
                .thenReturn(List.of(user("a@test", "ES", "es"), user("b@test", "ES", "es")));

        assertThat(service.sendForCountries(Set.of("ES"))).isEqualTo(2);
        verify(storefrontRead, times(1)).productsByCategory(anyString(), anyInt(), anyInt(), anyString(), anyString());
    }

    // ── Correo de prueba del panel admin ─────────────────────────────────────────────────────────

    @Test
    void theTestEmailIgnoresAudienceAndUsesTheFirstNonEmptyCategories() {
        when(storefrontRead.categoriesFlat("fr")).thenReturn(List.of(category(categoryId, "Mode")));
        when(storefrontRead.productsByCategory(eq(categoryId.toString()), anyInt(), anyInt(), eq("fr"), eq("newest")))
                .thenReturn(new PageResponse<>(List.of(producto("T-shirt")), 0, 3, 1, 1));
        when(storefrontRead.categoryDetail(categoryId.toString(), "fr")).thenReturn(category(categoryId, "Mode"));
        when(userRepository.findByEmail("qa@test")).thenReturn(Optional.empty());

        assertThat(service.sendTest("qa@test", "FR")).isTrue();

        ArgumentCaptor<Map<String, Object>> captor = varsCaptor();
        verify(emailQueue).enqueue(eq("qa@test"), anyString(), eq(TEMPLATE_TEST), captor.capture());
        // Sin usuario registrado no hay token de baja: se enlaza la página de preferencias.
        assertThat(captor.getValue()).containsEntry("unsubscribeUrl", STORE + "/account/email-preferences");
        verifyNoInteractions(productRepository);
    }

    @Test
    void theTestEmailIsNotSentIfThereIsNothingToShow() {
        when(storefrontRead.categoriesFlat(anyString())).thenReturn(List.of());

        assertThat(service.sendTest("qa@test", null)).isFalse();
        verify(emailQueue, never()).enqueue(anyString(), anyString(), anyString(), any());
    }
}
