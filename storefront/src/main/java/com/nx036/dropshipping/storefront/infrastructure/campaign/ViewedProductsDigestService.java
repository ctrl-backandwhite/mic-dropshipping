package com.nx036.dropshipping.storefront.infrastructure.campaign;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.infrastructure.campaign.NoticeProducts;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.currency.application.service.CountryCurrencyService;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.messaging.domain.enums.ViewedProductsEmailLabel;
import com.nx036.dropshipping.messaging.infrastructure.campaign.MarketingUnsubscribeService;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.OutboundEmailRepository;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
import com.nx036.dropshipping.storefront.infrastructure.persistence.repository.ProductViewRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Correo recordatorio «lo que has estado mirando»: cada tres días, a quien haya abierto alguna ficha en esa
 * ventana, una cuadrícula con esos productos.
 *
 * <p>Quien no ha visitado nada NO recibe nada. Es la regla que sostiene toda la pieza: un correo con la
 * cuadrícula vacía —o peor, con productos que el usuario no ha mirado— no es un recordatorio, es publicidad
 * no pedida, y se paga en bajas y en reputación del dominio.
 *
 * <p>Es comunicación comercial, así que respeta el opt-out de marketing y lleva enlace de baja de un clic
 * ({@link MarketingUnsubscribeService}), el mismo de la campaña de novedades.
 */
@Service
public class ViewedProductsDigestService {

    private static final Logger log = LoggerFactory.getLogger(ViewedProductsDigestService.class);

    static final String TEMPLATE = "emails/viewed-products";

    /** Ventana del recordatorio: lo visitado en los últimos tres días, y como mucho un correo cada tres. */
    static final Duration WINDOW = Duration.ofDays(3);

    /**
     * Tope de fichas en la cuadrícula. Las imágenes viajan DENTRO del mensaje, así que cada producto de más
     * es peso real en el buzón del destinatario; nueve llenan una cuadrícula de tres por tres y es lo que
     * cabe sin que el correo se recorte en Gmail.
     */
    private static final int MAX_PRODUCTS = 9;

    /** Celdas por fila de la cuadrícula. Tres de 180 px es lo que cabe en los 600 px de ancho del correo. */
    private static final int COLUMNS = 3;

    /** Prefijo de los Content-ID de las fotos. El patrón que las busca solo admite letras, dígitos, - y _. */
    private static final String CID_PREFIX = "vp";

    private final ProductViewRepository viewRepository;
    private final UserRepository userRepository;
    private final OutboundEmailRepository outboundEmailRepository;
    private final CatalogStorefrontReadService storefrontRead;
    private final EmailQueueService emailQueue;
    private final CountryCurrencyService countryCurrencyService;
    private final MarketingUnsubscribeService unsubscribeService;
    private final NotificationUseCase notificationUseCase;
    private final String storefrontBaseUrl;
    private final String backendBaseUrl;

    @SuppressWarnings("java:S107")
    public ViewedProductsDigestService(ProductViewRepository viewRepository, UserRepository userRepository,
            OutboundEmailRepository outboundEmailRepository, CatalogStorefrontReadService storefrontRead,
            EmailQueueService emailQueue, CountryCurrencyService countryCurrencyService,
            MarketingUnsubscribeService unsubscribeService, NotificationUseCase notificationUseCase,
            @Value("${nexadrop.storefront.base-url:http://localhost:3003}") String storefrontBaseUrl,
            @Value("${nexadrop.oauth.issuer:http://localhost:18082}") String backendBaseUrl) {
        this.viewRepository = viewRepository;
        this.userRepository = userRepository;
        this.outboundEmailRepository = outboundEmailRepository;
        this.storefrontRead = storefrontRead;
        this.emailQueue = emailQueue;
        this.countryCurrencyService = countryCurrencyService;
        this.unsubscribeService = unsubscribeService;
        this.notificationUseCase = notificationUseCase;
        this.storefrontBaseUrl = storefrontBaseUrl;
        this.backendBaseUrl = backendBaseUrl;
    }

