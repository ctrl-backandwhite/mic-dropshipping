package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.common.api.exception.ArgumentException;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Normalización de los países donde está físicamente un producto.
 *
 * <p>El país solo sirve para MOSTRAR y FILTRAR el catálogo: no cambia el envío, la aduana ni el precio. Aun
 * así el dato tiene que ser limpio, porque alimenta un desplegable y un filtro exacto: un «es» y un «ES»
 * contarían como dos países distintos, y un «XX» ofrecería uno que no existe y devolvería siempre cero.
 *
 * <p>Se valida contra {@link Locale#getISOCountries()} (ISO-3166 alfa-2).
 */
public final class ProductCountries {

    private static final Set<String> ISO = Set.of(Locale.getISOCountries());

    private ProductCountries() {
    }

    /**
     * Pasa a mayúsculas, quita repetidos y vacíos y ordena. Un código que no sea ISO-3166 alfa-2 es un 400.
     *
     * @return conjunto ordenado, nunca nulo
     */
    public static Set<String> normaliza(Collection<String> codes) {
        Set<String> cleanedOnes = new TreeSet<>();
        if (codes == null) {
            return cleanedOnes;
        }
        for (String codigo : codes) {
            if (codigo == null || codigo.isBlank()) {
                continue;
            }
            cleanedOnes.add(validado(codigo));
        }
        return cleanedOnes;
    }

    /**
     * El filtro de un solo país del listado: sin distinguir mayúsculas; nulo o vacío = no filtra.
     *
     * <p>NO valida contra ISO a propósito: es una consulta pública y un código desconocido simplemente no
     * casa con ningún producto (lista vacía), igual que un {@code shipFrom} que no existe. Rechazarlo con
     * 400 haría fallar un enlace compartido a un filtro que mañana podría tener productos.
     */
    public static String filter(String codigo) {
        return codigo == null || codigo.isBlank() ? null : codigo.trim().toUpperCase(Locale.ROOT);
    }

    private static String validado(String codigo) {
        String mayusculas = codigo.trim().toUpperCase(Locale.ROOT);
        if (!ISO.contains(mayusculas)) {
            String message = "Código de país no válido: '" + codigo.trim()
                    + "'. Debe ser un código ISO-3166 alfa-2 de dos letras (por ejemplo ES, CN).";
            // El mensaje genérico de AE001 oculta el dato: el cliente solo lo ve en `details`.
            throw new ArgumentException("AE001", message, List.of("stockCountries: " + message));
        }
        return mayusculas;
    }
}
