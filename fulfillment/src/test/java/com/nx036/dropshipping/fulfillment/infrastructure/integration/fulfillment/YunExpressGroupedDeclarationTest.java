package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService.ParcelDeclaration;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * La guía tiene que declarar lo MISMO que se le cobró al cliente.
 *
 * <p>El derecho de 3 EUR se cobra por línea de declaración. Si la vista previa cuenta una línea —porque
 * los dos productos comparten grupo aprobado— y la guía transmite dos porque emite una entrada por
 * artículo, la aduana cobra dos derechos y el segundo lo pone el comercio al despachar. Aquí se fija que
 * la guía fusione exactamente igual que cuenta el checkout.
 *
 * <p>Y se fija algo que no puede cambiar al fusionar: <b>el valor declarado total</b>. Sobre él se miden
 * el umbral de 150 EUR del régimen y la base del IVA; repartirlo distinto entre líneas está bien, alterar
 * la suma no.
 */
class YunExpressGroupedDeclarationTest {

    private final ProductRepository products = mock(ProductRepository.class);

    /** Solo se ejercita la declaración: el resto de colaboradores no participan en este cálculo. */
    private final OrderDeclaration declaration = new OrderDeclaration(products, new CustomsDutyLinesService(null));
    private final YunExpressFulfillmentService service = new YunExpressFulfillmentService(null, null, null, null,
            products, null, null, null, null, declaration, null);

    @Test
    void mergesLinesDeclaredAlikeAndKeepsTheTotalValue() {
        Order order = orderWith(linea("Men's woven cotton trousers", "620443", 1, 1240),
                linea("Men's woven cotton trousers", "620443", 1, 980),
                linea("Knitted cotton t-shirts", "610990", 1, 620));

        List<ParcelDeclaration> lineas = service.declaredParcels(order);

        assertThat(lineas).hasSize(2);
        ParcelDeclaration trousers = lineas.stream().filter(l -> "Men's woven cotton trousers".equals(l.eName()))
                .findFirst().orElseThrow();
        assertThat(trousers.quantity()).isEqualTo(2);
        assertThat(trousers.quantity() * trousers.unitPrice()).isEqualTo(22.20, within(0.01));

        double total = lineas.stream().mapToDouble(l -> l.quantity() * l.unitPrice()).sum();
        assertThat(total).isEqualTo(28.40, within(0.01));
    }

    @Test
    void theSameTariffLineWithDIFFERENTDescriptionsStaysAsTwoLines() {
        // Sin grupo aprobado cada producto conserva su descripción, y la aduana los cuenta por separado.
        // Fusionarlos aquí cobraría de menos y la diferencia la pondría el comercio.
        Order order = orderWith(linea("Blue denim jeans", "620443", 1, 1240),
                linea("Beige chino trousers", "620443", 1, 980));

        assertThat(service.declaredParcels(order)).hasSize(2);
    }

    /**
     * Sin partida arancelaria, cada producto es su propia línea — igual que al cobrar.
     *
     * <p>El cobro ({@code CustomsDutyLinesService.classificationKey}) NUNCA agrupa sin código HS: la clave
     * es el propio producto, porque sin ese dato nada permite afirmar que dos mercancías se declaran
     * juntas. La guía sí las agrupaba, por descripción y origen. Resultado: dos productos sin HS con la
     * misma descripción y el mismo origen se cobraban como DOS derechos y se declaraban como UNA línea.
     *
     * <p>Los dos javadoc prometían que la terna era la misma en ambos lados. No lo era. Ahora la clave la
     * compone una sola función y no pueden volver a separarse.
     */
    @Test
    void withoutHsCodeEachProductIsItsOwnLineAsWhenCharging() {
        Order order = orderWith(linea("Cotton tote bag", null, 1, 1240), linea("Cotton tote bag", null, 1, 1240));

        assertThat(service.declaredParcels(order))
                .as("sin HS el cobro cuenta dos derechos; la guía tiene que declarar dos líneas").hasSize(2);
    }