    /**
     * Recorre los usuarios con visitas en la ventana y encola el recordatorio al que le toque.
     *
     * <p>NO es {@code @Transactional} a propósito, igual que el barrido de la cola de correo: cada correo se
     * escribe en SU propia transacción (la que abre {@code emailQueue.enqueue}). Con una sola transacción
     * para todo el lote, un fallo a mitad —un usuario cuyo modelo no se puede construir, la base que se
     * cae— revertiría también los correos YA encolados, y la siguiente pasada volvería a encolarlos: el
     * usuario recibe dos veces lo mismo. La lista de destinatarios se recorre entera aunque uno falle, por
     * el mismo motivo: un usuario roto no puede dejar sin correo a los que van detrás.
     *
     * @return cuántos correos se han encolado.
     */
    public int sendDigests() {
        Instant from = Instant.now().minus(WINDOW);
        List<UUID> userIds = viewRepository.findUserIdsWithViewsSince(from);
        if (userIds.isEmpty()) {
            return 0;
        }
        int sentCount = 0;
        for (UUID userId : userIds) {
            try {
                if (enqueueIfDue(userId, from)) {
                    sentCount++;
                }
            } catch (RuntimeException ex) {
                log.warn("Recordatorio de visitas fallido para el usuario {}: {}", userId, ex.getMessage());
            }
        }
        if (sentCount > 0) {
            log.info("Recordatorio de visitas: {} correos encolados de {} usuarios con historial reciente", sentCount,
                    userIds.size());
        }
        return sentCount;
    }

    /**
     * Encola el recordatorio de UN usuario, si le toca. No le toca cuando ya recibió uno dentro de la
     * ventana (el propio correo enviado hace de marca: es lo que convierte un barrido diario en un envío
     * cada tres días por persona), cuando se dio de baja de marketing, cuando su cuenta ya no está activa o
     * cuando no queda nada que enseñarle.
     *
     * @return true si el correo se encoló.
     */
    private boolean enqueueIfDue(UUID userId, Instant from) {
        Optional<UserEntity> found = userRepository.findById(userId);
        if (found.isEmpty()) {
            return false;
        }
        UserEntity user = found.get();
        String email = user.getEmail();
        if (email == null || email.isBlank() || !user.isActive() || user.isMarketingOptOut()) {
            return false;
        }
        if (outboundEmailRepository.existsByToAddressAndTemplateAndCreatedAtGreaterThanEqual(email, TEMPLATE, from)) {
            return false;
        }
        List<UUID> visitados = viewRepository.findProductIdsByUserIdSince(userId, from, Limit.of(MAX_PRODUCTS));
        if (visitados.isEmpty()) {
            return false;
        }
        String lang = normalizeLang(user.getLanguage());
        // Divisa del país del usuario. El correo se genera fuera de cualquier petición HTTP, así que
        // CurrencyHolder está vacío y los precios saldrían en dólares para todo el mundo: alguien de España
        // recibiría importes que no puede comparar con lo que ve en la tienda.
        String currency = countryCurrencyService.forCountry(user.getCountry());
        // Se lee por IDs con el mismo pipeline del catálogo, que descarta los que ya no están activos: un
        // producto retirado entre la visita y el envío simplemente no sale en la cuadrícula.
        List<ProductSummaryView> products = withCurrency(currency,
                () -> storefrontRead.favorites(visitados, 0, MAX_PRODUCTS, lang).items());
        if (products.isEmpty()) {
            return false;
        }
        Map<String, String> attachedImages = new LinkedHashMap<>();
        List<List<Map<String, Object>>> rows = buildGrid(products, attachedImages);
        emailQueue.enqueue(email, null, ViewedProductsEmailLabel.SUBJECT.of(lang), TEMPLATE,
                buildVars(rows, lang, userId), attachedImages);
        // El mismo aviso, en el buzón de la app y por él como push de marketing. Best-effort: el correo ya está
        // encolado y un buzón caído no puede deshacerlo.
        try {
            notificationUseCase.viewedProducts(userId, lang, NoticeProducts.fromViewed(products));
        } catch (RuntimeException e) {
            log.warn("No se pudo dejar el aviso de visitas de {}: {}", userId, e.getMessage());
        }
        return true;
    }

