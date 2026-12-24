package com.nx036.dropshipping.application;

import com.nx036.dropshipping.application.service.LocalizedNotice;
import com.nx036.dropshipping.application.usecase.NotificationUseCase.NoticeText;
import com.nx036.dropshipping.domain.enums.NewProductsEmailLabel;
import com.nx036.dropshipping.domain.enums.OrderEmailLabel;
import com.nx036.dropshipping.domain.enums.ShipmentPhaseMessage;
import com.nx036.dropshipping.domain.model.PlatformNotification;
import com.nx036.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.ProductRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * El aviso se guarda en el idioma del día en que se mandó. Si no se volviera a redactar al leerlo, quien cambia
 * la web a alemán seguiría viendo media bandeja en español.
 */
@DisplayName("Los avisos se leen en el idioma de la pantalla")
class LocalizedNoticeTest {

    private final ProductRepository products = mock(ProductRepository.class);
    private final CategoryRepository categorias = mock(CategoryRepository.class);
    private final LocalizedNotice notices = new LocalizedNotice(products, categorias);

    private static PlatformNotification aviso(String kind, Map<String, Object> data) {
        return PlatformNotification.builder().id(UUID.randomUUID()).eventType(kind).title("Título guardado")
                .body("Cuerpo guardado").payload(data).build();
    }

    private PlatformNotification lee(String lang, PlatformNotification notice) {
        return notices.en(lang, List.of(notice)).getFirst();
    }

    @ParameterizedTest
    @ValueSource(strings = {"es", "en", "pt", "zh", "de", "fr", "it", "nl"})
    void theConfirmedPaymentIsReadInEveryLanguage(String lang) {
        PlatformNotification readNotice = lee(lang, aviso("ORDER_PAID", Map.of("orderNumber", "NX-9")));

        assertThat(readNotice.getTitle()).isEqualTo(OrderEmailLabel.PAID_TITLE.of(lang));
        assertThat(readNotice.getBody()).isEqualTo(OrderEmailLabel.PAID_BODY.of(lang, "NX-9")).contains("NX-9");
    }

    @Test
    void refundAndDeliveredPackageToo() {
        assertThat(lee("fr", aviso("ORDER_REFUNDED", Map.of("orderNumber", "NX-9"))).getTitle())
                .isEqualTo(OrderEmailLabel.REFUNDED_TITLE.of("fr"));
        PlatformNotification packageBox = lee("fr",
                aviso("ORDER_PARCEL_DELIVERED", Map.of("orderNumber", "NX-9", "parcelNo", 2, "parcelCount", 3)));
        assertThat(packageBox.getBody()).contains("NX-9").endsWith("Colis 2 sur 3");
    }

    /** En Colombia el impuesto se paga al recibir: el recordatorio no puede perderse al cambiar de idioma. */
    @Test
    void outForDeliveryKeepsTaxReminderOnlyIfPaidOnReceipt() {
        Map<String, Object> ddu = Map.of("orderNumber", "NX-9", "taxesOnDelivery", true);
        Map<String, Object> ddp = Map.of("orderNumber", "NX-9", "taxesOnDelivery", false);

        assertThat(lee("en", aviso("ORDER_OUT_FOR_DELIVERY", ddu)).getBody()).endsWith(ShipmentPhaseMessage.ddu("en"));
        assertThat(lee("en", aviso("ORDER_OUT_FOR_DELIVERY", ddp)).getBody())
                .isEqualTo(ShipmentPhaseMessage.OUT_FOR_DELIVERY.body("en", "NX-9"));
    }

    @Test
    void anOldNoticeWithoutDataStaysAsStored() {
        assertThat(lee("de", aviso("ORDER_PAID", null)).getBody()).isEqualTo("Cuerpo guardado");
        assertThat(lee("de", aviso("ORDER_OUT_FOR_DELIVERY", Map.of("orderNumber", "NX-9"))).getBody())
                .as("no se sabe si llevaba el recordatorio del impuesto").isEqualTo("Cuerpo guardado");
        assertThat(lee("de", aviso("ORDER_PARCEL_DELIVERED", Map.of("orderNumber", "NX-9"))).getBody())
                .isEqualTo("Cuerpo guardado");
    }

