package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.usecase.impl.CatalogUseCaseImpl;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentClientHolder;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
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
class ClavesDeCacheConClienteTest {

    @AfterEach
    void limpiar() {
        PaymentClientHolder.clear();
    }

    private static String evaluar(String expresion, StandardEvaluationContext contexto) {
        return new SpelExpressionParser().parseExpression(expresion).getValue(contexto, String.class);
    }

    @Test
    @DisplayName("la clave del precio cacheado cambia entre la app y la web")
    void clavePrecio() {
        StandardEvaluationContext contexto = new StandardEvaluationContext();
        ProductEntity producto = new ProductEntity();
        producto.setId(UUID.randomUUID());
        contexto.setVariable("product", producto);

        PaymentClientHolder.set(null);
        String web = evaluar(PricingService.CLAVE_DE_PRECIO, contexto);
        PaymentClientHolder.set("mobile");
        String app = evaluar(PricingService.CLAVE_DE_PRECIO, contexto);

        assertThat(app).isNotEqualTo(web);
    }

    @Test
    @DisplayName("la clave de la ficha, por slug y por id, cambia entre la app y la web")
    void claveFicha() throws NoSuchMethodException {
        for (String metodo : new String[]{"getProductBySlug", "getProductById"}) {
            Class<?> primero = metodo.endsWith("Slug") ? String.class : UUID.class;
            String expresion = CatalogUseCaseImpl.class.getMethod(metodo, primero, String.class)
                    .getAnnotation(Cacheable.class).key();
            StandardEvaluationContext contexto = new StandardEvaluationContext();
            contexto.setVariable(metodo.endsWith("Slug") ? "slug" : "id",
                    metodo.endsWith("Slug") ? "s" : UUID.randomUUID());
            contexto.setVariable("language", "es");

            PaymentClientHolder.set(null);
            String web = evaluar(expresion, contexto);
            PaymentClientHolder.set("mobile");
            String app = evaluar(expresion, contexto);

            assertThat(app).as(metodo).isNotEqualTo(web);
        }
    }
}
