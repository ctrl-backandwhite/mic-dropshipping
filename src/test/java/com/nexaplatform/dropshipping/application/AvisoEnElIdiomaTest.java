package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.AvisoEnElIdioma;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase.TextoDeAviso;
import com.nexaplatform.dropshipping.domain.enums.NewProductsEmailLabel;
import com.nexaplatform.dropshipping.domain.enums.OrderEmailLabel;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhaseMessage;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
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
class AvisoEnElIdiomaTest {

    private final ProductRepository productos = mock(ProductRepository.class);
    private final CategoryRepository categorias = mock(CategoryRepository.class);
    private final AvisoEnElIdioma avisos = new AvisoEnElIdioma(productos, categorias);

    private static PlatformNotification aviso(String tipo, Map<String, Object> datos) {
        return PlatformNotification.builder().id(UUID.randomUUID()).eventType(tipo).title("Título guardado")
                .body("Cuerpo guardado").payload(datos).build();
    }

    private PlatformNotification lee(String lang, PlatformNotification aviso) {
        return avisos.en(lang, List.of(aviso)).getFirst();
    }

    @ParameterizedTest
    @ValueSource(strings = {"es", "en", "pt", "zh", "de", "fr", "it", "nl"})
    void elPagoConfirmadoSeLeeEnCadaIdioma(String lang) {
        PlatformNotification leido = lee(lang, aviso("ORDER_PAID", Map.of("orderNumber", "NX-9")));

        assertThat(leido.getTitle()).isEqualTo(OrderEmailLabel.PAID_TITLE.of(lang));
        assertThat(leido.getBody()).isEqualTo(OrderEmailLabel.PAID_BODY.of(lang, "NX-9")).contains("NX-9");
    }

    @Test
    void elReembolsoYElPaqueteEntregadoTambien() {
        assertThat(lee("fr", aviso("ORDER_REFUNDED", Map.of("orderNumber", "NX-9"))).getTitle())
                .isEqualTo(OrderEmailLabel.REFUNDED_TITLE.of("fr"));
        PlatformNotification paquete = lee("fr",
                aviso("ORDER_PARCEL_DELIVERED", Map.of("orderNumber", "NX-9", "parcelNo", 2, "parcelCount", 3)));
        assertThat(paquete.getBody()).contains("NX-9").endsWith("Colis 2 sur 3");
    }

    /** En Colombia el impuesto se paga al recibir: el recordatorio no puede perderse al cambiar de idioma. */
    @Test
    void enRepartoConservaElRecordatorioDelImpuestoSoloSiSePagaAlRecibir() {
        Map<String, Object> ddu = Map.of("orderNumber", "NX-9", "taxesOnDelivery", true);
        Map<String, Object> ddp = Map.of("orderNumber", "NX-9", "taxesOnDelivery", false);

        assertThat(lee("en", aviso("ORDER_OUT_FOR_DELIVERY", ddu)).getBody()).endsWith(ShipmentPhaseMessage.ddu("en"));
        assertThat(lee("en", aviso("ORDER_OUT_FOR_DELIVERY", ddp)).getBody())
                .isEqualTo(ShipmentPhaseMessage.OUT_FOR_DELIVERY.body("en", "NX-9"));
    }

    @Test
    void unAvisoAntiguoSinLosDatosSeQuedaComoSeGuardo() {
        assertThat(lee("de", aviso("ORDER_PAID", null)).getBody()).isEqualTo("Cuerpo guardado");
        assertThat(lee("de", aviso("ORDER_OUT_FOR_DELIVERY", Map.of("orderNumber", "NX-9"))).getBody())
                .as("no se sabe si llevaba el recordatorio del impuesto").isEqualTo("Cuerpo guardado");
        assertThat(lee("de", aviso("ORDER_PARCEL_DELIVERED", Map.of("orderNumber", "NX-9"))).getBody())
                .isEqualTo("Cuerpo guardado");
    }

    @Test
    void elMensajeQueEscribeUnAdministradorNoSeToca() {
        PlatformNotification mensaje = aviso("ADMIN_BROADCAST", Map.of("orderNumber", "NX-9"));

        assertThat(lee("de", mensaje)).usingRecursiveComparison().isEqualTo(mensaje);
        assertThat(lee("de", aviso(null, null)).getTitle()).isEqualTo("Título guardado");
        verifyNoInteractions(productos, categorias);
    }

    @Test
    void losProductosYSuCategoriaSeLeenTraducidosYSinTraduccionQuedaElGuardado() {
        UUID categoria = UUID.randomUUID();
        when(productos.titulosPorSlug(Set.of("a", "b"), "de"))
                .thenReturn(List.<Object[]>of(new Object[]{"a", "Schwarzes Hemd"}, new Object[]{"b", " "}));
        when(categorias.nombresPorId(Set.of(categoria), "de"))
                .thenReturn(List.<Object[]>of(new Object[]{categoria, "Kleidung"}));
        Map<String, Object> datos = Map.of("groups",
                List.of(Map.of("categoryId", categoria.toString(), "name", "Ropa", "products",
                        List.of(Map.of("slug", "a", "title", "Camisa negra", "price", "9,99 €"),
                                Map.of("slug", "b", "title", "Gorra")))));

        PlatformNotification leido = lee("de", aviso("NEW_PRODUCTS", datos));

        assertThat(leido.getTitle()).isEqualTo(NewProductsEmailLabel.TITLE.of("de"));
        assertThat(leido.getPayload().toString()).contains("Kleidung", "Schwarzes Hemd", "9,99 €", "Gorra")
                .doesNotContain("Camisa negra", "Ropa");
    }

    /** Un identificador de categoría roto en un aviso viejo no puede dejar al usuario sin bandeja. */
    @Test
    void unPayloadMalFormadoNoTumbaLaBandeja() {
        Map<String, Object> datos = Map.of("groups",
                List.of("basura", Map.of("categoryId", "no-es-uuid", "name", "X")));

        assertThat(lee("es", aviso("VIEWED_PRODUCTS", datos)).getPayload().toString()).contains("X");
        assertThat(lee("es", aviso("VIEWED_PRODUCTS", Map.of("otra", 1))).getPayload()).containsEntry("otra", 1);
        verifyNoInteractions(categorias);
    }

    /** Una campaña o un aviso de afiliado no se pueden rehacer desde el tipo: por eso guardan sus ocho textos. */
    @Test
    void elAvisoQueGuardaSusOchoTextosSeLeeEnElDeLaPantallaYNoLosEntrega() {
        Map<String, Object> datos = new HashMap<>(
                AvisoEnElIdioma.conTextos(l -> new TextoDeAviso("Título " + l, "Cuerpo " + l)));
        datos.put("promotionId", "p1");

        PlatformNotification leido = lee("de", aviso("PROMOTION_STARTED", datos));

        assertThat(leido.getTitle()).isEqualTo("Título de");
        assertThat(leido.getBody()).isEqualTo("Cuerpo de");
        assertThat(leido.getPayload()).as("los otros siete idiomas no viajan a la pantalla")
                .isEqualTo(Map.of("promotionId", "p1"));
    }

    @Test
    void siLosTextosGuardadosNoTraenEseIdiomaQuedaElGuardado() {
        PlatformNotification leido = lee("de", aviso("AFFILIATE_APPLIED", Map.of("textos",
                Map.of("es", Map.of("title", "Hola", "body", "Qué tal"), "de", Map.of("title", "x")))));

        assertThat(leido.getTitle()).isEqualTo("Título guardado");
        assertThat(leido.getBody()).isEqualTo("Cuerpo guardado");
        assertThat(leido.getPayload()).isEmpty();
    }
}
