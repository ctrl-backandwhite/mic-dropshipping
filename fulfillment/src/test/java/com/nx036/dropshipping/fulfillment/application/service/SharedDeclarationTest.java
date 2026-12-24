package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService.ParcelDeclaration;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * La declaración aduanera es <b>una sola</b> para los dos transportistas.
 *
 * <p>No es una prueba de estilo. El derecho de 3 EUR de la UE se cobra <b>por línea de declaración</b>,
 * y lo que separa una línea de otra es la terna partida + descripción + origen. El checkout cuenta esos
 * derechos con {@link CustomsDutyLinesService} y se los cobra al comprador; si cada transportista
 * agrupara a su manera, el número de derechos declarados dejaría de coincidir con el número cobrado y
 * la diferencia la pondría el comercio al despachar — sin que nada diera error.
 *
 * <p>Por eso la lógica vive en {@link OrderDeclaration} y no dentro de un proveedor, y por eso esta
 * prueba compara lo que declara YunExpress con la fuente común: el día que alguien vuelva a meter la
 * resolución del nombre o la clave de agrupación dentro de un transportista, esto se pone rojo.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Declaración compartida · los dos transportistas declaran lo mismo")
class SharedDeclarationTest {

    @Mock
    ProductRepository products;

    private OrderDeclaration shared() {
        return new OrderDeclaration(products, new CustomsDutyLinesService(null));
    }

    private YunExpressFulfillmentService yunExpress() {
        return new YunExpressFulfillmentService(null, null, null, new CustomsDutyLinesService(null), products, null,
                null, null, null, shared(), null);
    }

    private UUID producto(String tariffLine, String brand, String origen, int grams) {
        UUID id = UUID.randomUUID();
        ProductEntity p = new ProductEntity();
        p.setId(id);
        p.setHsCode(tariffLine);
        p.setBrand(brand);
        p.setCountryOfOrigin(origen);
        p.setPackageWeightGrams(grams);
        when(products.findById(id)).thenReturn(Optional.of(p));
        return id;
    }

    private OrderItem linea(UUID productId, int quantity, int unitCents, String en, String zh) {
        OrderItem it = new OrderItem();
        it.setProductId(productId);
        it.setQuantity(quantity);
        it.setUnitPriceCents(unitCents);
        it.setDeclaredDescription(en);
        it.setDeclaredDescriptionZh(zh);
        it.setSkuSnapshot("SKU-" + en.charAt(0));
        return it;
    }

    private Order pedido(OrderItem... lineas) {
        Order o = new Order();
        o.setOrderNumber("NX-DEC");
        o.setCurrency("USD");
        o.setShippingCountry("ES");
        o.setItems(new ArrayList<>(List.of(lineas)));
        return o;
    }

    @Test
    void whatYunExpressDeclaresComesFromTheCommonSourceFieldByField() {
        UUID tShirt = producto("6109.10.00", "Zilla", "CN", 300);
        Order o = pedido(linea(tShirt, 2, 1500, "Cotton t-shirt", "棉质T恤"));

        List<OrderDeclaration.Linea> comunes = shared().lineasDe(o);
        List<ParcelDeclaration> deYunExpress = yunExpress().declaredParcels(o);

        assertThat(deYunExpress).hasSameSizeAs(comunes);
        ParcelDeclaration y = deYunExpress.getFirst();
        OrderDeclaration.Linea c = comunes.getFirst();
        assertThat(y.eName()).isEqualTo(c.nameEn());
        assertThat(y.cName()).isEqualTo(c.localName());
        assertThat(y.hsCode()).isEqualTo(c.tariffLine());
        assertThat(y.brand()).isEqualTo(c.brand());
        assertThat(y.originCountry()).isEqualTo(c.origen());
        assertThat(y.quantity()).isEqualTo(c.quantity());
        assertThat(y.unitPrice()).isEqualTo(c.unitAmount());
        assertThat(y.unitWeightKg()).isEqualTo(c.unitWeightKg());
        assertThat(y.sku()).isEqualTo(c.sku());
    }

    /**
     * Dos artículos que el checkout contó como UNA línea tienen que llegar a la aduana como UNA, por los
     * dos transportistas. Emitir dos cobra un derecho de más que ya no se le facturó al comprador.
     */
    @Test
    void groupingIntoLinesIsTheSameThroughBothPaths() {
        UUID tShirt = producto("6109.10.00", "Zilla", "CN", 300);
        UUID anotherEqual = producto("6109.10.00", "Zilla", "CN", 320);
        Order o = pedido(linea(tShirt, 1, 1500, "Cotton t-shirt", "棉质T恤"),
                linea(anotherEqual, 1, 1700, "Cotton t-shirt", "棉质T恤"));

        assertThat(shared().lineasDe(o)).hasSize(1);
        assertThat(yunExpress().declaredParcels(o)).hasSize(1);
    }

    /**
     * Y al fusionar, el valor total declarado no se mueve: sobre él se miden el umbral de 150 EUR del
     * régimen y la base del IVA. Repartirlo distinto entre líneas está bien; alterar la suma, no.
     */
    @Test
    void mergingAddsUpTheQuantityAndLeavesTheTotalValueUnchanged() {
        UUID tShirt = producto("6109.10.00", null, "CN", 300);
        UUID anotherEqual = producto("6109.10.00", null, "CN", 300);
        Order o = pedido(linea(tShirt, 1, 1500, "Cotton t-shirt", "棉质T恤"),
                linea(anotherEqual, 1, 1700, "Cotton t-shirt", "棉质T恤"));

        OrderDeclaration.Linea merged = shared().lineasDe(o).getFirst();

        assertThat(merged.quantity()).isEqualTo(2);
        // 15,00 + 17,00 = 32,00, promediado a 16,00 por unidad
        assertThat(merged.unitAmount()).isEqualTo(16.0);
        assertThat(merged.unitAmount() * merged.quantity()).isEqualTo(32.0);
    }

    /** Lo que falta se decide con el mismo criterio por los dos caminos. */
    @Test
    void customsGapsAreTheSameThroughBothPaths() {
        UUID sinPartida = producto(null, null, "CN", 300);
        Order o = pedido(linea(sinPartida, 1, 1500, "Cotton t-shirt", "棉质T恤"));

        List<String> comunes = shared().customsGaps(shared().lineasDe(o));
        YunExpressFulfillmentService yun = yunExpress();

        assertThat(comunes).isNotEmpty();
        assertThat(yun.customsGaps(yun.declaredParcels(o))).isEqualTo(comunes);
    }

    /** El reparto en unidades también es común: cada unidad recuerda de qué línea del pedido salió. */
    @Test
    void physicalUnitsComeFromTheCommonSource() {
        UUID tShirt = producto("6109.10.00", null, "CN", 400);
        Order o = pedido(linea(tShirt, 3, 1500, "Cotton t-shirt", "棉质T恤"));

        assertThat(shared().unidadesDe(o)).hasSize(3).allSatisfy(u -> assertThat(u.weightGrams()).isEqualTo(400))
                .allSatisfy(u -> assertThat(u.lineIndex()).isZero());
    }
}
