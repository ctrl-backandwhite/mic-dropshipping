package com.nx036.dropshipping.catalog.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.catalog.api.dto.in.AddProductImageDtoIn;
import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.api.dto.out.BulkResultDtoOut;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase.BulkOutcome;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase.ProductExportBatch;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Exportación e importación masiva del catálogo por NDJSON, y forma de las respuestas en lote.
 *
 * <p>Es el camino que mueve catálogos de miles de productos. Lo que se fija aquí: que la exportación
 * vaya volcando página a página (no puede cargar el catálogo entero en memoria), que termine cuando el
 * caso de uso dice que no queda nada —si no, se quedaría en bucle infinito—, que acote con los MISMOS
 * filtros que la lista del panel, y que una línea corrupta a mitad de un fichero de miles NO aborte la
 * importación entera sino que se cuente como fallida.
 */
class Cov08AdminCatalogControllerTest {

    private CatalogUseCase catalogUseCase;
    private ObjectMapper objectMapper;
    private AdminCatalogController controller;

    @BeforeEach
    void setUp() {
        catalogUseCase = mock(CatalogUseCase.class);
        objectMapper = new ObjectMapper();
        // El espejado entra en el constructor desde que el panel puede devolver imágenes a la cola para
        // que pasen por el compresor. Aquí no se ejerce, pero el controlador lo necesita para construirse.
        controller = new AdminCatalogController(catalogUseCase, objectMapper,
                mock(com.nx036.dropshipping.catalog.infrastructure.integration.storage.ImageMirrorService.class));
    }

    private static BulkProductDtoIn product(String title) {
        BulkProductDtoIn dto = new BulkProductDtoIn();
        dto.setTitleEs(title);
        dto.setCategorySlug("moda-mujer");
        return dto;
    }

    private String export(int batch) throws IOException {
        return export(batch, null);
    }

