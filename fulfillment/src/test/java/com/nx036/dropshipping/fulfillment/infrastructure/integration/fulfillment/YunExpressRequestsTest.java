package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.YunExpressRequests;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Serialización de los cuerpos que se envían a YunExpress.
 *
 * <p>Estos payloads se construían como mapas: un nombre de campo mal escrito no fallaba hasta que el
 * transportista rechazaba la guía. Aquí se fija el JSON exacto que la API acepta —el mismo con el que se
 * creó la guía real YT2621101299000001 contra el sandbox— para que un cambio de nombres se detecte aquí.
 */
class YunExpressRequestsTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void shipmentCreationSerializesTheNamesTheApiExpects() throws IOException {
        YunExpressRequests.CreateShipment req = new YunExpressRequests.CreateShipment("BPA", "NX-TEST-0001", "KG", "CM",
                "W", "PDF",
                List.of(new YunExpressRequests.Parcel(new BigDecimal("0.500"), new BigDecimal("32.0"),
                        new BigDecimal("24.0"), new BigDecimal("5.0"))),
                new YunExpressRequests.Receiver("Ana", "Lopez", "ES", "Zaragoza", "Zaragoza", List.of("Calle Mayor 1"),
                        "50001", "+34600000000", "test@example.com"),
                List.of(new YunExpressRequests.DeclarationLine("Cotton T-shirt", "棉T恤", 1, new BigDecimal("12.5"),
                        new BigDecimal("0.3"), "USD", "6109100000", "Cotton", "Daily wear", "https://example.com/p/1",
                        "SKU-1", "NX036-1000019252366-6115376535433", "1688-1000019252366-6115376535433", null)),
                null, List.of(new YunExpressRequests.ExtraService("V1", "云途预缴")));

        String json = mapper.writeValueAsString(req);

