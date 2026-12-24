package com.nx036.dropshipping.messaging.application.port;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Los nombres del catálogo que hacen falta para volver a redactar un aviso en otro idioma. */
public interface CatalogNames {

    /** Pares {@code [slug, título]}. */
    List<Object[]> titlesBySlug(Collection<String> slugs, String lang);

    /** Pares {@code [id, nombre]}. */
    List<Object[]> categoryNames(Collection<UUID> ids, String lang);
}