    @Test
    void theQuantityIsSummedWithoutMultiplyingTheDuty() {
        // Cinco unidades de la misma referencia son UNA línea: la cantidad no multiplica el derecho.
        Order order = orderWith(linea("Knitted cotton t-shirts", "610990", 3, 620),
                linea("Knitted cotton t-shirts", "610990", 2, 620));

        List<ParcelDeclaration> lineas = service.declaredParcels(order);

        assertThat(lineas).singleElement().extracting(ParcelDeclaration::quantity).isEqualTo(5);
    }

    @Test
    void theMergedLineDeclaresTheChineseNameFrozenWithTheOrder() {
        // El snapshot manda también en chino: la línea lleva un solo CName, y tiene que describir lo mismo
        // que su EName. Sin esto, la línea saldría con el genérico en inglés y el título concreto del
        // primer artículo en chino — la aduana leería dos mercancías distintas en la misma línea.
        Order order = orderWith(
                lineZh("Women's or girls' dresses, of synthetic fibres", "女式合成纤维制连衣裙", "620443", 1, 1240),
                lineZh("Women's or girls' dresses, of synthetic fibres", "女式合成纤维制连衣裙", "620443", 1, 980));

        List<ParcelDeclaration> lineas = service.declaredParcels(order);

        assertThat(lineas).singleElement().extracting(ParcelDeclaration::cName).isEqualTo("女式合成纤维制连衣裙");
    }

    @Test
    void withoutFrozenChineseTheWaybillStillUsesTheProductTitle() {
        // Los pedidos anteriores a la columna no tienen snapshot en chino y se declaran como siempre.
        Order order = orderWith(lineZh("Blue denim jeans", null, "620443", 1, 1240));

        assertThat(service.declaredParcels(order)).singleElement().extracting(ParcelDeclaration::cName)
                .isEqualTo("蓝色牛仔裤");
    }

    @Test
    void mergingConcatenatesDistinctPidsCommaSeparatedWithoutRepeats() {
        OrderItem a = lineWithPid("Knitted cotton t-shirts", "610990", 1, 620, "1011", "1688");
        OrderItem b = lineWithPid("Knitted cotton t-shirts", "610990", 1, 620, "2022", "1688");
        OrderItem c = lineWithPid("Knitted cotton t-shirts", "610990", 1, 620, "1011", "1688"); // mismo producto
        // Dos productos distintos con el mismo externalId no pueden dar el mismo PID dos veces.
        Order order = orderWith(a, b, c);

        List<ParcelDeclaration> lineas = service.declaredParcels(order);

        assertThat(lineas).singleElement().satisfies(l -> {
            assertThat(l.quantity()).isEqualTo(3);
            assertThat(l.mpid()).isEqualTo("NX036-1011,NX036-2022");
            assertThat(l.nspid()).isEqualTo("1688-1011,1688-2022");
            assertThat(l.spid()).isNull();
        });
    }

    @Test
    void ifPidsExceed2350CharsTheMergeSplitsInTwoLinesLosingNoValueOrUnits() {
        // Qué se rompería: un campo de más de 2350 caracteres lo rechaza YunExpress y el pedido ya está
        // cobrado. Partir la línea conserva el valor total declarado y la cantidad.
        String externalId = "9".repeat(45) + "0"; // «NX036-» + 46 = 52 caracteres + coma = 53 por PID
        OrderItem[] items = new OrderItem[50];
        for (int i = 0; i < items.length; i++) {
            items[i] = lineWithPid("Knitted cotton t-shirts", "610990", 1, 620, String.format("%s%04d", externalId, i),
                    "1688");
        }

        List<ParcelDeclaration> lineas = service.declaredParcels(orderWith(items));

        assertThat(lineas).hasSize(2);
        assertThat(lineas).allSatisfy(l -> {
            assertThat(l.mpid().length()).isLessThanOrEqualTo(2350);
            assertThat(l.nspid().length()).isLessThanOrEqualTo(2350);
        });
        assertThat(lineas.stream().mapToInt(ParcelDeclaration::quantity).sum()).isEqualTo(50);
        assertThat(lineas.stream().mapToDouble(l -> l.quantity() * l.unitPrice()).sum()).isEqualTo(310.0, within(0.01));
        // Ningún PID se pierde ni se duplica al partir.
        List<String> allOnes = lineas.stream().flatMap(l -> List.of(l.mpid().split(",")).stream()).toList();
        assertThat(allOnes).hasSize(50).doesNotHaveDuplicates();
    }

