package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductImageRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.orders.api.dto.CartItemDto;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CartItemEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.CartItemJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reglas del carrito sincronizado: guardar FIJA la cantidad, el merge la SUMA, el MOQ del catálogo es el
 * suelo, el vaciado se acota al usuario y una referencia a producto inexistente se rechaza.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CartServiceTest {

    @Mock
    CartItemJpaRepository repo;
    @Mock
    ProductRepository productRepository;
    @Mock
    ProductImageRepository productImageRepository;

    private CartService service;
    private UUID userId;
    private UUID productId;
    private UUID variantId;

    @BeforeEach
    void setUp() {
        service = new CartService(repo, productRepository, productImageRepository);
        userId = UUID.randomUUID();
        productId = UUID.randomUUID();
        variantId = UUID.randomUUID();
        catalogWithMoq(1);
        when(repo.findByUserIdOrderByCreatedAtAscIdAsc(any())).thenReturn(List.of());
    }

    /** El catálogo responde a cualquier id con un producto del MOQ indicado. */
    private void catalogWithMoq(int moq) {
        ProductEntity product = ProductEntity.builder().slug("camisa-roja").moq(moq).build();
        when(productRepository.findById(any())).thenReturn(Optional.of(product));
    }

    private CartItemDto dto(UUID product, UUID variant, int qty) {
        return new CartItemDto(product, variant, "SKU1", "camisa-roja", "Camisa roja", "http://img/1.jpg",
                "Color: Rojo", new BigDecimal("10.00"), "EUR", qty, 2, new BigDecimal("12.00"), "EUR", "€");
    }

    private CartItemEntity savedLine(int quantity) {
        return CartItemEntity.builder().userId(userId).productId(productId).variantId(variantId).quantity(quantity)
                .title("viejo").build();
    }

    private CartItemEntity captureSaved() {
        ArgumentCaptor<CartItemEntity> captor = ArgumentCaptor.forClass(CartItemEntity.class);
        verify(repo).save(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("una línea nueva se persiste con su cantidad, su variante y el usuario de la sesión")
    void savingANewLinePersistsItWithQuantityAndUser() {
        when(repo.findByUserIdAndProductIdAndVariantId(userId, productId, variantId)).thenReturn(Optional.empty());

        service.upsert(userId, dto(productId, variantId, 3));

        CartItemEntity stored = captureSaved();
        assertThat(stored.getUserId()).isEqualTo(userId);
        assertThat(stored.getProductId()).isEqualTo(productId);
        assertThat(stored.getVariantId()).isEqualTo(variantId);
        assertThat(stored.getQuantity()).isEqualTo(3);
        assertThat(stored.getTitle()).isEqualTo("Camisa roja");
    }

    /**
     * La diferencia con "guardar para más tarde": aquí guardar FIJA la cantidad. Si sumara, la pantalla
     * del carrito no podría bajar de 5 a 2 unidades y un reintento por red inestable duplicaría el pedido.
     */
    @Test
    @DisplayName("guardar sobre una línea existente FIJA la cantidad (no la suma) y refresca el snapshot")
    void savingOverAnExistingLineSetsTheQuantity() {
        CartItemEntity existing = savedLine(5);
        when(repo.findByUserIdAndProductIdAndVariantId(userId, productId, variantId)).thenReturn(Optional.of(existing));

        service.upsert(userId, dto(productId, variantId, 2));

        verify(repo).save(existing);
        assertThat(existing.getQuantity()).isEqualTo(2);
        assertThat(existing.getTitle()).isEqualTo("Camisa roja");
    }

    /**
     * Quien llenó la cesta sin sesión y luego entra no puede perder unidades por ninguno de los dos lados:
     * 2 en el navegador + 3 en la cuenta = 5.
     */
    @Test
    @DisplayName("el merge SUMA las cantidades de la misma línea")
    void theMergeAddsQuantities() {
        CartItemEntity existing = savedLine(3);
        when(repo.findByUserIdAndProductIdAndVariantId(userId, productId, variantId)).thenReturn(Optional.of(existing));

        service.merge(userId, List.of(dto(productId, variantId, 2)));

        assertThat(existing.getQuantity()).isEqualTo(5);
    }

    @Test
    @DisplayName("el merge sube cada línea válida e ignora los nulos de la lista")
    void theMergeUploadsEachValidLineAndIgnoresNulls() {
        when(repo.findByUserIdAndProductIdAndVariantId(any(), any(), any())).thenReturn(Optional.empty());

        service.merge(userId,
                Arrays.asList(dto(productId, null, 1), null, dto(null, null, 1), dto(UUID.randomUUID(), variantId, 2)));

        verify(repo, times(2)).save(any());
    }

    @Test
    @DisplayName("una lista de merge nula no toca nada")
    void aNullMergePersistsNothing() {
        service.merge(userId, null);

        verify(repo, never()).save(any());
    }

    /**
     * El pedido mínimo es del PRODUCTO, no de cada línea (19-dic-2026, decisión del titular): 1 reloj Dorado + 1
     * Negro cumplen un mínimo de 2. Subir cada línea al MOQ convertía esa compra en 2 + 2. El mínimo se exige al
     * crear el pedido, sumando las variantes (OrderUseCaseImpl.requireMinimumOrderQuantities).
     */
    @Test
    @DisplayName("una línea guarda la cantidad pedida aunque quede por debajo del MOQ del producto")
    void aLineMayStayBelowTheMoq() {
        catalogWithMoq(10);
        when(repo.findByUserIdAndProductIdAndVariantId(userId, productId, variantId)).thenReturn(Optional.empty());

        service.upsert(userId, dto(productId, variantId, 4));

        assertThat(captureSaved().getQuantity()).isEqualTo(4);
    }

    /**
     * El MOQ que se devuelve al cliente es el del CATÁLOGO, no el que venía en el cuerpo (2 en el dto):
     * el selector de unidades de la web y el de la app tienen que enseñar el mismo mínimo real.
     */
    @Test
    @DisplayName("el MOQ devuelto es el del catálogo, no el que manda el cliente")
    void theReturnedMoqIsTheCatalogs() {
        catalogWithMoq(6);
        when(repo.findByUserIdAndProductIdAndVariantId(userId, productId, variantId)).thenReturn(Optional.empty());

        service.upsert(userId, dto(productId, variantId, 6));

        assertThat(captureSaved().getMoq()).isEqualTo(6);
    }

    /** Un producto sin mínimo declarado (moq 0) no puede dejar una línea de cero unidades. */
    @Test
    @DisplayName("sin MOQ declarado el suelo sigue siendo una unidad")
    void withoutMoqTheFloorIsOneUnit() {
        catalogWithMoq(0);
        when(repo.findByUserIdAndProductIdAndVariantId(any(), any(), any())).thenReturn(Optional.empty());

        service.merge(userId, List.of(dto(productId, variantId, 0)));

        assertThat(captureSaved().getQuantity()).isEqualTo(1);
    }

    /**
     * Un desbordamiento de cantidad ya provocó un cobro incorrecto en el checkout: sumar en int habría
     * dado negativo. La suma se hace en long y el tope duro recorta.
     */
    @Test
    @DisplayName("una cantidad desmesurada en el merge se recorta al tope, nunca desborda a negativo")
    void anExcessiveQuantityIsCappedAtTheLimit() {
        when(repo.findByUserIdAndProductIdAndVariantId(userId, productId, variantId))
                .thenReturn(Optional.of(savedLine(100_000)));

        service.merge(userId, List.of(dto(productId, variantId, Integer.MAX_VALUE)));

        assertThat(captureSaved().getQuantity()).isEqualTo(100_000);
    }

    @Test
    @DisplayName("un producto que ya no está en el catálogo se rechaza y no persiste nada")
    void savingANonexistentProductFailsAndPersistsNothing() {
        when(productRepository.findById(productId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.upsert(userId, dto(productId, variantId, 1)))
                .isInstanceOf(NotFoundException.class);
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("quitar una línea borra por usuario, producto y variante")
    void removingALineDeletesByUserProductAndVariant() {
        service.remove(userId, productId, variantId);

        verify(repo).deleteByUserIdAndProductIdAndVariantId(userId, productId, variantId);
    }

    @Test
    @DisplayName("vaciar la cesta borra SOLO la del usuario y devuelve la lista vacía")
    void clearingDeletesOnlyTheUsersCart() {
        assertThat(service.clear(userId)).isEmpty();

        verify(repo).deleteByUserId(userId);
    }

    // ------------------------------------------------- vaciado de lo comprado al quedar el pedido PAGADO

    /** Pedido del {@code userId} de la clase con las líneas indicadas. */
    private Order pedido(OrderItem... lineas) {
        Order o = Order.builder().userId(userId).status(OrderStatus.PAID).items(Arrays.asList(lineas)).build();
        o.setId(UUID.randomUUID());
        return o;
    }

    private static OrderItem linea(UUID product, UUID variant) {
        return OrderItem.builder().productId(product).variantId(variant).quantity(1).build();
    }

    /**
     * Lo que se compra desaparece de la cesta; lo que no se compró se queda. Quien tramita solo una parte
     * de su cesta no puede perder el resto — y como el checkout suele llevarlo todo, lo habitual será que
     * la cesta quede vacía.
     */
    @Test
    @DisplayName("un pedido pagado saca de la cesta SOLO sus líneas, no la cesta entera")
    void aPaidOrderRemovesOnlyItsLinesFromTheCart() {
        UUID otherProduct = UUID.randomUUID();

        service.removePurchased(pedido(linea(productId, variantId), linea(otherProduct, null)));

        verify(repo).deleteByUserIdAndProductIdAndVariantId(userId, productId, variantId);
        verify(repo).deleteByUserIdAndProductIdAndVariantId(userId, otherProduct, null);
        // La cesta entera NO se borra: el resto de líneas sobrevive al pedido.
        verify(repo, never()).deleteByUserId(any());
    }

    /**
     * El usuario sale del PEDIDO, nunca de un parámetro de fuera: es lo que impide vaciar la cesta de
     * otra persona conociendo su identificador.
     */
    @Test
    @DisplayName("se borra por el usuario DEL PEDIDO, no por ningún otro")
    void itIsDeletedByTheOrdersUser() {
        UUID duenoDelPedido = UUID.randomUUID();
        Order o = Order.builder().userId(duenoDelPedido).items(List.of(linea(productId, variantId))).build();

        service.removePurchased(o);

        verify(repo).deleteByUserIdAndProductIdAndVariantId(duenoDelPedido, productId, variantId);
        verify(repo, never()).deleteByUserIdAndProductIdAndVariantId(eq(userId), any(), any());
    }

    /**
     * Un webhook repetido vuelve a pasar por aquí: borrar una línea que ya no está es un no-op, así que
     * la segunda vuelta no falla ni deja la cesta en un estado raro.
     */
    @Test
    @DisplayName("repetir el vaciado del mismo pedido no falla (webhook duplicado)")
    void repeatingTheClearingOfTheSameOrderDoesNotFail() {
        Order o = pedido(linea(productId, variantId));

        service.removePurchased(o);
        service.removePurchased(o);

        verify(repo, times(2)).deleteByUserIdAndProductIdAndVariantId(userId, productId, variantId);
    }

    /**
     * Casos en los que no hay nada que quitar: pedido de partner/API sin dueño, pedido sin líneas, línea
     * sin producto o quien compró desde un cliente antiguo y no tiene cesta en el servidor. Ninguno puede
     * reventar el cobro que acaba de completarse.
     */
    @Test
    @DisplayName("sin pedido, sin dueño, sin líneas o con líneas rotas no se toca la cesta")
    void withoutOrderOwnerOrLinesTheCartIsNotTouched() {
        service.removePurchased(null);
        service.removePurchased(Order.builder().items(List.of(linea(productId, variantId))).build());
        service.removePurchased(Order.builder().userId(userId).items(null).build());
        service.removePurchased(Order.builder().userId(userId).items(List.of()).build());
        service.removePurchased(pedido(linea(null, variantId)));

        verify(repo, never()).deleteByUserIdAndProductIdAndVariantId(any(), any(), any());
        verify(repo, never()).deleteByUserId(any());
    }

    @Test
    @DisplayName("listar mapea las entidades a su dto")
    void listingMapsEntitiesToTheirDto() {
        CartItemEntity entity = CartItemEntity.builder().userId(userId).productId(productId).variantId(variantId)
                .quantity(4).slug("camisa-roja").title("Camisa roja").unitPriceSource(new BigDecimal("10.00"))
                .sourceCurrency("EUR").build();
        when(repo.findByUserIdOrderByCreatedAtAscIdAsc(userId)).thenReturn(List.of(entity));

        List<CartItemDto> out = service.list(userId);

        assertThat(out).hasSize(1);
        assertThat(out.get(0).productId()).isEqualTo(productId);
        assertThat(out.get(0).variantId()).isEqualTo(variantId);
        assertThat(out.get(0).quantity()).isEqualTo(4);
        assertThat(out.get(0).title()).isEqualTo("Camisa roja");
    }

    /* ── La foto de las líneas que se guardaron sin ella ──────────────────────────────────────── */

    /**
     * El caso REAL que motiva todo esto: hasta el 9-sep-2026 la web mandaba la imagen vacía al añadir
     * desde una ficha con variantes. Esas líneas quedaron guardadas con un hueco y arreglar el cliente no
     * las recupera —ya están así en la base—, de modo que quien las tenga en su cesta seguiría viendo un
     * rectángulo gris con el nombre al lado cada vez que entrara, y también al pagar.
     */
    @Test
    @DisplayName("una línea guardada sin foto se sirve con la del producto")
    void aSavedLineWithoutPhotoIsServedWithTheProductPhoto() {
        when(repo.findByUserIdOrderByCreatedAtAscIdAsc(userId)).thenReturn(List.of(lineWithoutPhoto()));
        when(productImageRepository.findByProductIdInOrderByPositionAsc(List.of(productId)))
                .thenReturn(List.of(imagen("GALLERY", 0, "https://img.nx036.com/a.jpg")));

        List<CartItemDto> out = service.list(userId);

        assertThat(out.get(0).image()).isEqualTo("https://img.nx036.com/a.jpg");
    }

    /** Con varias fotos manda la marcada como principal, aunque no sea la primera de la galería. */
    @Test
    @DisplayName("entre varias fotos gana la principal, no la primera")
    void amongSeveralPhotosTheMainOneWinsNotTheFirst() {
        when(repo.findByUserIdOrderByCreatedAtAscIdAsc(userId)).thenReturn(List.of(lineWithoutPhoto()));
        when(productImageRepository.findByProductIdInOrderByPositionAsc(List.of(productId)))
                .thenReturn(List.of(imagen("GALLERY", 0, "https://img.nx036.com/primera.jpg"),
                        imagen("MAIN", 1, "https://img.nx036.com/principal.jpg")));

        assertThat(service.list(userId).get(0).image()).isEqualTo("https://img.nx036.com/principal.jpg");
    }

    /**
     * El vídeo NO vale como foto de la línea: se pintaría como imagen rota. Y si la galería solo tiene
     * vídeo, la línea se queda sin foto, que es honesto — mejor el hueco que un enlace que no carga.
     */
    @Test
    @DisplayName("el vídeo no se usa como foto de la línea")
    void theVideoIsNotUsedAsTheLinePhoto() {
        when(repo.findByUserIdOrderByCreatedAtAscIdAsc(userId)).thenReturn(List.of(lineWithoutPhoto()));
        when(productImageRepository.findByProductIdInOrderByPositionAsc(List.of(productId)))
                .thenReturn(List.of(imagen("video", 0, "https://img.nx036.com/clip.mp4")));

        assertThat(service.list(userId).get(0).image()).isNull();
    }

    /**
     * La copia espejada gana a la del proveedor. La del proveedor apunta a un servidor ajeno que bloquea
     * las peticiones desde otros dominios: servirla es enseñar una imagen rota con otro nombre.
     */
    @Test
    @DisplayName("se prefiere la copia espejada a la dirección del proveedor")
    void theMirroredCopyIsPreferredOverTheSuppliers() {
        ProductImageEntity withBoth = imagen("MAIN", 0, "https://img.nx036.com/espejada.jpg");
        withBoth.setSourceUrl("https://cbu01.alicdn.com/original.jpg");
        when(repo.findByUserIdOrderByCreatedAtAscIdAsc(userId)).thenReturn(List.of(lineWithoutPhoto()));
        when(productImageRepository.findByProductIdInOrderByPositionAsc(List.of(productId)))
                .thenReturn(List.of(withBoth));

        assertThat(service.list(userId).get(0).image()).isEqualTo("https://img.nx036.com/espejada.jpg");
    }

    /** Si la línea YA trae su foto no se pregunta por el producto: sería un viaje a la base para nada. */
    @Test
    @DisplayName("con la foto guardada no se consulta la galería")
    void withASavedPhotoTheGalleryIsNotQueried() {
        CartItemEntity withPhoto = lineWithoutPhoto();
        withPhoto.setImageUrl("https://img.nx036.com/guardada.jpg");
        when(repo.findByUserIdOrderByCreatedAtAscIdAsc(userId)).thenReturn(List.of(withPhoto));

        assertThat(service.list(userId).get(0).image()).isEqualTo("https://img.nx036.com/guardada.jpg");
        verify(productImageRepository, never()).findByProductIdInOrderByPositionAsc(any());
    }

    /**
     * Y guardar con la imagen vacía NO borra la que ya había. Pasaba con una pestaña abierta en la
     * versión vieja de la web o con la app: sincronizaba la cesta sin imagen y el borrado era definitivo.
     */
    @Test
    @DisplayName("guardar sin imagen no borra la que ya estaba")
    void savingWithoutImageDoesNotEraseTheExistingOne() {
        CartItemEntity existing = lineWithoutPhoto();
        existing.setImageUrl("https://img.nx036.com/ya-estaba.jpg");
        catalogWithMoq(1);
        when(repo.findByUserIdAndProductIdAndVariantId(userId, productId, variantId)).thenReturn(Optional.of(existing));

        service.upsert(userId, withoutImage(dto(productId, variantId, 3)));

        ArgumentCaptor<CartItemEntity> stored = ArgumentCaptor.forClass(CartItemEntity.class);
        verify(repo).save(stored.capture());
        assertThat(stored.getValue().getImageUrl()).isEqualTo("https://img.nx036.com/ya-estaba.jpg");
    }

    private CartItemEntity lineWithoutPhoto() {
        return CartItemEntity.builder().userId(userId).productId(productId).variantId(variantId).quantity(2)
                .slug("camisa-roja").title("Camisa roja").unitPriceSource(new BigDecimal("10.00")).sourceCurrency("EUR")
                .build();
    }

    private ProductImageEntity imagen(String role, int position, String cdnUrl) {
        ProductEntity duenyo = ProductEntity.builder().slug("camisa-roja").build();
        duenyo.setId(productId);
        ProductImageEntity image = new ProductImageEntity();
        image.setProduct(duenyo);
        image.setRole(role);
        image.setPosition(position);
        image.setCdnUrl(cdnUrl);
        return image;
    }

    /** La misma línea que manda el cliente, pero sin imagen: es el caso de una web o una app viejas. */
    private CartItemDto withoutImage(CartItemDto original) {
        return original.withImage(null);
    }
}
