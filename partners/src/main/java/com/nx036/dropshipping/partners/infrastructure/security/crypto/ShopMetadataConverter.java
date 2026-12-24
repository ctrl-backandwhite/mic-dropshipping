package com.nx036.dropshipping.partners.infrastructure.security.crypto;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.HashMap;
import java.util.Map;

/**
 * Los metadatos de una tienda conectada, con su secreto de entrada ({@value #SECRETO}) cifrado en reposo. Lo demás se
 * guarda igual que siempre, y un secreto antiguo en claro se sigue leyendo hasta que la fila se vuelva a escribir.
 */
@Converter
public class ShopMetadataConverter implements AttributeConverter<Map<String, Object>, String> {

    static final String SECRET = "inboundSecret";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final TokenCryptoService crypto;

    public ShopMetadataConverter(TokenCryptoService crypto) {
        this.crypto = crypto;
    }

    @Override
    public String convertToDatabaseColumn(Map<String, Object> metadata) {
        if (metadata == null) {
            return null;
        }
        Map<String, Object> copy = new HashMap<>(metadata);
        if (copy.get(SECRET) instanceof String plainText && !plainText.isEmpty()) {
            copy.put(SECRET, crypto.encrypt(plainText));
        }
        try {
            return JSON.writeValueAsString(copy);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("No se pueden guardar los metadatos de la tienda", e);
        }
    }

    @Override
    public Map<String, Object> convertToEntityAttribute(String stored) {
        if (stored == null) {
            return new HashMap<>();
        }
        Map<String, Object> metadata;
        try {
            metadata = JSON.readValue(stored, new TypeReference<HashMap<String, Object>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Metadatos de tienda ilegibles", e);
        }
        if (metadata != null && metadata.get(SECRET) instanceof String encrypted) {
            metadata.put(SECRET, crypto.decrypt(encrypted));
        }
        return metadata;
    }
}