    // ------------------------------------------------------------------ declaración POR BULTO

    private List<ParcelSplitter.Bin> reparte(Order order, int maxUnits) {
        return ParcelSplitter.split(declaration.unidadesDe(order), new ParcelSplitter.Limits(0, 0, maxUnits));
    }

    /**
     * Cada bulto declara exactamente las unidades y el valor de lo que lleva, y nada más.
     *
     * <p>Qué se rompería en producción: las líneas fusionadas del pedido se indexaban con el índice de
     * ARTÍCULO de las unidades; al fusionar dos artículos en una línea el bulto declaraba las cantidades
     * de otro artículo (más o menos unidades que las que viajan) y la aduana UE ve un valor y unos PID que
     * no son los del paquete.
     */
    private void assertsThatEachParcelDeclaresWhatItCarries(Order order, List<ParcelSplitter.Bin> parcels) {
        for (ParcelSplitter.Bin parcel : parcels) {
            List<OrderDeclaration.Linea> lineas = declaration.parcelLines(order, parcel);
            assertThat(lineas.stream().mapToInt(OrderDeclaration.Linea::quantity).sum())
                    .as("unidades declaradas = unidades del bulto").isEqualTo(parcel.units().size());
            assertThat(lineas.stream().mapToDouble(l -> l.quantity() * l.unitAmount()).sum())
                    .as("valor declarado = valor del bulto").isEqualTo(parcel.valueCents() / 100.0, within(0.01));
            List<String> parcelPids = parcel.units().stream().map(u -> order.getItems().get(u.lineIndex()))
                    .map(i -> products.findById(i.getProductId()).orElseThrow().getExternalId()).distinct()
                    .map(id -> "NX036-" + id).sorted().toList();
            List<String> declaredPids = lineas.stream().flatMap(l -> List.of(l.mpid().split(",")).stream()).sorted()
                    .toList();
            assertThat(declaredPids).as("solo los PID de los artículos que viajan").isEqualTo(parcelPids);
        }
    }

    @Test
    void twoDifferentItemsMergedIntoOneLineDeclareTheirUnitsInOneParcel() {
        OrderItem a = lineWithPid("Knitted cotton t-shirts", "610990", 1, 620, "1011", "1688");
        OrderItem b = lineWithPid("Knitted cotton t-shirts", "610990", 2, 700, "2022", "1688");
        Order order = orderWith(a, b);
        List<ParcelSplitter.Bin> parcels = reparte(order, 0);

        List<OrderDeclaration.Linea> lineas = declaration.parcelLines(order, parcels.get(0));

        assertThat(parcels).hasSize(1);
        assertThat(lineas).singleElement().satisfies(l -> {
            assertThat(l.quantity()).isEqualTo(3);
            assertThat(l.mpid()).isEqualTo("NX036-1011,NX036-2022");
        });
        assertsThatEachParcelDeclaresWhatItCarries(order, parcels);
    }

    @Test
    void threeItemsInTwoParcelsWithASplitMergedLineEachDeclareTheirOwn() {
        // A y B comparten línea (misma partida y descripción); C va aparte. Con 2 unidades por bulto la
        // línea fusionada A+B queda repartida entre los dos bultos.
        OrderItem a = lineWithPid("Knitted cotton t-shirts", "610990", 2, 620, "1011", "1688");
        OrderItem b = lineWithPid("Knitted cotton t-shirts", "610990", 1, 700, "2022", "1688");
        OrderItem c = lineWithPid("Men's woven cotton trousers", "620443", 1, 1240, "3033", "1688");
        Order order = orderWith(a, b, c);
        List<ParcelSplitter.Bin> parcels = reparte(order, 2);

        assertThat(parcels).hasSize(2);
        assertsThatEachParcelDeclaresWhatItCarries(order, parcels);
        // Entre los dos bultos se declaran todas las unidades y todo el valor del pedido, ni más ni menos.
        double total = parcels.stream().flatMap(bu -> declaration.parcelLines(order, bu).stream())
                .mapToDouble(l -> l.quantity() * l.unitAmount()).sum();
        assertThat(total).isEqualTo(2 * 6.20 + 7.00 + 12.40, within(0.01));
        // Los derechos por partida se cuentan por línea de declaración REAL de cada bulto.
        long lineasDeclaradas = parcels.stream().mapToLong(bu -> declaration.parcelLines(order, bu).size()).sum();
        long tariffLinesPerParcel = parcels.stream()
                .mapToLong(bu -> bu.units().stream()
                        .map(u -> order.getItems().get(u.lineIndex()).getDeclaredDescription()).distinct().count())
                .sum();
        assertThat(lineasDeclaradas).isEqualTo(tariffLinesPerParcel);
    }