    /** La misma exportación acotada por certificación: null = todos, true = solo los certificados. */
    private String export(int batch, Boolean verified) throws IOException {
        ResponseEntity<StreamingResponseBody> response = controller.exportProductsNdjson(batch, null, null, verified,
                null, null, null, null, null, null, null, null);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        response.getBody().writeTo(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    /** Una página del volcado con las filas dadas, diciendo si detrás queda alguna más. */
    private static ProductExportBatch batch(boolean hasMore, BulkProductDtoIn... rows) {
        return new ProductExportBatch(List.of(rows), hasMore);
    }

    private static HttpServletRequest body(String ndjson) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST",
                "/api/admin/catalog/products/import/ndjson");
        request.setContent(ndjson.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    // ─────────────────────── exportación NDJSON ───────────────────────

    @Test
    void theExportEmitsOneProductPerLine() throws IOException {
        when(catalogUseCase.exportPage(eq(0), eq(200), any()))
                .thenReturn(batch(false, product("Camiseta"), product("Gorra")));

        String ndjson = export(200);

        assertThat(ndjson.lines()).hasSize(2);
        assertThat(ndjson).contains("\"titleEs\":\"Camiseta\"").contains("\"titleEs\":\"Gorra\"");
    }

    @Test
    void theExportPassesTheCertificationFilterToTheUseCase() throws IOException {
        // Si el filtro se quedara en el controlador, el panel diría «solo certificados» y bajaría todo.
        when(catalogUseCase.exportPage(anyInt(), anyInt(), any())).thenReturn(batch(false, product("Camiseta")));

        String ndjson = export(200, true);

        assertThat(ndjson.lines()).hasSize(1);
        assertThat(dumpedFilter().verified()).isTrue();
    }

    @Test
    void withoutCertificationFilterTheWholeCatalogIsRequested() throws IOException {
        // «Todos» tiene que viajar como nulo y no como false: false son solo los NO certificados.
        when(catalogUseCase.exportPage(anyInt(), anyInt(), any())).thenReturn(batch(false, product("Camiseta")));

        export(200);

        assertThat(dumpedFilter().verified()).isNull();
    }

    /**
     * La exportación acota con LOS MISMOS filtros que la lista del panel.
     *
     * <p>Antes solo conocía fecha y certificación: filtrar la lista a treinta productos y abrir «Exportar»
     * ofrecía los nueve mil del catálogo, y lo que se descargaba no era lo que se estaba mirando.
     */
    @Test
    void theExportIsBoundedByTheSameFiltersAsTheList() throws IOException {
        when(catalogUseCase.exportPage(anyInt(), anyInt(), any())).thenReturn(batch(false));
        UUID category = UUID.randomUUID();

        controller
                .exportProductsNdjson(200, null, null, null, "ACTIVE", category, "bailarinas", BigDecimal.ONE,
                        BigDecimal.TEN, 50, BigDecimal.valueOf(0.4), " cn ")
                .getBody().writeTo(new ByteArrayOutputStream());

        CatalogUseCase.ExportFilter filter = dumpedFilter();
        assertThat(filter.status()).isEqualTo("ACTIVE");
        assertThat(filter.categoryId()).isEqualTo(category);
        assertThat(filter.q()).isEqualTo("bailarinas");
        assertThat(filter.minCost()).isEqualTo(BigDecimal.ONE);
        assertThat(filter.maxCost()).isEqualTo(BigDecimal.TEN);
        assertThat(filter.minSales()).isEqualTo(50);
        assertThat(filter.minTrend()).isEqualTo(BigDecimal.valueOf(0.4));
        // El país se normaliza y viaja: filtrar la lista por país y exportar no puede ofrecer todo el catálogo.
        assertThat(filter.stockCountry()).isEqualTo("CN");
    }

    /** El rango de fechas del panel llega como día ISO y sale como instante; el superior, EXCLUSIVO. */
    @Test
    void theDateRangeIsTranslatedToInstantsWithExclusiveUpperBound() throws IOException {
        when(catalogUseCase.exportPage(anyInt(), anyInt(), any())).thenReturn(batch(false));

        controller.exportProductsNdjson(200, "2026-08-17", "2026-09-17", null, null, null, null, null, null, null, null,
                null).getBody().writeTo(new ByteArrayOutputStream());

        CatalogUseCase.ExportFilter filter = dumpedFilter();
        assertThat(filter.createdFrom()).isEqualTo(Instant.parse("2026-08-17T00:00:00Z"));
        assertThat(filter.createdTo()).isEqualTo(Instant.parse("2026-09-18T00:00:00Z"));
    }

    @Test
    void theExportKeepsChainingPagesUntilNoneIsLeft() throws IOException {
        // Es lo que permite exportar catálogos enteros con memoria acotada: se vuelca página a página y se
        // sigue mientras el caso de uso diga que detrás queda algo.
        when(catalogUseCase.exportPage(eq(0), eq(2), any())).thenReturn(batch(true, product("A"), product("B")));
        when(catalogUseCase.exportPage(eq(1), eq(2), any())).thenReturn(batch(false, product("C")));

        assertThat(export(2).lines()).hasSize(3);

        verify(catalogUseCase).exportPage(eq(0), eq(2), any());
        verify(catalogUseCase).exportPage(eq(1), eq(2), any());
    }

    @Test
    void theExportEndsWhenTheUseCaseSaysNothingIsLeft() throws IOException {
        // Sin esa condición el bucle pediría páginas vacías para siempre.
        when(catalogUseCase.exportPage(anyInt(), eq(5), any())).thenReturn(batch(false, product("Único")));

        export(5);

        verify(catalogUseCase, times(1)).exportPage(anyInt(), anyInt(), any());
    }

    @Test
    void anEmptyCatalogProducesAnEmptyExport() throws IOException {
        when(catalogUseCase.exportPage(anyInt(), anyInt(), any())).thenReturn(batch(false));

        assertThat(export(200)).isEmpty();
    }

    @Test
    void theBatchSizeIsBoundedToAReasonableRange() throws IOException {
        // Un 0 dejaría el bucle sin avanzar y un valor enorme se comería la memoria que precisamente se
        // quiere acotar.
        when(catalogUseCase.exportPage(anyInt(), anyInt(), any())).thenReturn(batch(false));

        export(0);
        export(999_999);

        ArgumentCaptor<Integer> sizes = ArgumentCaptor.forClass(Integer.class);
        verify(catalogUseCase, times(2)).exportPage(anyInt(), sizes.capture(), any());
        assertThat(sizes.getAllValues()).containsExactly(1, 1000);
    }

    @Test
    void theExportIsServedAsNdjsonDownload() {
        ResponseEntity<StreamingResponseBody> response = controller.exportProductsNdjson(200, null, null, null, null,
                null, null, null, null, null, null, null);

        assertThat(response.getHeaders().getContentType()).hasToString("application/x-ndjson");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).contains("attachment")
                .contains("products-export.ndjson");
    }

    /** El filtro con el que el controlador acabó pidiendo el volcado. */
    private CatalogUseCase.ExportFilter dumpedFilter() {
        ArgumentCaptor<CatalogUseCase.ExportFilter> captor = ArgumentCaptor.forClass(CatalogUseCase.ExportFilter.class);
        verify(catalogUseCase, atLeastOnce()).exportPage(anyInt(), anyInt(), captor.capture());
        return captor.getValue();
    }

    // ─────────────────────── importación NDJSON ───────────────────────

    @Test
    void theImportSendsRowsInBatchesOfTheRequestedSize() {
        when(catalogUseCase.bulkCreateProducts(anyList())).thenReturn(new BulkResultDtoOut(2, 0, List.of()));
        String ndjson = "{\"titleEs\":\"A\"}\n{\"titleEs\":\"B\"}\n{\"titleEs\":\"C\"}\n";

        BulkResultDtoOut result = controller.importProductsNdjson(body(ndjson), 2).getBody();

        // Dos llamadas: el lote completo de 2 y el resto de 1. Si el resto no se vaciara al final, la
        // última fila del fichero se perdería en silencio.
        verify(catalogUseCase, times(2)).bulkCreateProducts(anyList());
        assertThat(result.getCreated()).isEqualTo(4);
    }

    @Test
    void aCorruptLineDoesNotAbortTheWholeImport() {
        // Un fichero de miles de líneas no puede perderse por una sola mal formada: se cuenta como
        // fallida, se anota el motivo y se sigue.
        when(catalogUseCase.bulkCreateProducts(anyList())).thenReturn(new BulkResultDtoOut(2, 0, List.of()));
        String ndjson = "{\"titleEs\":\"A\"}\nesto no es json\n{\"titleEs\":\"B\"}\n";

        BulkResultDtoOut result = controller.importProductsNdjson(body(ndjson), 200).getBody();

        assertThat(result.getCreated()).isEqualTo(2);
        assertThat(result.getFailed()).isEqualTo(1);
        assertThat(result.getErrors()).hasSize(1);
        assertThat(result.getErrors().get(0)).startsWith("parse:");
    }

    @Test
    void blankLinesAreIgnoredWithoutCountingAsError() {
        when(catalogUseCase.bulkCreateProducts(anyList())).thenReturn(new BulkResultDtoOut(1, 0, List.of()));
        String ndjson = "\n   \n{\"titleEs\":\"A\"}\n\n";

        BulkResultDtoOut result = controller.importProductsNdjson(body(ndjson), 200).getBody();

        assertThat(result.getFailed()).isZero();
        verify(catalogUseCase, times(1)).bulkCreateProducts(anyList());
    }

    @Test
    void anImportWithoutRowsDoesNotCallTheUseCase() {
        BulkResultDtoOut result = controller.importProductsNdjson(body(""), 200).getBody();

        assertThat(result.getCreated()).isZero();
        assertThat(result.getFailed()).isZero();
        verify(catalogUseCase, never()).bulkCreateProducts(anyList());
    }

    @Test
    void theErrorListIsCappedEvenWithThousandsOfBadLines() {
        // Devolver un error por cada línea de un fichero corrupto de 100.000 filas tumbaría la respuesta.
        StringBuilder ndjson = new StringBuilder();
        for (int i = 0; i < 250; i++) {
            ndjson.append("linea corrupta ").append(i).append('\n');
        }

        BulkResultDtoOut result = controller.importProductsNdjson(body(ndjson.toString()), 200).getBody();

        assertThat(result.getFailed()).isEqualTo(250);
        assertThat(result.getErrors()).hasSize(100);
    }

    @Test
    void errorsOfEachBatchAccumulateInTheFinalResult() {
        when(catalogUseCase.bulkCreateProducts(anyList()))
                .thenReturn(new BulkResultDtoOut(1, 1, List.of("fila 2: categoría desconocida")));
        String ndjson = "{\"titleEs\":\"A\"}\n{\"titleEs\":\"B\"}\n";

        BulkResultDtoOut result = controller.importProductsNdjson(body(ndjson), 1).getBody();

        assertThat(result.getCreated()).isEqualTo(2);
        assertThat(result.getFailed()).isEqualTo(2);
        assertThat(result.getErrors()).hasSize(2);
    }

    @Test
    void aBatchWithoutErrorDetailDoesNotBreakTheTotal() {
        when(catalogUseCase.bulkCreateProducts(anyList())).thenReturn(new BulkResultDtoOut(1, 0, null));

        BulkResultDtoOut result = controller.importProductsNdjson(body("{\"titleEs\":\"A\"}\n"), 200).getBody();

        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getErrors()).isEmpty();
    }