    @Test
    void theMessageWrittenByAnAdministratorIsNotTouched() {
        PlatformNotification message = aviso("ADMIN_BROADCAST", Map.of("orderNumber", "NX-9"));

        assertThat(lee("de", message)).usingRecursiveComparison().isEqualTo(message);
        assertThat(lee("de", aviso(null, null)).getTitle()).isEqualTo("Título guardado");
        verifyNoInteractions(products, categorias);
    }

    @Test
    void productsAndCategoryAreReadTranslatedElseStoredRemains() {
        UUID category = UUID.randomUUID();
        when(products.titlesBySlug(Set.of("a", "b"), "de"))
                .thenReturn(List.<Object[]>of(new Object[]{"a", "Schwarzes Hemd"}, new Object[]{"b", " "}));
        when(categorias.namesById(Set.of(category), "de"))
                .thenReturn(List.<Object[]>of(new Object[]{category, "Kleidung"}));
        Map<String, Object> data = Map.of("groups",
                List.of(Map.of("categoryId", category.toString(), "name", "Ropa", "products",
                        List.of(Map.of("slug", "a", "title", "Camisa negra", "price", "9,99 €"),
                                Map.of("slug", "b", "title", "Gorra")))));

        PlatformNotification readNotice = lee("de", aviso("NEW_PRODUCTS", data));

        assertThat(readNotice.getTitle()).isEqualTo(NewProductsEmailLabel.TITLE.of("de"));
        assertThat(readNotice.getPayload().toString()).contains("Kleidung", "Schwarzes Hemd", "9,99 €", "Gorra")
                .doesNotContain("Camisa negra", "Ropa");
    }

    /** Un identificador de categoría roto en un aviso viejo no puede dejar al usuario sin bandeja. */
    @Test
    void aMalformedPayloadDoesNotBreakTheInbox() {
        Map<String, Object> data = Map.of("groups",
                List.of("basura", Map.of("categoryId", "no-es-uuid", "name", "X")));

        assertThat(lee("es", aviso("VIEWED_PRODUCTS", data)).getPayload().toString()).contains("X");
        assertThat(lee("es", aviso("VIEWED_PRODUCTS", Map.of("otra", 1))).getPayload()).containsEntry("otra", 1);
        verifyNoInteractions(categorias);
    }

    /** Una campaña o un aviso de afiliado no se pueden rehacer desde el tipo: por eso guardan sus ocho textos. */
    @Test
    void aNoticeWithEightTextsIsReadInScreenLanguageAndHidesThem() {
        Map<String, Object> data = new HashMap<>(
                LocalizedNotice.withTexts(l -> new NoticeText("Título " + l, "Cuerpo " + l)));
        data.put("promotionId", "p1");

        PlatformNotification readNotice = lee("de", aviso("PROMOTION_STARTED", data));

        assertThat(readNotice.getTitle()).isEqualTo("Título de");
        assertThat(readNotice.getBody()).isEqualTo("Cuerpo de");
        assertThat(readNotice.getPayload()).as("los otros siete idiomas no viajan a la pantalla")
                .isEqualTo(Map.of("promotionId", "p1"));
    }

    @Test
    void ifStoredTextsLackThatLanguageTheStoredOneRemains() {
        PlatformNotification readNotice = lee("de", aviso("AFFILIATE_APPLIED", Map.of("textos",
                Map.of("es", Map.of("title", "Hola", "body", "Qué tal"), "de", Map.of("title", "x")))));

        assertThat(readNotice.getTitle()).isEqualTo("Título guardado");
        assertThat(readNotice.getBody()).isEqualTo("Cuerpo guardado");
        assertThat(readNotice.getPayload()).isEmpty();
    }
}
