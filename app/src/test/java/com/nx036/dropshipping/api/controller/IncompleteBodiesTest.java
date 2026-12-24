package com.nx036.dropshipping.api.controller;

import com.nx036.dropshipping.api.exception.GlobalExceptionHandler;
import com.nx036.dropshipping.catalog.api.controller.AdminCatalogController;
import com.nx036.dropshipping.catalog.api.controller.AdminSupplierController;
import com.nx036.dropshipping.customs.api.controller.AdminCountryRegionController;
import com.nx036.dropshipping.customs.api.controller.AdminCountryTaxController;
import com.nx036.dropshipping.extras.api.controller.AcademyController;
import com.nx036.dropshipping.identity.api.controller.AdminUsersListController;
import com.nx036.dropshipping.messaging.api.controller.AdminLegalController;
import com.nx036.dropshipping.messaging.api.controller.CampaignUnsubscribeController;
import com.nx036.dropshipping.pricing.api.controller.AdminPromotionController;
import com.nx036.dropshipping.storefront.api.controller.StorefrontCatalogController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Un cuerpo incompleto es culpa de quien llama: 400, nunca un 500.
 *
 * <p>Lo encontró el barrido de toda la API del 22-dic-2026. Dos causas: datos sin regla que acababan en un nulo, y
 * reglas escritas en el cuerpo ({@code @NotBlank}, {@code @Pattern}…) que nadie comprobaba porque faltaba
 * {@code @Valid}. Con lo segundo se podía publicar un texto legal sin versión o guardar un impuesto del 1.000 %.
 */
class IncompleteBodiesTest {

    private static final String ID = "00000000-0000-0000-0000-000000000000";

    private MockMvc api;

    @BeforeEach
    void mountTheControllers() throws ReflectiveOperationException {
        Object[] controllers = Stream
                .of(StorefrontCatalogController.class, AcademyController.class, AdminUsersListController.class,
                        AdminSupplierController.class, AdminCatalogController.class, AdminLegalController.class,
                        AdminCountryTaxController.class, AdminCountryRegionController.class,
                        AdminPromotionController.class, CampaignUnsubscribeController.class)
                .map(IncompleteBodiesTest::withMocks).toArray();
        api = MockMvcBuilders.standaloneSetup(controllers).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    /** El controlador con cada dependencia simulada: aquí solo importa lo que ocurre antes de llegar a ellas. */
    private static Object withMocks(Class<?> kind) {
        try {
            Constructor<?> constructor = kind.getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            return constructor.newInstance(Arrays.stream(constructor.getParameterTypes())
                    .map(t -> t.isPrimitive() || t == String.class ? null : Mockito.mock(t)).toArray());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(kind.getSimpleName(), e);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"POST|/api/catalog/shipping/quote|{}",
            "POST|/api/catalog/products/import-url|{}", "POST|/api/me/mentors/bookings|{}",
            "PUT|/api/admin/users/bulk-role|{}", "PUT|/api/admin/catalog/suppliers/bulk-verify|{}",
            "POST|/api/admin/catalog/category-1688-mappings|{}", "PUT|/api/admin/tax-rates/ES|{}",
            "PUT|/api/admin/regions/ES/MD|{}", "PUT|/api/admin/legal/terms/es|{}", "POST|/api/admin/legal/publish|{}",
            "POST|/api/admin/legal/publish|{\"version\":\"mañana\"}",
            "PUT|/api/admin/tax-rates/ES|{\"label\":\"IVA\",\"rateBps\":100000,\"active\":true}"})
    void anIncompleteBodyIsA400(String method, String path, String body) throws Exception {
        api.perform(request(HttpMethod.valueOf(method), path).contentType(MediaType.APPLICATION_JSON).content(body)
                .principal(new TestingAuthenticationToken(ID, null))).andExpect(status().isBadRequest());
    }

    @Test
    void announcingAPromotionThatDoesNotExistIsA404() throws Exception {
        api.perform(post("/api/admin/promotions/" + ID + "/announce")).andExpect(status().isNotFound());
    }

    @Test
    void requestingAPageAsJsonIsA406() throws Exception {
        api.perform(get("/api/campaigns/unsubscribe").param("token", "x").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotAcceptable());
    }
}