    @Test
    void ifTheBodyCannotBeReadItIsReportedInsteadOfAHalfDoneImport() throws IOException {
        HttpServletRequest broken = mock(HttpServletRequest.class);
        when(broken.getInputStream()).thenThrow(new IOException("conexión cortada"));

        assertThatThrownBy(() -> controller.importProductsNdjson(broken, 200)).isInstanceOf(BusinessException.class);
    }

    // ─────────────────────── respuestas en lote ───────────────────────

    @Test
    void bulkDeletionReportsTheDeletedOnesAndEachFailureSeparately() {
        // Los lotes no se paran ante el primer error: un producto con pedidos no puede impedir borrar
        // los demás de la selección, pero el motivo tiene que llegar al panel.
        List<UUID> ids = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        when(catalogUseCase.bulkDeleteProducts(ids))
                .thenReturn(new BulkOutcome(2, List.of("El producto X tiene pedidos")));

        Map<String, Object> body = controller.bulkDeleteProducts(ids).getBody();

        assertThat(body).containsEntry("deleted", 2).containsEntry("failed", 1);
        assertThat((List<?>) body.get("errors")).hasSize(1);
    }

    @Test
    void bulkStatusChangeReturnsTheCountAndReasons() {
        List<UUID> ids = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(catalogUseCase.bulkUpdateStatus(ids, "PAUSED")).thenReturn(new BulkOutcome(1, List.of("no existe")));

        Map<String, Object> body = controller
                .bulkProductStatus(new AdminCatalogController.BulkStatusRequest(ids, "PAUSED")).getBody();

        assertThat(body).containsEntry("succeeded", 1).containsEntry("failed", 1);
    }

