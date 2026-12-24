package com.nx036.dropshipping.infrastructure.security.crypto;

import com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.HashMap;
import java.util.Map;

/**
 * Los metadatos de una tienda conectada, con su secreto de entrada ({@value #SECRETO}) cifrado en reposo. Lo demás se
 * guarda igual que siempre, y un secreto antiguo en claro se sigue leyendo hasta que la fila se vuelva a escribir.
 */
@Converter
public class MetadatosDeTiendaConverter implements AttributeConverter<Map<String, Object>, String> {

    static final String SECRETO = "inboundSecret";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final TokenCryptoService crypto;

    public MetadatosDeTiendaConverter(TokenCryptoService crypto) {
        this.crypto = crypto;
    }

    @Override
    public String convertToDatabaseColumn(Map<String, Object> metadatos) {
        if (metadatos == null) {
            return null;
        }
        Map<String, Object> copia = new HashMap<>(metadatos);
        if (copia.get(SECRETO) instanceof String claro && !claro.isEmpty()) {
            copia.put(SECRETO, crypto.encrypt(claro));
        }
        try {
            return JSON.writeValueAsString(copia);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("No se pueden guardar los metadatos de la tienda", e);
        }
    }

    @Override
    public Map<String, Object> convertToEntityAttribute(String guardado) {
        if (guardado == null) {
            return new HashMap<>();
        }
        Map<String, Object> metadatos;
        try {
            metadatos = JSON.readValue(guardado, new TypeReference<HashMap<String, Object>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Metadatos de tienda ilegibles", e);
        }
        if (metadatos != null && metadatos.get(SECRETO) instanceof String cifrado) {
            metadatos.put(SECRETO, crypto.decrypt(cifrado));
        }
        return metadatos;
    }
}