    /** Variables de la plantilla: cuadrícula, textos del idioma y los dos enlaces (historial y baja). */
    private Map<String, Object> buildVars(List<List<Map<String, Object>>> rows, String lang, UUID userId) {
        Map<String, Object> vars = new HashMap<>();
        vars.put("title", ViewedProductsEmailLabel.TITLE.of(lang));
        vars.put("intro", ViewedProductsEmailLabel.INTRO.of(lang));
        vars.put("rows", rows);
        vars.put("ctaUrl", storefrontBaseUrl + "/history");
        vars.put("ctaLabel", ViewedProductsEmailLabel.CTA.of(lang));
        vars.put("footerNote", ViewedProductsEmailLabel.FOOTER.of(lang));
        vars.put("unsubscribeUrl", unsubscribeUrl(userId, lang));
        vars.put("unsubscribeLabel", ViewedProductsEmailLabel.UNSUBSCRIBE.of(lang));
        return vars;
    }

    /**
     * Modelo de la cuadrícula, YA REPARTIDO EN FILAS de {@link #COLUMNS} celdas.
     *
     * <p>El reparto se hace aquí y no en la plantilla porque en un correo la cuadrícula son tablas —los
     * clientes no tienen ni grid ni flex, y los flotados se rompen en Outlook—, y para cerrar y abrir cada
     * fila desde el bucle habría que emitir etiquetas descompensadas, que es justo lo que el parser de
     * plantillas no garantiza. Con las filas ya hechas, la plantilla solo recorre dos listas.
     *
     * <p>Cuando hay más de una fila, la última se completa con celdas vacías: la plantilla las pinta como
     * huecos de 180 px, y sin ellas la fila corta pierde las columnas de las de arriba.
     *
     * <p>Las fotos se referencian como {@code cid:} y su URL se anota en {@code imagenesAdjuntas} para que
     * el despacho las descargue del bucket y las meta DENTRO del mensaje. Por URL no se ven: en local la
     * del storage es {@code localhost} —inalcanzable para el proxy de Gmail— y Outlook y Apple Mail
     * bloquean las imágenes remotas de serie. Un correo cuya gracia es la cuadrícula de fotos no puede
     * depender de que el cliente decida cargarlas.
     */
    private List<List<Map<String, Object>>> buildGrid(List<ProductSummaryView> products,
            Map<String, String> attachedImages) {
        List<List<Map<String, Object>>> rows = new ArrayList<>();
        List<Map<String, Object>> fila = new ArrayList<>();
        int indice = 0;
        for (ProductSummaryView p : products) {
            Map<String, Object> cell = new HashMap<>();
            cell.put("title", p.title());
            cell.put("price", p.displayFormatted());
            cell.put("url", storefrontBaseUrl + "/catalog/" + p.slug());
            String image = p.mainImage();
            if (image != null && !image.isBlank()) {
                String cid = CID_PREFIX + indice;
                attachedImages.put(cid, image);
                cell.put("image", "cid:" + cid);
            }
            fila.add(cell);
            indice++;
            if (fila.size() == COLUMNS) {
                rows.add(fila);
                fila = new ArrayList<>();
            }
        }
        if (!fila.isEmpty()) {
            // Solo si hay filas encima: una única fila corta se queda como está y sale centrada.
            while (!rows.isEmpty() && fila.size() < COLUMNS) {
                fila.add(Map.of());
            }
            rows.add(fila);
        }
        return rows;
    }

    /** URL de baja de un clic para un usuario, en su idioma. */
    private String unsubscribeUrl(UUID userId, String lang) {
        return backendBaseUrl + "/api/campaigns/unsubscribe?lang=" + lang + "&token="
                + URLEncoder.encode(unsubscribeService.tokenFor(userId), StandardCharsets.UTF_8);
    }

    /**
     * Ejecuta la construcción del modelo con la divisa dada, y deja el hilo como estaba. Se restaura en un
     * {@code finally} porque el hilo se reutiliza: dejarlo apuntando a la divisa del último usuario
     * contaminaría el correo del siguiente.
     */
    private <T> T withCurrency(String currency, Supplier<T> action) {
        String anterior = CurrencyHolder.get();
        try {
            CurrencyHolder.set(currency);
            return action.get();
        } finally {
            CurrencyHolder.set(anterior);
        }
    }

    private String normalizeLang(String lang) {
        if (lang == null || lang.isBlank()) {
            return "es";
        }
        return lang.trim().toLowerCase();
    }
}