    @Test
    void theSplitBy2350HappensInsideTheParcelWithoutLosingUnitsOrValue() {
        String externalId = "9".repeat(45) + "0";
        OrderItem[] items = new OrderItem[50];
        for (int i = 0; i < items.length; i++) {
            items[i] = lineWithPid("Knitted cotton t-shirts", "610990", 1, 620, String.format("%s%04d", externalId, i),
                    "1688");
        }
        Order order = orderWith(items);
        List<ParcelSplitter.Bin> parcels = reparte(order, 0);

        List<OrderDeclaration.Linea> lineas = declaration.parcelLines(order, parcels.get(0));

        assertThat(lineas).hasSize(2);
        assertThat(lineas).allSatisfy(l -> assertThat(l.mpid().length()).isLessThanOrEqualTo(2350));
        assertsThatEachParcelDeclaresWhatItCarries(order, parcels);
    }

    @Test
    void aParcelWithoutUnitsOfAnItemDoesNotDeclareIt() {
        OrderItem a = lineWithPid("Knitted cotton t-shirts", "610990", 1, 620, "1011", "1688");
        OrderItem c = lineWithPid("Men's woven cotton trousers", "620443", 1, 1240, "3033", "1688");
        Order order = orderWith(a, c);
        ParcelSplitter.Bin soloC = new ParcelSplitter.Bin(
                declaration.unidadesDe(order).stream().filter(u -> u.lineIndex() == 1).toList(), null, 1240);

        assertThat(declaration.parcelLines(order, soloC)).singleElement()
                .satisfies(l -> assertThat(l.mpid()).isEqualTo("NX036-3033"));
    }

    private OrderItem lineWithPid(String descripcion, String hs, int quantity, int unitCents, String externalId,
            String source) {
        OrderItem item = linea(descripcion, hs, quantity, unitCents);
        ProductEntity p = products.findById(item.getProductId()).orElseThrow();
        p.setExternalId(externalId);
        p.setSource(source);
        return item;
    }

    private Order orderWith(OrderItem... items) {
        Order o = Order.builder().currency("EUR").items(new ArrayList<>(List.of(items))).build();
        o.setId(UUID.randomUUID());
        return o;
    }

    private OrderItem linea(String declaredDescription, String hs, int quantity, int unitCents) {
        UUID productId = UUID.randomUUID();
        ProductEntity p = new ProductEntity();
        p.setId(productId);
        p.setHsCode(hs);
        p.setCountryOfOrigin("CN");
        p.setCustomsMaterial("COTTON");
        p.setCustomsUsage("CASUAL WEAR");
        p.setPackageWeightGrams(200);
        lenient().when(products.findById(productId)).thenReturn(Optional.of(p));
        return OrderItem.builder().productId(productId).declaredDescription(declaredDescription).quantity(quantity)
                .unitPriceCents(unitCents).build();
    }

    private OrderItem lineZh(String declaredDescription, String frozenChinese, String hs, int quantity, int unitCents) {
        UUID productId = UUID.randomUUID();
        ProductEntity p = new ProductEntity();
        p.setId(productId);
        p.setHsCode(hs);
        p.setCountryOfOrigin("CN");
        p.setCustomsMaterial("POLYESTER");
        p.setCustomsUsage("CASUAL WEAR");
        p.setPackageWeightGrams(200);
        p.setTitleZh("蓝色牛仔裤");
        lenient().when(products.findById(productId)).thenReturn(Optional.of(p));
        return OrderItem.builder().productId(productId).declaredDescription(declaredDescription)
                .declaredDescriptionZh(frozenChinese).quantity(quantity).unitPriceCents(unitCents).build();
    }
}