    @Test
    void theExportCountIsReturnedUnderTheCountKey() {
        when(catalogUseCase.countProducts(any())).thenReturn(1363L);

        assertThat(controller.exportCount(null, null, null, null, null, null, null, null, null, null, null).getBody())
                .containsEntry("count", 1363L);
    }

    // ─────────────────────── códigos de respuesta ───────────────────────

    @Test
    void operationsWithoutBodyRespondWithNoContent() {
        UUID id = UUID.randomUUID();

        assertThat(controller.deleteProduct(id).getStatusCode().value()).isEqualTo(204);
        assertThat(controller.deleteVariant(id).getStatusCode().value()).isEqualTo(204);
        assertThat(controller.deleteProductImage(id).getStatusCode().value()).isEqualTo(204);
        assertThat(controller.deleteProductVideo(id).getStatusCode().value()).isEqualTo(204);
        assertThat(controller.deleteVariantValue(id).getStatusCode().value()).isEqualTo(204);
        assertThat(controller.deletePriceTier(id, 10).getStatusCode().value()).isEqualTo(204);
        assertThat(controller.deleteCategory1688Mapping(id).getStatusCode().value()).isEqualTo(204);
        assertThat(controller.deleteCategoryAttributeSchema(id).getStatusCode().value()).isEqualTo(204);
        verify(catalogUseCase).deletePriceTier(id, 10);
    }

    @Test
    void addingAnImageReturnsCreated() {
        // 201 y no 200: el panel encadena la subida con la recarga de la galería según el código.
        UUID productId = UUID.randomUUID();

        assertThat(controller.addProductImage(productId, new AddProductImageDtoIn("http://cdn/a.jpg", "GALLERY"))
                .getStatusCode().value()).isEqualTo(201);
        verify(catalogUseCase).addProductImage(productId, "http://cdn/a.jpg", "GALLERY");
    }

    // ─────────────────────── edición puntual desde el panel ───────────────────────

