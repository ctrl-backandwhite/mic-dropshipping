package com.nexaplatform.dropshipping.infrastructure.web;

import com.nexaplatform.dropshipping.infrastructure.security.ReviewRateLimitInterceptor;
import com.nexaplatform.dropshipping.infrastructure.security.ReviewRateLimiter;
import com.nexaplatform.dropshipping.infrastructure.security.captcha.CaptchaService;
import com.nexaplatform.dropshipping.infrastructure.security.captcha.CaptchaVerificationInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Registra el interceptor de CAPTCHA solo en los formularios públicos que generan correos/altas y que,
 * sin protección, un bot podría disparar de forma masiva. El resto de la API no lo lleva (los endpoints
 * autenticados ya exigen sesión; el catálogo es de solo lectura).
 */
@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {

    private final CaptchaService captchaService;
    private final ReviewRateLimiter reviewRateLimiter;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new CaptchaVerificationInterceptor(captchaService)).addPathPatterns(
                "/api/auth/register", "/api/auth/password-reset/request", "/api/auth/activate/resend",
                "/api/newsletter/subscribe", "/api/contact");
        // Límite de publicación de reseñas: aquí y no en el filtro, porque el patrón se casa contra la ruta ya
        // decodificada (el filtro veía la URI cruda y /%72eviews lo esquivaba) y la identidad ya está verificada.
        registry.addInterceptor(new ReviewRateLimitInterceptor(reviewRateLimiter))
                .addPathPatterns("/api/catalog/products/*/reviews");
    }
}
