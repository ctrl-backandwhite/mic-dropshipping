package com.nx036.dropshipping.partners.application.usecase.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.partners.application.service.ExternalShopSheet;
import com.nx036.dropshipping.partners.application.service.PlanLimitService;
import com.nx036.dropshipping.partners.application.usecase.ShopConnectionUseCase;
import com.nx036.dropshipping.partners.domain.enums.PartnerErrorCode;
import com.nx036.dropshipping.partners.domain.enums.PartnerMessage;
import com.nx036.dropshipping.partners.domain.model.ShopConnection;
import com.nx036.dropshipping.partners.domain.model.ShopInboundSecret;
import com.nx036.dropshipping.partners.domain.model.ShopPlatform;
import com.nx036.dropshipping.partners.domain.model.ShopProductListing;
import com.nx036.dropshipping.partners.domain.repository.ShopConnectionRepository;
import com.nx036.dropshipping.partners.domain.repository.ShopProductListingRepository;
import com.nx036.dropshipping.partners.infrastructure.integration.shop.ShopConnector;
import com.nx036.dropshipping.partners.infrastructure.integration.shop.ShopConnectorRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * DROP-5: use case for the user's shop integrations (Shopify, Woo, TikTok, eBay,
 * Amazon, BigCommerce, Wix, Shopee, Lazada…). Operates on the {@link ShopConnection}
 * aggregate and its {@link ShopProductListing} sub-entity, delegating persistence
 * to the domain ports. Holds all the logic that used to live in {@code ShopService}:
 * ownership checks, access-token encryption and inbound-secret handling. The
 * {@link TokenCryptoService} is kept as a collaborator for token encryption.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShopConnectionUseCaseImpl implements ShopConnectionUseCase {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String CONNECTED = "CONNECTED";
    private static final String ERROR = "ERROR";

    /** Instancia compartida: SecureRandom es seguro entre hilos y re-sembrarlo por llamada solo cuesta. */
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ShopConnectionRepository shopRepository;
    private final ShopProductListingRepository listingRepository;
    private final TokenCryptoService tokenCrypto;
    private final ShopConnectorRegistry connectorRegistry;
    private final ExternalShopSheet shopSheet;
    private final UserRepository userRepository;
    private final TransactionTemplate transactions;
    private final PlanLimitService planLimitService;

    @Override
    @Transactional(readOnly = true)
    public List<ShopConnection> listByUser(UUID userId) {
        List<ShopConnection> shops = shopRepository.findByUserId(userId);
        for (ShopConnection s : shops) {
            s.setListings(listingRepository.countByShopConnectionId(s.getId()));
        }
        return shops;
    }

    @Override
    @Transactional
    public ShopConnection connect(UUID userId, ShopConnection model) {
        // Límite por plan: nº de tiendas conectadas (max_shops). Lanza si se supera el del plan del usuario.
        planLimitService.assertWithinLimit(userId, "max_shops", shopRepository.findByUserId(userId).size());
        // AES-256-GCM with envelope key (rotation supported via TokenCryptoService).
        String encoded = tokenCrypto.encrypt(model.getAccessTokenEnc());
        ShopConnection toPersist = model.withUserId(userId)
                .withPlatform(model.getPlatform() != null ? model.getPlatform().toLowerCase() : null)
                .withAccessTokenEnc(encoded).withStatus(CONNECTED).withMetadata(new HashMap<>());
        ShopConnection saved = shopRepository.save(toPersist);
        saved.setListings(0);
        return saved;
    }

    /**
     * Sin {@code @Transactional} a propósito: la tienda del cliente es un servidor ajeno y puede tardar. Se
     * lee en una transacción, se llama fuera y se guarda en otra.
     */
    @Override
    public ShopConnection sync(UUID userId, UUID id) {
        ShopConnection s = transactions.execute(tx -> require(userId, id));
        List<ShopProductListing> listings = transactions.execute(tx -> listingRepository.findByShopConnectionId(id));
        Optional<ShopConnector> connector = connectorRegistry.connectorFor(s.getPlatform());

        // DROP-693: real, observable sync. Previously a Shopify store could sit at 0 published products
        // with no reason and no log. Now we record WHY: no connector, no products, or the API error.
        String status = CONNECTED;
        String error = null;
        String message;
        if (connector.isEmpty()) {
            status = ERROR;
            message = PartnerMessage.SHOP_PLATFORM_COMING_SOON.of(LocaleHolder.get(), s.getPlatform());
        } else if (listings.isEmpty()) {
            message = PartnerMessage.SHOP_NOTHING_TO_SYNC.of(LocaleHolder.get());
        } else {
            SyncOutcome outcome = pushAll(userId, s, listings, connector.get());
            // Solo se marca ERROR si NINGUNO salió: con publicaciones correctas la tienda sigue conectada
            // y el detalle de los fallos va en el mensaje.
            status = outcome.failed() > 0 && outcome.ok() == 0 ? ERROR : CONNECTED;
            error = outcome.firstError();
            message = PartnerMessage.SHOP_SYNC_RESULT.of(LocaleHolder.get(), outcome.ok(), outcome.failed());
            log.info("Shop {} sync: {} ok, {} failed", id, outcome.ok(), outcome.failed());
        }
        return saveSync(userId, id, status, error, message);
    }

    /** Se relee la tienda: entre tanto ha podido cambiar (el secreto de entrada, por ejemplo). */
    private ShopConnection saveSync(UUID userId, UUID id, String status, String error, String message) {
        return transactions.execute(tx -> {
            ShopConnection current = require(userId, id);
            current.setLastSyncAt(Instant.now());
            current.setStatus(status);
            current.setLastSyncError(error);
            current.setLastSyncMessage(message);
            ShopConnection saved = shopRepository.update(current);
            saved.setListings(listingRepository.countByShopConnectionId(saved.getId()));
            return saved;
        });
    }

    /** Resultado agregado de una sincronización: publicados, fallidos y el PRIMER error (el que se enseña). */
    private record SyncOutcome(int ok, int failed, String firstError) {
    }

    /** Publica todos los listings de la tienda, dejando en cada uno su estado y su error. */
    private SyncOutcome pushAll(UUID userId, ShopConnection s, List<ShopProductListing> listings,
            ShopConnector connector) {
        List<ShopConnector.PushResult> results = publish(userId, s, connector,
                listings.stream().map(ShopProductListing::getProductId).toList());
        int ok = 0;
        String firstError = null;
        for (int i = 0; i < listings.size(); i++) {
            ShopProductListing listing = listings.get(i);
            ShopConnector.PushResult r = results.get(i);
            annotate(listing, r);
            transactions.execute(tx -> listingRepository.save(listing));
            if (r.ok()) {
                ok++;
            } else if (firstError == null) {
                firstError = r.error();
            }
        }
        return new SyncOutcome(ok, listings.size() - ok, firstError);
    }

    /**
     * Publica los productos en la tienda remota y devuelve un resultado por cada uno, en el mismo orden. Las
     * fichas se preparan dentro de una transacción y las llamadas se hacen fuera.
     */
    private List<ShopConnector.PushResult> publish(UUID userId, ShopConnection s, ShopConnector connector,
            List<UUID> productIds) {
        String token = decryptToken(s);
        ShopConnector.CurrencyResult currency = connector.shopCurrency(s, token);
        if (currency.code() == null) {
            return productIds.stream().map(p -> ShopConnector.PushResult.fail(currency.error())).toList();
        }
        List<ExternalShopSheet.ProductSheet> sheets = transactions.execute(tx -> {
            UserEntity user = userRepository.findById(userId)
                    .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND));
            return productIds.stream()
                    .map(p -> shopSheet.prepare(p, user.getLanguage(), user.getCountry(), currency.code())).toList();
        });
        return sheets.stream().map(
                f -> f.data() == null ? ShopConnector.PushResult.fail(f.error()) : connector.push(s, token, f.data()))
                .toList();
    }

    /** Anota en el listing lo que ha pasado al publicarlo. */
    private static void annotate(ShopProductListing listing, ShopConnector.PushResult r) {
        listing.setLastPushedAt(Instant.now());
        if (r.ok()) {
            listing.setStatus("LISTED");
            listing.setRemoteProductId(r.remoteProductId());
            listing.setErrorMessage(null);
        } else {
            listing.setStatus(ERROR);
            listing.setErrorMessage(r.error());
        }
    }

    @Override
    @Transactional
    public void disconnect(UUID userId, UUID id) {
        require(userId, id);
        shopRepository.delete(id);
    }

    /**
     * Emits (or rotates) the shared HMAC secret so the shop can sign inbound
     * order webhooks. The secret is returned only once — store it on your side.
     */
    @Override
    @Transactional
    public ShopInboundSecret rotateInboundSecret(UUID userId, UUID id) {
        ShopConnection s = require(userId, id);
        // 32 random bytes, URL-safe Base64 without padding -> ~43 chars.
        byte[] raw = new byte[32];
        SECURE_RANDOM.nextBytes(raw);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        if (s.getMetadata() == null)
            s.setMetadata(new HashMap<>());
        s.getMetadata().put("inboundSecret", secret);
        shopRepository.update(s);
        return ShopInboundSecret.builder().inboundSecret(secret)
                .inboundUrl("/api/v1/integrations/shops/" + s.getId() + "/orders").build();
    }

    @Override
    public ShopProductListing listProduct(UUID userId, UUID id, UUID productId) {
        ShopConnection s = transactions.execute(tx -> require(userId, id));
        ShopProductListing listing = transactions
                .execute(tx -> listingRepository.findByShopConnectionIdAndProductId(id, productId))
                .orElseGet(() -> ShopProductListing.builder().shopConnectionId(id).productId(productId).build());

        Optional<ShopConnector> connector = connectorRegistry.connectorFor(s.getPlatform());
        // DROP-701: honest failure instead of a fake "remote-xxxx" id.
        ShopConnector.PushResult result = connector.isEmpty()
                ? ShopConnector.PushResult.fail(PartnerMessage.SHOP_PLATFORM_COMING_SOON, s.getPlatform())
                : publish(userId, s, connector.get(), List.of(productId)).getFirst();
        annotate(listing, result);
        return transactions.execute(tx -> listingRepository.save(listing));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ShopProductListing> listings(UUID userId, UUID id) {
        require(userId, id);
        return listingRepository.findByShopConnectionId(id);
    }

    @Override
    public List<ShopPlatform> platforms() {
        // DROP-701: honest catalog — availability reflects which connectors are actually implemented.
        return connectorRegistry.catalog();
    }

    /** Decrypts the stored access token; tolerates legacy plaintext tokens. */
    private String decryptToken(ShopConnection s) {
        String enc = s.getAccessTokenEnc();
        if (enc == null || enc.isBlank()) {
            return null;
        }
        try {
            return tokenCrypto.isModern(enc) ? tokenCrypto.decrypt(enc) : enc;
        } catch (RuntimeException ex) {
            log.warn("Could not decrypt access token for shop {}: {}", s.getId(), ex.getMessage());
            return null;
        }
    }

    /** Loads a shop by id and enforces that it is owned by the given user. */
    private ShopConnection require(UUID userId, UUID id) {
        ShopConnection s = shopRepository.getById(id);
        if (s == null) {
            throw new NotFoundException(PartnerErrorCode.SHOP_NOT_FOUND);
        }
        if (!s.getUserId().equals(userId)) {
            throw new NotFoundException(PartnerErrorCode.SHOP_NOT_FOUND);
        }
        return s;
    }
}