    @Test
    void the1688CategoryMappingConvertsTheReceivedIdentifier() {
        UUID categoryId = UUID.randomUUID();
        Map<String, String> body = Map.of("categoryId", categoryId.toString(), "external1688Id", "1688-77",
                "external1688Name", "女装");

        controller.upsertCategory1688Mapping(body);

        verify(catalogUseCase).upsertCategory1688Mapping("1688-77", "女装", categoryId);
    }

    @Test
    void theAttributeSchemaTakesDefaultsWhenThePanelDoesNotSendThem() {
        // "required" ausente = no obligatorio, y sin posición el atributo va el primero: son los valores
        // que evitan que un alta incompleta deje el esquema en un estado imposible.
        UUID categoryId = UUID.randomUUID();
        Map<String, Object> body = new HashMap<>();
        body.put("attrKey", "material");
        body.put("label", "Material");

        controller.upsertCategoryAttributeSchema(categoryId, body);

        verify(catalogUseCase).upsertCategoryAttributeSchema(categoryId, "material", "Material", false, 0);
    }

    @Test
    void theAttributeSchemaAcceptsThePositionAsNumber() {
        UUID categoryId = UUID.randomUUID();
        Map<String, Object> body = new HashMap<>();
        body.put("attrKey", "material");
        body.put("label", "Material");
        body.put("required", Boolean.TRUE);
        body.put("position", 3);

        controller.upsertCategoryAttributeSchema(categoryId, body);

        verify(catalogUseCase).upsertCategoryAttributeSchema(categoryId, "material", "Material", true, 3);
    }

    // ─────────────────────── DROP-158: recargo fijo por producto (30-ago-2026) ───────────────────────

    /** Sin filtro (ni productIds ni categoryId) → update masivo para todo el catálogo. */
    @Test
    void theUnfilteredSurchargeAppliesToTheWholeCatalog() {
        com.nx036.dropshipping.catalog.api.dto.in.AdminSurchargeBulkDtoIn req = new com.nx036.dropshipping.catalog.api.dto.in.AdminSurchargeBulkDtoIn(
                new java.math.BigDecimal("2.00"), null, null);
        when(catalogUseCase.bulkUpdateSurcharge(null, null, new java.math.BigDecimal("2.00"))).thenReturn(1234);

        ResponseEntity<Map<String, Object>> r = controller.bulkUpdateSurcharge(req);

        assertThat(r.getBody()).isEqualTo(Map.of("updated", 1234));
        verify(catalogUseCase).bulkUpdateSurcharge(null, null, new java.math.BigDecimal("2.00"));
    }

    /** Con categoryId → update masivo solo de esa categoría. */
    @Test
    void theCategorySurchargeOnlyTouchesProductsOfThatCategory() {
        UUID cat = UUID.randomUUID();
        com.nx036.dropshipping.catalog.api.dto.in.AdminSurchargeBulkDtoIn req = new com.nx036.dropshipping.catalog.api.dto.in.AdminSurchargeBulkDtoIn(
                new java.math.BigDecimal("5.00"), null, cat);
        when(catalogUseCase.bulkUpdateSurcharge(null, cat, new java.math.BigDecimal("5.00"))).thenReturn(42);

        controller.bulkUpdateSurcharge(req);

        verify(catalogUseCase).bulkUpdateSurcharge(null, cat, new java.math.BigDecimal("5.00"));
    }

    /** Con productIds → update solo de esos productos (manda sobre categoryId). */
    @Test
    void theProductListSurchargeTakesPrecedenceOverCategory() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        com.nx036.dropshipping.catalog.api.dto.in.AdminSurchargeBulkDtoIn req = new com.nx036.dropshipping.catalog.api.dto.in.AdminSurchargeBulkDtoIn(
                new java.math.BigDecimal("3.00"), List.of(a, b), UUID.randomUUID());
        when(catalogUseCase.bulkUpdateSurcharge(List.of(a, b), req.getCategoryId(), new java.math.BigDecimal("3.00")))
                .thenReturn(2);

        ResponseEntity<Map<String, Object>> r = controller.bulkUpdateSurcharge(req);

        assertThat(r.getBody()).isEqualTo(Map.of("updated", 2));
        verify(catalogUseCase).bulkUpdateSurcharge(List.of(a, b), req.getCategoryId(),
                new java.math.BigDecimal("3.00"));
    }
}