        assertThat(json).contains("\"product_code\":\"BPA\"").contains("\"customer_order_number\":\"NX-TEST-0001\"")
                .contains("\"weight_unit\":\"KG\"").contains("\"size_unit\":\"CM\"").contains("\"label_type\":\"PDF\"")
                .contains("\"country_code\":\"ES\"").contains("\"address_lines\":[\"Calle Mayor 1\"]")
                .contains("\"postal_code\":\"50001\"").contains("\"name_local\":\"棉T恤\"")
                .contains("\"hs_code\":\"6109100000\"").contains("\"sku_code\":\"SKU-1\"")
                .contains("\"mpid\":\"NX036-1000019252366-6115376535433\"")
                .contains("\"nspid\":\"1688-1000019252366-6115376535433\"");
    }

    @Test
    void emptyPidsAreOmittedNotSentAsEmptyString() throws IOException {
        // Un spid "" o null no debe viajar: YunExpress lo trataría como un identificador de relleno.
        YunExpressRequests.DeclarationLine linea = new YunExpressRequests.DeclarationLine("Watch", "手表", 1,
                new BigDecimal("12.5"), new BigDecimal("0.3"), "USD", "9102190000", null, null, "", "SKU-1", "NX036-1",
                "", null);

        String json = mapper.writeValueAsString(linea);

        assertThat(json).contains("\"mpid\":\"NX036-1\"").doesNotContain("nspid").doesNotContain("spid\"");
    }

    @Test
    void multiplePidsAreSeparatedByASCIIComma() throws IOException {
        YunExpressRequests.DeclarationLine linea = new YunExpressRequests.DeclarationLine("Watch", "手表", 2,
                new BigDecimal("12.5"), new BigDecimal("0.3"), "USD", "9102190000", null, null, null, "SKU-1",
                "NX036-1,NX036-2", "1688-1,1688-2", "4006381333931");

        assertThat(mapper.writeValueAsString(linea)).contains("\"mpid\":\"NX036-1,NX036-2\"")
                .contains("\"nspid\":\"1688-1,1688-2\"").contains("\"spid\":\"4006381333931\"");
    }

    @Test
    void theArchivedDeclarationCopyCarriesThePidsAndSalesUrl() {
        YunExpressRequests.DeclarationLine linea = new YunExpressRequests.DeclarationLine("Watch", "手表", 1,
                new BigDecimal("12.5"), new BigDecimal("0.3"), "USD", "9102190000", null, null,
                "https://nx036.com/catalog/reloj", "SKU-1", "NX036-1", "1688-1", "4006381333931");
        YunExpressRequests.Receiver receptor = new YunExpressRequests.Receiver("Ana", "Lopez", "ES", "Zaragoza",
                "Zaragoza", List.of("Calle Mayor 1"), "50001", "+34600000000", "a@b.c");

        FulfillmentProvider.DeclaredLine archived = YunExpressFulfillmentService.declaredCopy(receptor, List.of(linea))
                .lines().get(0);

        assertThat(archived.mpid()).isEqualTo("NX036-1");
        assertThat(archived.nspid()).isEqualTo("1688-1");
        assertThat(archived.spid()).isEqualTo("4006381333931");
        assertThat(archived.salesUrl()).isEqualTo("https://nx036.com/catalog/reloj");
    }

    @Test
    void withoutIossTheCustomsBlockIsNotSent() throws IOException {
        // Por encima del umbral de minimis el régimen IOSS no aplica: mandarlo vacío hace que la aduana
        // rechace la liquidación, así que el campo no debe aparecer en el JSON.
        YunExpressRequests.CreateShipment req = new YunExpressRequests.CreateShipment("BPA", "NX-1", "KG", "CM", "W",
                "PDF", List.of(), null, List.of(), null, null);

        assertThat(mapper.writeValueAsString(req)).doesNotContain("customs_number");
    }

    @Test
    void vatPrepaymentTravelsWithTheNamesTheApiExpects() throws IOException {
        YunExpressRequests.CreateShipment req = new YunExpressRequests.CreateShipment("BPA", "NX-1", "KG", "CM", "W",
                "PDF", List.of(), null, List.of(), null, List.of(new YunExpressRequests.ExtraService("V1", "云途预缴")));

        String json = mapper.writeValueAsString(req);

        assertThat(json).contains("\"extra_services\"").contains("\"extra_code\":\"V1\"")
                .contains("\"extra_value\":\"云途预缴\"");
    }

    @Test
    void withoutPrepaymentServiceTheFieldDoesNotAppear() throws IOException {
        // Mandar `extra_services: []` no es lo mismo que no mandarlo: hay validaciones del transportista
        // que rechazan el array vacío.
        YunExpressRequests.CreateShipment req = new YunExpressRequests.CreateShipment("BPA", "NX-1", "KG", "CM", "W",
                "PDF", List.of(), null, List.of(), null, null);

        assertThat(mapper.writeValueAsString(req)).doesNotContain("extra_services");
    }

    @Test
    void theFullWaybillSerializesSenderPlatformPaymentAndOrderNumbers() throws IOException {
        YunExpressRequests.CreateShipment req = new YunExpressRequests.CreateShipment("BPA", "NX-1", "KG", "CM", "W",
                "PDF", List.of(), null, List.of(), null, null,
                new YunExpressRequests.Sender("NX036 LLC", "", "NX036 LLC", "US", "WY", "Sheridan",
                        List.of("30 N Gould St, Ste R"), "82801", "", "support@nx036.com"),
                new YunExpressRequests.Platform("NX036", "support@nx036.com", "https://nx036.com", "W"),
                new YunExpressRequests.Payment("Stripe", "pi_123"), new YunExpressRequests.OrderNumbers("NX-1"));

        String json = mapper.writeValueAsString(req);

        assertThat(json).contains("\"sender\":{").contains("\"first_name\":\"NX036 LLC\"")
                .contains("\"company\":\"NX036 LLC\"").contains("\"country_code\":\"US\"")
                .contains("\"province\":\"WY\"").contains("\"city\":\"Sheridan\"")
                .contains("\"address_lines\":[\"30 N Gould St, Ste R\"]").contains("\"postal_code\":\"82801\"")
                .contains("\"platform\":{").contains("\"platform_name\":\"NX036\"")
                .contains("\"sale_platform_url\":\"https://nx036.com\"").contains("\"goods_type\":\"W\"")
                .contains("\"payment\":{").contains("\"pay_platform\":\"Stripe\"")
                .contains("\"pay_transaction\":\"pi_123\"").contains("\"order_numbers\":{")
                .contains("\"platform_order_number\":\"NX-1\"");
        // Lo vacio no viaja: ni el apellido ni el telefono del remitente.
        assertThat(json).doesNotContain("last_name").doesNotContain("phone_number");
    }

    @Test
    void withoutSenderOrPaymentTheObjectsDoNotAppear() throws IOException {
        YunExpressRequests.CreateShipment req = new YunExpressRequests.CreateShipment("BPA", "NX-1", "KG", "CM", "W",
                "PDF", List.of(), null, List.of(), null, null);

        assertThat(mapper.writeValueAsString(req)).doesNotContain("sender").doesNotContain("platform")
                .doesNotContain("payment").doesNotContain("order_numbers");
    }

    @Test
    void theRecipientHasAHouseNumberOnlyIfThereIsOne() throws IOException {
        YunExpressRequests.Receiver withIt = new YunExpressRequests.Receiver("Ana", "Lopez", "ES", "Z", "Zaragoza",
                List.of("Calle Mayor 12"), "50001", "+34600000000", "a@b.c", "12");
        YunExpressRequests.Receiver sin = new YunExpressRequests.Receiver("Ana", "Lopez", "ES", "Z", "Zaragoza",
                List.of("Calle Mayor"), "50001", "+34600000000", "a@b.c", "");

        assertThat(mapper.writeValueAsString(withIt)).contains("\"house_number\":\"12\"");
        assertThat(mapper.writeValueAsString(sin)).doesNotContain("house_number");
    }

    @Test
    void theDeclarationLineHasBrandOriginManufacturerAndSalePrice() throws IOException {
        YunExpressRequests.DeclarationLine linea = new YunExpressRequests.DeclarationLine("Watch", "手表", 1,
                new BigDecimal("12.5"), new BigDecimal("0.3"), "USD", "6109100000", null, null, null, "SKU-1", null,
                null, null, "Unbranded", "Black / M", "Yiwu Co", "CN", "K", new BigDecimal("12.5"), "CN");

        String json = mapper.writeValueAsString(linea);

        assertThat(json).contains("\"brand\":\"Unbranded\"").contains("\"spec\":\"Black / M\"")
                .contains("\"manufacturer_name\":\"Yiwu Co\"").contains("\"manufacturer_country\":\"CN\"")
                .contains("\"fabric_creation_method\":\"K\"").contains("\"selling_price\":12.5")
                .contains("\"origin_country\":\"CN\"");
    }

    @Test
    void aLineWithoutBrandOrOriginDoesNotSendThem() throws IOException {
        YunExpressRequests.DeclarationLine linea = new YunExpressRequests.DeclarationLine("Watch", "手表", 1,
                new BigDecimal("12.5"), new BigDecimal("0.3"), "USD", "9102190000", null, null, null, "SKU-1", null,
                null, null);

        assertThat(mapper.writeValueAsString(linea)).doesNotContain("brand").doesNotContain("origin_country")
                .doesNotContain("manufacturer").doesNotContain("selling_price").doesNotContain("spec\"")
                .doesNotContain("fabric");
    }

    @Test
    void aParcelWithoutDimensionsDeclaresOnlyTheWeight() throws IOException {
        YunExpressRequests.Parcel parcel = new YunExpressRequests.Parcel(new BigDecimal("1.000"), null, null, null);

        String json = mapper.writeValueAsString(parcel);

        assertThat(json).contains("\"weight\":1.000").doesNotContain("length").doesNotContain("width");
    }

    @Test
    void subscriptionAndCancellationUseTheirFieldNames() throws IOException {
        assertThat(mapper.writeValueAsString(
                new YunExpressRequests.SubscribeTracking(List.of("YT2621101299000012"), "A", List.of("Y"))))
                .contains("\"waybill_numbers\":[\"YT2621101299000012\"]").contains("\"subscribe_type\":\"A\"")
                .contains("\"query_type\":[\"Y\"]");
        assertThat(mapper.writeValueAsString(new YunExpressRequests.CancelShipment("YT1")))
                .isEqualTo("{\"waybill_number\":\"YT1\"}");
    }
}
