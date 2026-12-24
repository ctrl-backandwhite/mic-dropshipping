package com.nx036.dropshipping.catalog.infrastructure.integration.bus;

import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.common.infrastructure.messaging.outbox.EventPublisher;
import com.nx036.dropshipping.common.infrastructure.messaging.outbox.OutboxDispatcher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Traduce lo que hay en la base a los eventos del bus, y los publica.
 *
 * <p>Aquí vive la decisión de QUÉ sale de este entorno. Dos reglas que no se
 * pueden relajar:
 *
 * <ol>
 *   <li><b>Las imágenes van con la URL de ORIGEN.</b> El destino ya espeja las
 *       fotos a su propio almacén; mandarle la de este entorno lo dejaría
 *       sirviendo imágenes de aquí, y apagar preproducción dejaría la tienda sin
 *       fotos.</li>
 *   <li><b>La categoría viaja por su CÓDIGO, no por su identificador.</b> Los
 *       identificadores son propios de cada base: con el de aquí, el producto
 *       llegaría colgando de una categoría que allí no existe.</li>
 * </ol>
 *
 * <p><b>Publicar y consumir son interruptores distintos a propósito.</b> Este servicio se enciende
 * con {@code nexadrop.bus.publicar} y el consumidor con {@code nexadrop.bus.consumir}. Si el
 * entorno que consume publicara además lo que recibe, cada producto volvería al bus al guardarse y
 * se realimentaría sin fin. Con dos interruptores, el bucle es imposible de montar por descuido.
 *
 * <p>No se publica contra el broker desde aquí: el evento se deja en la bandeja de
 * salida (outbox), en la MISMA transacción que guarda el producto. Publicar dentro
 * de la transacción anunciaría productos que un rollback posterior deja sin
 * existir; publicar después, sin bandeja, los perdería si el bus está caído justo
 * en ese instante. El {@link OutboxDispatcher} los envía luego, y reintenta.
 */
@Slf4j
@Service
@ConditionalOnProperty(prefix = "nexadrop.bus", name = "publicar", havingValue = "true")
// Y además con la conexión encendida: sin ella no hay broker al que hablar, y los
// eventos se acumularían fallando uno tras otro sin que nadie lo mirara.
@ConditionalOnExpression("${nexadrop.bus.enabled:false}")
public class CatalogBusPublisher {

    private static final String AGGREGATE = "producto";
    /** Marca el evento para que el dispatcher lo mande al bus y no al Kafka interno. */
    private static final Map<String, String> TO_BUS = Map.of(OutboxDispatcher.DESTINATION_HEADER,
            OutboxDispatcher.BUS_DESTINATION);

    private final EventPublisher publisher;

    public CatalogBusPublisher(EventPublisher publisher) {
        this.publisher = publisher;
    }

    /**
     * Encola un producto recién certificado.
     *
     * <p>La ficha llega ya exportada por quien llama. Se hace así, y no pidiéndola aquí, para no
     * crear un ciclo: el caso de uso del catálogo depende de este servicio, y si este servicio
     * dependiera del caso de uso, la aplicación no arrancaría.
     */
    public void publishCertified(BulkProductDtoIn sheet) {
        // La clave de partición es el identificador de ORIGEN, no el de la base: es lo único que
        // significa lo mismo en los dos entornos, y garantiza que todos los cambios de un mismo
        // producto se procesen en orden.
        publisher.publish(BusEvent.CERTIFIED_PRODUCT, AGGREGATE, sheet.getExternalId(), sheet.getExternalId(),
                CertifiedProduct.de(sheet), TO_BUS);
        log.info("Bus <- producto certificado {} ({})", sheet.getExternalId(), sheet.getTitleEs());
    }

    /** Encola la retirada de un producto que deja de estar certificado. */
    public void publishWithdrawn(ProductEntity p, String reason) {
        publisher.publish(BusEvent.WITHDRAWN_PRODUCT, AGGREGATE, p.getExternalId(), p.getExternalId(),
                WithdrawnProduct.de(p.getExternalId(), p.getSlug(), reason), TO_BUS);
        log.info("Bus <- producto retirado {} ({}): {}", p.getExternalId(), p.getSlug(), reason);
    }

    /**
     * Encola una categoría. Se publican SIEMPRE, estén o no certificados sus productos: la categoría
     * tiene que existir en el destino antes de que llegue el primer producto que cuelga de ella, o
     * el producto llega huérfano y no aparece en ninguna parte del escaparate.
     */
    public void publishCategory(CategoryEntity c) {
        Map<String, String> name = new HashMap<>();
        if (c.getTranslations() != null) {
            c.getTranslations().forEach(t -> {
                if (t.getName() != null) {
                    name.put(t.getLanguage(), t.getName());
                }
            });
        }
        if (c.getNameZh() != null) {
            name.put("zh", c.getNameZh());
        }
        // El padre viaja por su CÓDIGO, por el mismo motivo que la categoría del producto: el
        // identificador de esta base no significa nada en la de destino.
        String parent = c.getParent() != null ? c.getParent().getSlug() : null;
        publisher.publish(BusEvent.CATEGORY_PUBLISHED, "categoria", c.getSlug(), c.getSlug(),
                PublishedCategory.de(c.getSlug(), name, parent, c.isActive()), TO_BUS);
        log.info("Bus <- categoría {}", c.getSlug());
    }

    /**
     * Publica la categoría de un producto y TODAS sus antecesoras, de la raíz hacia abajo.
     *
     * <p>Hace falta porque las categorías, por sí solas, únicamente se anuncian cuando alguien las
     * crea o las edita. Un entorno que se estrena no ha visto ninguna de esas ediciones, así que su
     * árbol está vacío: el primer producto certificado llegaba con el código de una categoría que
     * allí no existía, el importador lo rechazaba y el mensaje se reintentaba sin fin. Pasó de
     * verdad —producción tenía cero categorías frente a las 1.963 de preproducción.
     *
     * <p>De la raíz hacia abajo, y no al revés, porque cada categoría necesita que su madre exista
     * antes: al contrario, el destino tendría que rechazarlas y esperar a que llegara la que falta.
     */
    public void publishCategoryWithAncestors(CategoryEntity sheetPage) {
        List<CategoryEntity> branch = new ArrayList<>();
        Set<String> views = new HashSet<>();
        for (CategoryEntity c = sheetPage; c != null; c = c.getParent()) {
            // Un ciclo en el árbol dejaría este bucle dando vueltas para siempre. No debería
            // haberlos, pero el coste de comprobarlo es nada comparado con colgar una petición.
            if (!views.add(c.getSlug())) {
                log.warn("Bus: la categoría {} cuelga de sí misma; se corta la rama", c.getSlug());
                break;
            }
            branch.add(c);
        }
        Collections.reverse(branch);
        branch.forEach(this::publishCategory);
    }
}
