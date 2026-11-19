package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.OrderItem;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunExpressFulfillmentService.ParcelDeclaration;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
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
 * <p>Por eso la lógica vive en {@link DeclaracionDelPedido} y no dentro de un proveedor, y por eso esta
 * prueba compara lo que declara YunExpress con la fuente común: el día que alguien vuelva a meter la
 * resolución del nombre o la clave de agrupación dentro de un transportista, esto se pone rojo.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Declaración compartida · los dos transportistas declaran lo mismo")
class DeclaracionCompartidaTest {

    @Mock
    ProductRepository productos;

    private DeclaracionDelPedido compartida() {
        return new DeclaracionDelPedido(productos, new CustomsDutyLinesService(null));
    }

    private YunExpressFulfillmentService yunExpress() {
        return new YunExpressFulfillmentService(null, null, null, new CustomsDutyLinesService(null), productos, null,
                null, null, null, compartida(), null);
    }

    private UUID producto(String partida, String marca, String origen, int gramos) {
        UUID id = UUID.randomUUID();
        ProductEntity p = new ProductEntity();
        p.setId(id);
        p.setHsCode(partida);
        p.setBrand(marca);
        p.setCountryOfOrigin(origen);
        p.setPackageWeightGrams(gramos);
        when(productos.findById(id)).thenReturn(Optional.of(p));
        return id;
    }

    private OrderItem linea(UUID productoId, int cantidad, int unitarioCents, String en, String zh) {
        OrderItem it = new OrderItem();
        it.setProductId(productoId);
        it.setQuantity(cantidad);
        it.setUnitPriceCents(unitarioCents);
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
    void loQueDeclaraYunExpressSaleDeLaFuenteComunCampoPorCampo() {
        UUID camiseta = producto("6109.10.00", "Zilla", "CN", 300);
        Order o = pedido(linea(camiseta, 2, 1500, "Cotton t-shirt", "棉质T恤"));

        List<DeclaracionDelPedido.Linea> comunes = compartida().lineasDe(o);
        List<ParcelDeclaration> deYunExpress = yunExpress().declaredParcels(o);

        assertThat(deYunExpress).hasSameSizeAs(comunes);
        ParcelDeclaration y = deYunExpress.getFirst();
        DeclaracionDelPedido.Linea c = comunes.getFirst();
        assertThat(y.eName()).isEqualTo(c.nombreEn());
        assertThat(y.cName()).isEqualTo(c.nombreLocal());
        assertThat(y.hsCode()).isEqualTo(c.partida());
        assertThat(y.brand()).isEqualTo(c.marca());
        assertThat(y.originCountry()).isEqualTo(c.origen());
        assertThat(y.quantity()).isEqualTo(c.cantidad());
        assertThat(y.unitPrice()).isEqualTo(c.unitario());
        assertThat(y.unitWeightKg()).isEqualTo(c.pesoUnitarioKg());
        assertThat(y.sku()).isEqualTo(c.sku());
    }

    /**
     * Dos artículos que el checkout contó como UNA línea tienen que llegar a la aduana como UNA, por los
     * dos transportistas. Emitir dos cobra un derecho de más que ya no se le facturó al comprador.
     */
    @Test
    void laAgrupacionEnLineasEsLaMismaPorLosDosCaminos() {
        UUID camiseta = producto("6109.10.00", "Zilla", "CN", 300);
        UUID otraIgual = producto("6109.10.00", "Zilla", "CN", 320);
        Order o = pedido(linea(camiseta, 1, 1500, "Cotton t-shirt", "棉质T恤"),
                linea(otraIgual, 1, 1700, "Cotton t-shirt", "棉质T恤"));

        assertThat(compartida().lineasDe(o)).hasSize(1);
        assertThat(yunExpress().declaredParcels(o)).hasSize(1);
    }

    /**
     * Y al fusionar, el valor total declarado no se mueve: sobre él se miden el umbral de 150 EUR del
     * régimen y la base del IVA. Repartirlo distinto entre líneas está bien; alterar la suma, no.
     */
    @Test
    void alFusionarSeSumaLaCantidadYNoSeMueveElValorTotal() {
        UUID camiseta = producto("6109.10.00", null, "CN", 300);
        UUID otraIgual = producto("6109.10.00", null, "CN", 300);
        Order o = pedido(linea(camiseta, 1, 1500, "Cotton t-shirt", "棉质T恤"),
                linea(otraIgual, 1, 1700, "Cotton t-shirt", "棉质T恤"));

        DeclaracionDelPedido.Linea fusionada = compartida().lineasDe(o).getFirst();

        assertThat(fusionada.cantidad()).isEqualTo(2);
        // 15,00 + 17,00 = 32,00, promediado a 16,00 por unidad
        assertThat(fusionada.unitario()).isEqualTo(16.0);
        assertThat(fusionada.unitario() * fusionada.cantidad()).isEqualTo(32.0);
    }

    /** Lo que falta se decide con el mismo criterio por los dos caminos. */
    @Test
    void losHuecosAduanerosSonLosMismosPorLosDosCaminos() {
        UUID sinPartida = producto(null, null, "CN", 300);
        Order o = pedido(linea(sinPartida, 1, 1500, "Cotton t-shirt", "棉质T恤"));

        List<String> comunes = compartida().huecosAduaneros(compartida().lineasDe(o));
        YunExpressFulfillmentService yun = yunExpress();

        assertThat(comunes).isNotEmpty();
        assertThat(yun.customsGaps(yun.declaredParcels(o))).isEqualTo(comunes);
    }

    /** El reparto en unidades también es común: cada unidad recuerda de qué línea del pedido salió. */
    @Test
    void lasUnidadesFisicasSalenDeLaFuenteComun() {
        UUID camiseta = producto("6109.10.00", null, "CN", 400);
        Order o = pedido(linea(camiseta, 3, 1500, "Cotton t-shirt", "棉质T恤"));

        assertThat(compartida().unidadesDe(o)).hasSize(3).allSatisfy(u -> assertThat(u.weightGrams()).isEqualTo(400))
                .allSatisfy(u -> assertThat(u.lineIndex()).isZero());
    }
}
