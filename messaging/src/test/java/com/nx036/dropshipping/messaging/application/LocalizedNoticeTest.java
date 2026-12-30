package com.nx036.dropshipping.messaging.application;

import com.nx036.dropshipping.messaging.application.port.CatalogNames;
import com.nx036.dropshipping.messaging.application.service.LocalizedNotice;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase.NoticeText;
import com.nx036.dropshipping.messaging.domain.enums.NewProductsEmailLabel;
import com.nx036.dropshipping.messaging.domain.enums.OrderEmailLabel;
import com.nx036.dropshipping.messaging.domain.enums.ShipmentPhaseMessage;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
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

    private final CatalogNames names = mock(CatalogNames.class);
    private final LocalizedNotice notices = new LocalizedNotice(names);

    private static PlatformNotification notice(String kind, Map<String, Object> data) {
        return PlatformNotification.builder().id(UUID.randomUUID()).eventType(kind).title("Título guardado")
                .body("Cuerpo guardado").payload(data).build();
    }

    private PlatformNotification read(String lang, PlatformNotification notice) {
        return notices.en(lang, List.of(notice)).getFirst();
    }

    @ParameterizedTest
    @ValueSource(strings = {"es", "en", "pt", "zh", "de", "fr", "it", "nl"})
    void theConfirmedPaymentIsReadInEveryLanguage(String lang) {
        PlatformNotification readNotice = read(lang, notice("ORDER_PAID", Map.of("orderNumber", "NX-9")));

        assertThat(readNotice.getTitle()).isEqualTo(OrderEmailLabel.PAID_TITLE.of(lang));
        assertThat(readNotice.getBody()).isEqualTo(OrderEmailLabel.PAID_BODY.of(lang, "NX-9")).contains("NX-9");
    }

    @Test
    void refundAndDeliveredPackageToo() {
        assertThat(read("fr", notice("ORDER_REFUNDED", Map.of("orderNumber", "NX-9"))).getTitle())
                .isEqualTo(OrderEmailLabel.REFUNDED_TITLE.of("fr"));
        // Los avisos guardados antes del 30-dic llevan el número de paquete: se releen sin él.
        PlatformNotification packageBox = read("fr",
                notice("ORDER_PARCEL_DELIVERED", Map.of("orderNumber", "NX-9", "parcelNo", 2, "parcelCount", 3)));
        assertThat(packageBox.getBody()).contains("NX-9")
                .isEqualTo(ShipmentPhaseMessage.PARCEL_DELIVERED.body("fr", "NX-9"));
    }

    /** En Colombia el impuesto se paga al recibir: el recordatorio no puede perderse al cambiar de idioma. */
    @Test
    void outForDeliveryKeepsTaxReminderOnlyIfPaidOnReceipt() {
        Map<String, Object> ddu = Map.of("orderNumber", "NX-9", "taxesOnDelivery", true);
        Map<String, Object> ddp = Map.of("orderNumber", "NX-9", "taxesOnDelivery", false);

        assertThat(read("en", notice("ORDER_OUT_FOR_DELIVERY", ddu)).getBody())
                .endsWith(ShipmentPhaseMessage.ddu("en"));
        assertThat(read("en", notice("ORDER_OUT_FOR_DELIVERY", ddp)).getBody())
                .isEqualTo(ShipmentPhaseMessage.OUT_FOR_DELIVERY.body("en", "NX-9"));
    }

    @Test
    void partlyOutForDeliveryIsReadAsPartOfTheOrder() {
        Map<String, Object> partial = Map.of("orderNumber", "NX-9", "taxesOnDelivery", false, "partial", true);

        assertThat(read("it", notice("ORDER_OUT_FOR_DELIVERY", partial)).getBody())
                .isEqualTo(ShipmentPhaseMessage.PARTLY_OUT_FOR_DELIVERY.body("it", "NX-9"));
    }

    @Test
    void anOldNoticeWithoutDataStaysAsStored() {
        assertThat(read("de", notice("ORDER_PAID", null)).getBody()).isEqualTo("Cuerpo guardado");
        assertThat(read("de", notice("ORDER_OUT_FOR_DELIVERY", Map.of("orderNumber", "NX-9"))).getBody())
                .as("no se sabe si llevaba el recordatorio del impuesto").isEqualTo("Cuerpo guardado");
    }

    @Test
    void theMessageWrittenByAnAdministratorIsNotTouched() {
        PlatformNotification message = notice("ADMIN_BROADCAST", Map.of("orderNumber", "NX-9"));

        assertThat(read("de", message)).usingRecursiveComparison().isEqualTo(message);
        assertThat(read("de", notice(null, null)).getTitle()).isEqualTo("Título guardado");
        verifyNoInteractions(names, names);
    }

    @Test
    void productsAndCategoryAreReadTranslatedElseStoredRemains() {
        UUID category = UUID.randomUUID();
        when(names.titlesBySlug(Set.of("a", "b"), "de"))
                .thenReturn(List.<Object[]>of(new Object[]{"a", "Schwarzes Hemd"}, new Object[]{"b", " "}));
        when(names.categoryNames(Set.of(category), "de"))
                .thenReturn(List.<Object[]>of(new Object[]{category, "Kleidung"}));
        Map<String, Object> data = Map.of("groups",
                List.of(Map.of("categoryId", category.toString(), "name", "Ropa", "products",
                        List.of(Map.of("slug", "a", "title", "Camisa negra", "price", "9,99 €"),
                                Map.of("slug", "b", "title", "Gorra")))));

        PlatformNotification readNotice = read("de", notice("NEW_PRODUCTS", data));

        assertThat(readNotice.getTitle()).isEqualTo(NewProductsEmailLabel.TITLE.of("de"));
        assertThat(readNotice.getPayload().toString()).contains("Kleidung", "Schwarzes Hemd", "9,99 €", "Gorra")
                .doesNotContain("Camisa negra", "Ropa");
    }

    /** Un identificador de categoría roto en un aviso viejo no puede dejar al usuario sin bandeja. */
    @Test
    void aMalformedPayloadDoesNotBreakTheInbox() {
        Map<String, Object> data = Map.of("groups", List.of("basura", Map.of("categoryId", "no-es-uuid", "name", "X")));

        assertThat(read("es", notice("VIEWED_PRODUCTS", data)).getPayload().toString()).contains("X");
        assertThat(read("es", notice("VIEWED_PRODUCTS", Map.of("otra", 1))).getPayload()).containsEntry("otra", 1);
        verifyNoInteractions(names);
    }

    /** Una campaña o un aviso de afiliado no se pueden rehacer desde el tipo: por eso guardan sus ocho textos. */
    @Test
    void aNoticeWithEightTextsIsReadInScreenLanguageAndHidesThem() {
        Map<String, Object> data = new HashMap<>(
                LocalizedNotice.withTexts(l -> new NoticeText("Título " + l, "Cuerpo " + l)));
        data.put("promotionId", "p1");

        PlatformNotification readNotice = read("de", notice("PROMOTION_STARTED", data));

        assertThat(readNotice.getTitle()).isEqualTo("Título de");
        assertThat(readNotice.getBody()).isEqualTo("Cuerpo de");
        assertThat(readNotice.getPayload()).as("los otros siete idiomas no viajan a la pantalla")
                .isEqualTo(Map.of("promotionId", "p1"));
    }

    @Test
    void ifStoredTextsLackThatLanguageTheStoredOneRemains() {
        PlatformNotification readNotice = read("de", notice("AFFILIATE_APPLIED", Map.of("textos",
                Map.of("es", Map.of("title", "Hola", "body", "Qué tal"), "de", Map.of("title", "x")))));

        assertThat(readNotice.getTitle()).isEqualTo("Título guardado");
        assertThat(readNotice.getBody()).isEqualTo("Cuerpo guardado");
        assertThat(readNotice.getPayload()).isEmpty();
    }
}
