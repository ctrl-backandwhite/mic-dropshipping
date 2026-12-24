package com.nx036.dropshipping.partners.application;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.partners.application.service.ExternalShopSheet;
import com.nx036.dropshipping.partners.application.service.PlanLimitService;
import com.nx036.dropshipping.partners.application.usecase.impl.ShopConnectionUseCaseImpl;
import com.nx036.dropshipping.partners.domain.enums.PartnerMessage;
import com.nx036.dropshipping.partners.domain.model.ShopConnection;
import com.nx036.dropshipping.partners.domain.model.ShopInboundSecret;
import com.nx036.dropshipping.partners.domain.model.ShopPlatform;
import com.nx036.dropshipping.partners.domain.model.ShopProductListing;
import com.nx036.dropshipping.partners.domain.repository.ShopConnectionRepository;
import com.nx036.dropshipping.partners.domain.repository.ShopProductListingRepository;
import com.nx036.dropshipping.partners.infrastructure.integration.shop.ShopConnector;
import com.nx036.dropshipping.partners.infrastructure.integration.shop.ShopConnectorRegistry;
import com.nx036.dropshipping.partners.infrastructure.integration.shop.ShopProductData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Sincronización de una tienda conectada y publicación de productos.
 *
 * <p>Antes de DROP-693 una tienda podía quedarse en 0 productos publicados sin decir por qué. La regla
 * es que TODA sincronización deja escrito el motivo, y que una tienda solo se marca en ERROR cuando no
 * salió NADA: con publicaciones correctas sigue conectada aunque alguna fallara.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov04ShopConnectionSyncTest {

    @Mock
    ShopConnectionRepository shopRepository;
    @Mock
    ShopProductListingRepository listingRepository;
    @Mock
    TokenCryptoService tokenCrypto;
    @Mock
    ShopConnectorRegistry connectorRegistry;
    @Mock
    ExternalShopSheet shopSheet;
    @Mock
    UserRepository userRepository;
    @Spy
    TransactionTemplate transactions = new TransactionTemplate(mock(PlatformTransactionManager.class));
    @Mock
    PlanLimitService planLimitService;
    @Mock
    ShopConnector connector;

    @InjectMocks
    ShopConnectionUseCaseImpl useCase;

    private UUID userId;
    private UUID shopId;
    private ShopConnection shop;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        shopId = UUID.randomUUID();
        shop = ShopConnection.builder().id(shopId).userId(userId).platform("shopify").accessTokenEnc("gcm:cifrado")
                .build();
        when(shopRepository.getById(shopId)).thenReturn(shop);
        // update() devuelve la tienda persistida: el use case le pone encima el contador de publicaciones.
        when(shopRepository.update(any(ShopConnection.class))).thenAnswer(inv -> inv.getArgument(0));
        when(listingRepository.save(any(ShopProductListing.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.findById(userId)).thenReturn(Optional.of(new UserEntity()));
        when(shopSheet.prepare(any(), any(), any(), any())).thenReturn(
                new ExternalShopSheet.ProductSheet(new ShopProductData("Camisa", "", "", BigDecimal.TEN), null));
        when(connector.shopCurrency(any(), any())).thenReturn(ShopConnector.CurrencyResult.of("EUR"));
        when(tokenCrypto.isModern("gcm:cifrado")).thenReturn(true);
        when(tokenCrypto.decrypt("gcm:cifrado")).thenReturn("token-en-claro");
    }

    private ShopProductListing listing(UUID productId) {
        return ShopProductListing.builder().shopConnectionId(shopId).productId(productId).build();
    }

    private void withConnector() {
        when(connectorRegistry.connectorFor("shopify")).thenReturn(Optional.of(connector));
    }

    // ── Sincronización ───────────────────────────────────────────────────────────────────────────

    @Test
    void aPlatformWithoutConnectorIsMarkedErrorAsNotYetAvailable() {
        // "Próximamente" honesto: publicar nada en silencio hacía creer al usuario que estaba vendiendo.
        when(connectorRegistry.connectorFor("shopify")).thenReturn(Optional.empty());

        ShopConnection result = useCase.sync(userId, shopId);

        assertThat(result.getStatus()).isEqualTo("ERROR");
        assertThat(result.getLastSyncMessage()).isEqualTo(PartnerMessage.SHOP_PLATFORM_COMING_SOON.of("es", "shopify"));
        assertThat(result.getLastSyncError()).isNull();
        assertThat(result.getLastSyncAt()).isNotNull();
    }

    @Test
    void aShopWithNoProductsToSyncStaysConnected() {
        withConnector();
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(List.of());

        ShopConnection result = useCase.sync(userId, shopId);

        assertThat(result.getStatus()).isEqualTo("CONNECTED");
        assertThat(result.getLastSyncMessage()).isEqualTo(PartnerMessage.SHOP_NOTHING_TO_SYNC.of("es"));
        verify(connector, never()).push(any(), any(), any());
    }

    @Test
    void withSomeSuccessfulListingTheShopStaysConnectedDespiteOthers() {
        withConnector();
        UUID ok = UUID.randomUUID();
        UUID ko = UUID.randomUUID();
        ShopProductListing goodCode = listing(ok);
        ShopProductListing bad = listing(ko);
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(List.of(goodCode, bad));
        when(connector.push(any(), anyString(), any())).thenReturn(new ShopConnector.PushResult(true, "remote-1", null))
                .thenReturn(new ShopConnector.PushResult(false, null, "429 rate limited"));

        ShopConnection result = useCase.sync(userId, shopId);

        assertThat(result.getStatus()).isEqualTo("CONNECTED");
        assertThat(result.getLastSyncMessage()).isEqualTo("1 publicados, 1 con error.");
        assertThat(result.getLastSyncError()).isEqualTo("429 rate limited");
        assertThat(goodCode.getStatus()).isEqualTo("LISTED");
        assertThat(goodCode.getRemoteProductId()).isEqualTo("remote-1");
        assertThat(bad.getStatus()).isEqualTo("ERROR");
        assertThat(bad.getErrorMessage()).isEqualTo("429 rate limited");
    }

    @Test
    void theShopIsInErrorOnlyIfNoListingSucceeded() {
        withConnector();
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(List.of(listing(UUID.randomUUID())));
        when(connector.push(any(), anyString(), any()))
                .thenReturn(new ShopConnector.PushResult(false, null, "401 token caducado"));

        ShopConnection result = useCase.sync(userId, shopId);

        assertThat(result.getStatus()).isEqualTo("ERROR");
        assertThat(result.getLastSyncError()).isEqualTo("401 token caducado");
    }

    @Test
    void anUnpublishableProductLeavesTheReasonAndNeverReachesTheShop() {
        withConnector();
        ShopProductListing withdrawn = listing(UUID.randomUUID());
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(List.of(withdrawn));
        when(shopSheet.prepare(any(), any(), any(), any()))
                .thenReturn(new ExternalShopSheet.ProductSheet(null, "no disponible"));

        ShopConnection result = useCase.sync(userId, shopId);

        assertThat(withdrawn.getStatus()).isEqualTo("ERROR");
        assertThat(withdrawn.getErrorMessage()).isEqualTo("no disponible");
        assertThat(result.getLastSyncError()).isEqualTo("no disponible");
        verify(connector, never()).push(any(), any(), any());
    }

    @Test
    void withoutKnowingTheShopCurrencyNoPriceIsPublished() {
        withConnector();
        ShopProductListing l = listing(UUID.randomUUID());
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(List.of(l));
        when(connector.shopCurrency(any(), any()))
                .thenReturn(ShopConnector.CurrencyResult.fail("Shopify respondió 401"));

        ShopConnection result = useCase.sync(userId, shopId);

        assertThat(result.getStatus()).isEqualTo("ERROR");
        assertThat(l.getErrorMessage()).isEqualTo("Shopify respondió 401");
        verify(connector, never()).push(any(), any(), any());
    }

    @Test
    void everyListingRecordsItsLastAttemptDateEvenIfItFails() {
        // Sin esta marca no se puede saber si la tienda se intentó sincronizar o nunca se tocó.
        withConnector();
        ShopProductListing l = listing(UUID.randomUUID());
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(List.of(l));
        when(shopSheet.prepare(any(), any(), any(), any()))
                .thenReturn(new ExternalShopSheet.ProductSheet(null, "no disponible"));

        useCase.sync(userId, shopId);

        assertThat(l.getLastPushedAt()).isNotNull();
        verify(listingRepository).save(l);
    }

    @Test
    void theTokenIsDecryptedOnceForTheWholeBatch() {
        withConnector();
        when(listingRepository.findByShopConnectionId(shopId))
                .thenReturn(List.of(listing(UUID.randomUUID()), listing(UUID.randomUUID())));
        when(connector.push(any(), anyString(), any()))
                .thenReturn(new ShopConnector.PushResult(true, "remote-1", null));

        useCase.sync(userId, shopId);

        verify(tokenCrypto).decrypt("gcm:cifrado");
        verify(connector, times(2)).push(any(), eq("token-en-claro"), any());
    }

    @Test
    void anOldPlainTokenIsUsedAsIsWithoutTryingToDecryptIt() {
        // Tiendas conectadas antes del cifrado: si se intentara descifrar, dejarían de publicar.
        shop.setAccessTokenEnc("shpat_legacy");
        when(tokenCrypto.isModern("shpat_legacy")).thenReturn(false);
        withConnector();
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(List.of(listing(UUID.randomUUID())));
        when(connector.push(any(), anyString(), any()))
                .thenReturn(new ShopConnector.PushResult(true, "remote-1", null));

        useCase.sync(userId, shopId);

        verify(tokenCrypto, never()).decrypt(anyString());
        verify(connector).push(any(), eq("shpat_legacy"), any());
    }

    @Test
    void anUnreadableTokenDoesNotBreakTheWholeSync() {
        shop.setAccessTokenEnc("gcm:corrupto");
        when(tokenCrypto.isModern("gcm:corrupto")).thenReturn(true);
        when(tokenCrypto.decrypt("gcm:corrupto")).thenThrow(new IllegalStateException("clave rotada"));
        withConnector();
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(List.of(listing(UUID.randomUUID())));
        when(connector.push(any(), any(), any())).thenReturn(new ShopConnector.PushResult(false, null, "sin token"));

        ShopConnection result = useCase.sync(userId, shopId);

        assertThat(result.getStatus()).isEqualTo("ERROR");
        verify(connector).push(any(), isNull(), any());
    }

    @Test
    void afterSyncingTheListingCounterIsRefreshed() {
        withConnector();
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(List.of());
        when(listingRepository.countByShopConnectionId(shopId)).thenReturn(7);

        assertThat(useCase.sync(userId, shopId).getListings()).isEqualTo(7);
    }

    // ── Publicar un producto suelto ──────────────────────────────────────────────────────────────

    @Test
    void publishingOnAPlatformWithoutConnectorInventsNoRemoteId() {
        // DROP-701: antes se guardaba un "remote-xxxx" falso y el usuario creía que estaba publicado.
        when(connectorRegistry.connectorFor("shopify")).thenReturn(Optional.empty());
        UUID productId = UUID.randomUUID();
        when(listingRepository.findByShopConnectionIdAndProductId(shopId, productId)).thenReturn(Optional.empty());

        ShopProductListing result = useCase.listProduct(userId, shopId, productId);

        assertThat(result.getStatus()).isEqualTo("ERROR");
        assertThat(result.getRemoteProductId()).isNull();
        assertThat(result.getErrorMessage()).isEqualTo(PartnerMessage.SHOP_PLATFORM_COMING_SOON.of("es", "shopify"));
    }

    @Test
    void publishingAWithdrawnProductLeavesTheReasonInTheListing() {
        withConnector();
        UUID productId = UUID.randomUUID();
        when(listingRepository.findByShopConnectionIdAndProductId(shopId, productId)).thenReturn(Optional.empty());
        when(shopSheet.prepare(any(), any(), any(), any()))
                .thenReturn(new ExternalShopSheet.ProductSheet(null, "no disponible"));

        ShopProductListing result = useCase.listProduct(userId, shopId, productId);

        assertThat(result.getStatus()).isEqualTo("ERROR");
        assertThat(result.getErrorMessage()).isEqualTo("no disponible");
        verify(connector, never()).push(any(), any(), any());
    }

    @Test
    void publishingRejectedByTheShopStoresTheConnectorError() {
        withConnector();
        UUID productId = UUID.randomUUID();
        ShopProductListing existing = listing(productId);
        existing.setStatus("LISTED");
        existing.setRemoteProductId("remote-viejo");
        when(listingRepository.findByShopConnectionIdAndProductId(shopId, productId)).thenReturn(Optional.of(existing));
        when(connector.push(any(), anyString(), any()))
                .thenReturn(new ShopConnector.PushResult(false, null, "422 título duplicado"));

        ShopProductListing result = useCase.listProduct(userId, shopId, productId);

        assertThat(result.getStatus()).isEqualTo("ERROR");
        assertThat(result.getErrorMessage()).isEqualTo("422 título duplicado");
    }

    // ── Propiedad y límites ──────────────────────────────────────────────────────────────────────

    @Test
    void nobodyOperatesOnAnotherUsersShop() {
        // Se responde "no existe" en vez de "no es tuya": confirmar la existencia ya filtra información.
        UUID intruder = UUID.randomUUID();
        UUID otherProduct = UUID.randomUUID();

        assertThatThrownBy(() -> useCase.disconnect(intruder, shopId)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> useCase.listings(intruder, shopId)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> useCase.listProduct(intruder, shopId, otherProduct))
                .isInstanceOf(NotFoundException.class);
        verify(shopRepository, never()).delete(any(UUID.class));
    }

    @Test
    void disconnectingDeletesTheOwnersShop() {
        useCase.disconnect(userId, shopId);

        verify(shopRepository).delete(shopId);
    }

    @Test
    void connectingANewShopCountsAgainstThePlanLimit() {
        // El límite se comprueba con las tiendas que YA tiene: sin esto se podrían conectar sin tope.
        when(shopRepository.findByUserId(userId)).thenReturn(List.of(shop, shop));
        when(tokenCrypto.encrypt(anyString())).thenReturn("gcm:nuevo");
        when(shopRepository.save(any(ShopConnection.class))).thenAnswer(inv -> inv.getArgument(0));

        useCase.connect(userId, ShopConnection.builder().platform("WOO").accessTokenEnc("tok").build());

        verify(planLimitService).assertWithinLimit(userId, "max_shops", 2L);
    }

    @Test
    void connectingDoesNotBlowUpWithoutAPlatform() {
        when(shopRepository.findByUserId(userId)).thenReturn(List.of());
        when(tokenCrypto.encrypt(any())).thenReturn("gcm:nuevo");
        ArgumentCaptor<ShopConnection> captor = ArgumentCaptor.forClass(ShopConnection.class);
        when(shopRepository.save(any(ShopConnection.class))).thenAnswer(inv -> inv.getArgument(0));

        useCase.connect(userId, ShopConnection.builder().accessTokenEnc("tok").build());

        verify(shopRepository).save(captor.capture());
        assertThat(captor.getValue().getPlatform()).isNull();
    }

    @Test
    void eachInboundSecretRotationGeneratesADifferentOne() {
        // Rotar tiene que invalidar el anterior; repetirlo dejaría válido un secreto ya filtrado.
        ShopInboundSecret first = useCase.rotateInboundSecret(userId, shopId);
        ShopInboundSecret second = useCase.rotateInboundSecret(userId, shopId);

        assertThat(first.getInboundSecret()).isNotEqualTo(second.getInboundSecret());
        assertThat(shop.getMetadata()).containsEntry("inboundSecret", second.getInboundSecret());
    }

    @Test
    void thePlatformCatalogIsWhatTheConnectorRegistryDeclares() {
        List<ShopPlatform> catalog = List
                .of(ShopPlatform.builder().code("shopify").label("Shopify").available(true).build());
        when(connectorRegistry.catalog()).thenReturn(catalog);

        assertThat(useCase.platforms()).isEqualTo(catalog);
    }

    @Test
    void listingListingsRequiresBeingTheOwner() {
        List<ShopProductListing> listings = List.of(listing(UUID.randomUUID()));
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(listings);

        assertThat(useCase.listings(userId, shopId)).isEqualTo(listings);
    }

    @Test
    void aMissingShopIsTreatedAsNotFound() {
        UUID unknown = UUID.randomUUID();
        when(shopRepository.getById(unknown)).thenReturn(null);

        assertThatThrownBy(() -> useCase.disconnect(userId, unknown)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void aShopWithoutStoredTokenPublishesWithoutItAndDoesNotFail() {
        shop.setAccessTokenEnc(null);
        withConnector();
        when(listingRepository.findByShopConnectionId(shopId)).thenReturn(List.of(listing(UUID.randomUUID())));
        when(connector.push(any(), any(), any()))
                .thenReturn(new ShopConnector.PushResult(false, null, "sin credenciales"));

        useCase.sync(userId, shopId);

        verify(tokenCrypto, never()).isModern(anyString());
        verify(connector).push(any(), isNull(), any());
    }

    @Test
    void thePlanLimitIsCheckedBeforeEncryptingAnything() {
        when(shopRepository.findByUserId(userId)).thenReturn(List.of());
        doThrow(new IllegalStateException("límite de tiendas alcanzado")).when(planLimitService)
                .assertWithinLimit(any(UUID.class), anyString(), anyLong());
        ShopConnection newOne = ShopConnection.builder().platform("shopify").accessTokenEnc("tok").build();

        assertThatThrownBy(() -> useCase.connect(userId, newOne)).isInstanceOf(IllegalStateException.class);
        verify(shopRepository, never()).save(any(ShopConnection.class));
    }
}
