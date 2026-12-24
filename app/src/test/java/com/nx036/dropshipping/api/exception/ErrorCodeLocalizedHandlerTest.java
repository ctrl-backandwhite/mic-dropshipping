package com.nx036.dropshipping.api.exception;

import com.nx036.dropshipping.common.api.exception.ArgumentException;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.DomainException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.api.dto.ApiResponseDtoOut;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Los errores con texto fijo que no estaban en ErrorCode salían siempre en español (CAPTCHA_FAILED con X-Lang: de). */
class ErrorCodeLocalizedHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @AfterEach
    void clear() {
        LocaleHolder.clear();
    }

    @Test
    void captchaFailedAnswersInGerman() {
        LocaleHolder.set("de");
        ResponseEntity<ApiResponseDtoOut<?>> r = handler
                .handleArgument(new ArgumentException("CAPTCHA_FAILED", "Verificación anti-robot fallida"));
        assertThat(r.getBody().getCode()).isEqualTo("CAPTCHA_FAILED");
        assertThat(r.getBody().getMessage()).isEqualTo(ErrorCode.CAPTCHA_FAILED.of("de")).contains("Anti-Roboter")
                .doesNotContain("Verificación");
    }

    @Test
    void parametersReachTheUserInHisLanguage() {
        LocaleHolder.set("fr");
        BusinessException ex = (BusinessException) new BusinessException("UNSERVICEABLE_POSTAL_CODE",
                "texto en español").withParams("28001");
        String fr = handler.handleBusiness(ex).getBody().getMessage();
        assertThat(fr)
                .isEqualTo("Le transporteur ne livre pas au code postal 28001. Veuillez essayer une autre adresse.");
        LocaleHolder.set("zh");
        assertThat(handler.handleBusiness(ex).getBody().getMessage()).contains("28001").contains("承运商");
    }

    @Test
    void severalParametersAreSubstituted() {
        assertThat(ErrorCode.localize("CUSTOMS_THRESHOLD_EXCEEDED", "en", List.of("US", " (USD 800)")))
                .contains("limit for US (USD 800),");
        assertThat(ErrorCode.localize("PRODUCT_UNAVAILABLE", "it", List.of("Orologio")))
                .startsWith("«Orologio» non è più");
    }

    @Test
    void everyPlaceholderIsFilledWhenAllParametersAreGiven() {
        for (ErrorCode code : ErrorCode.values()) {
            for (String lang : List.of("es", "en", "pt", "zh", "fr", "de", "it", "nl")) {
                String text = ErrorCode.localize(code.name(), lang, List.of("a", "b", "c"));
                assertThat(text).as(code + "/" + lang).isNotBlank().doesNotContain("{0}").doesNotContain("{1}");
            }
        }
    }

    @Test
    void orderNotPayableAnswers409InTheLanguageOfTheRequest() {
        // Pagar un pedido cancelado o sustituido es un conflicto de estado, no un fallo de negocio (422): el
        // front distingue el 409 para mandar al comprador de vuelta a su carrito en vez de reintentar el pago.
        LocaleHolder.set("fr");
        ResponseEntity<ApiResponseDtoOut<?>> r = handler
                .handleDomain(new DomainException("ORDER_NOT_PAYABLE", "Order CANCELLED cannot be paid"));

        assertThat(r.getStatusCode().value()).isEqualTo(409);
        assertThat(r.getBody().getCode()).isEqualTo("ORDER_NOT_PAYABLE");
        assertThat(r.getBody().getMessage()).isEqualTo(ErrorCode.ORDER_NOT_PAYABLE.of("fr")).contains("commande");
    }
}
