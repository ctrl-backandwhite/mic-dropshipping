package com.nx036.dropshipping.pricing.application.service;

import com.nx036.dropshipping.catalog.application.usecase.impl.CatalogUseCaseImpl;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.common.infrastructure.integration.payment.PaymentClientHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Las cachés con precio distinguen la app de la web, porque una promoción puede ir solo a uno de los dos canales.
 *
 * <p>Qué se rompería en producción: la web serviría el precio rebajado que cacheó la app (o al revés) hasta que la
 * entrada caducara, sin error alguno.
 */
class CacheKeysWithClientTest {

    @AfterEach
    void clear() {
        PaymentClientHolder.clear();
    }

    private static String evaluate(String expression, StandardEvaluationContext context) {
        return new SpelExpressionParser().parseExpression(expression).getValue(context, String.class);
    }

    @Test
    @DisplayName("la clave del precio cacheado cambia entre la app y la web")
    void priceKey() {
        StandardEvaluationContext context = new StandardEvaluationContext();
        ProductEntity product = new ProductEntity();
        product.setId(UUID.randomUUID());
        context.setVariable("product", product);

        PaymentClientHolder.set(null);
        String web = evaluate(PricingService.PRICE_KEY, context);
        PaymentClientHolder.set("mobile");
        String app = evaluate(PricingService.PRICE_KEY, context);

        assertThat(app).isNotEqualTo(web);
    }

    @Test
    @DisplayName("la clave de la ficha, por slug y por id, cambia entre la app y la web")
    void productSheetKey() throws NoSuchMethodException {
        for (String method : new String[]{"getProductBySlug", "getProductById"}) {
            Class<?> primero = method.endsWith("Slug") ? String.class : UUID.class;
            String expression = CatalogUseCaseImpl.class.getMethod(method, primero, String.class)
                    .getAnnotation(Cacheable.class).key();
            StandardEvaluationContext context = new StandardEvaluationContext();
            context.setVariable(method.endsWith("Slug") ? "slug" : "id",
                    method.endsWith("Slug") ? "s" : UUID.randomUUID());
            context.setVariable("language", "es");

            PaymentClientHolder.set(null);
            String web = evaluate(expression, context);
            PaymentClientHolder.set("mobile");
            String app = evaluate(expression, context);

            assertThat(app).as(method).isNotEqualTo(web);
        }
    }
}
