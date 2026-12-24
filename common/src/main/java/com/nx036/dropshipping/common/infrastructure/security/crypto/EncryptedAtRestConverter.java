package com.nx036.dropshipping.common.infrastructure.security.crypto;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * Cifra una columna de texto en reposo con {@link TokenCryptoService} (AES-256-GCM): se aplica con
 * {@code @Convert(converter = EncryptedAtRestConverter.class)} sobre el campo de la entidad.
 *
 * <p>
 * AES-256 es la defensa correcta frente a un ordenador cuántico en reposo: Grover solo reduce su margen a
 * 128 bits efectivos, y no hay intercambio de claves que romper (ADR 0001, criptografía postcuántica).
 *
 * <p>
 * Lo que ya estaba guardado en claro se lee tal cual (lo que no lleva {@code gcm:} se devuelve sin tocar)
 * y queda cifrado en la siguiente escritura, así que añadir el convertidor a una columna con datos no exige
 * migrarlos. El cifrado no es determinista: no se puede buscar ni ordenar por una columna cifrada.
 *
 * <p>
 * Hibernate lo instancia a través del contenedor de beans de Spring, que le inyecta el servicio.
 */
@Converter
public class EncryptedAtRestConverter implements AttributeConverter<String, String> {

    private final TokenCryptoService crypto;

    public EncryptedAtRestConverter(TokenCryptoService crypto) {
        this.crypto = crypto;
    }

    @Override
    public String convertToDatabaseColumn(String plainText) {
        if (plainText == null || plainText.isEmpty()) {
            return plainText;
        }
        return crypto.encrypt(plainText);
    }

    @Override
    public String convertToEntityAttribute(String stored) {
        if (stored == null || stored.isEmpty()) {
            return stored;
        }
        return crypto.decrypt(stored);
    }
}
