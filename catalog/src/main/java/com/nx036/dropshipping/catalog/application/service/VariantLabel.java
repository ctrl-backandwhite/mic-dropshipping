package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.VariantOptionTranslator;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * La variante comprada («Negro / 38») en un idioma CONCRETO.
 *
 * <p>El pedido ya trae su variante traducida, pero con el idioma de la petición que lo cargó: el del
 * navegador, o el español por defecto cuando lo carga un aviso automático, como el webhook del pago. La
 * factura que viaja en el correo salía así con la variante en español para un comprador inglés, o en el
 * idioma del administrador que pulsaba el botón. La factura tiene su propio idioma, el del comprador, y
 * la variante tiene que ir en ese.
 *
 * <p>Transacción de solo lectura porque las opciones y sus traducciones son colecciones perezosas del
 * producto.
 */
@Service
@RequiredArgsConstructor
public class VariantLabel {

    private final ProductVariantRepository variantRepository;

    /** La variante traducida al idioma, o vacío si no hay variante, no existe o no tiene opciones. */
    @Transactional(readOnly = true)
    public Optional<String> inLanguage(UUID variantId, String language) {
        if (variantId == null) {
            return Optional.empty();
        }
        return variantRepository.findById(variantId)
                .map(v -> VariantOptionTranslator.label(v.getOptions(), v.getProduct(), language));
    }
}
