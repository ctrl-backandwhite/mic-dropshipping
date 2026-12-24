package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ProductSummaryView;
import com.nexaplatform.dropshipping.api.dto.PageResponse;
import com.nexaplatform.dropshipping.api.mapper.CatalogStorefrontReadService;
import com.nexaplatform.dropshipping.api.mapper.ProductListFilters;
import com.nexaplatform.dropshipping.application.service.CartSuggestionService.EfectoEnElEnvio;
import com.nexaplatform.dropshipping.application.service.CartSuggestionService.Linea;
import com.nexaplatform.dropshipping.application.service.CartSuggestionService.Sugerencia;
import com.nexaplatform.dropshipping.application.service.CartSuggestionService.Sugerencias;
import com.nexaplatform.dropshipping.application.service.CatalogDutyBadgeService.DutyBadge;
import com.nexaplatform.dropshipping.application.service.CatalogDutyBadgeService.LineaDeclarada;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El motor que decide qué merece la pena añadir. Se prueba con cifras porque son cifras lo que se le promete a quien
 * está a punto de pagar: el pago simulado cobra 3,00 por bulto y un céntimo por gramo, menos la bolsa de cada producto.
 */
class CartSuggestionServiceTest {

    private static final int REGISTRO = 300;
    private static final int TOPE = 2000;

    private CatalogDutyBadgeService dutyBadges;
    private CatalogStorefrontReadService storefrontRead;
    private CustomsValuationService customsValuation;
    private ShippingQuoteService shippingQuotes;
    private CheckoutPreviewService checkoutPreview;
    private CarrierRateService tarifas;
    private CarrierEligibilityService elegibilidad;
    private FulfillmentRouter router;
    private ProductRepository productRepository;
    private PlatformTransactionManager transacciones;
    private final SimpleTransactionStatus estado = new SimpleTransactionStatus();
    private CartSuggestionService service;

    private final UUID enCarrito = UUID.randomUUID();
    private final UUID grupo = UUID.randomUUID();

    /** El catálogo de la prueba, en el orden en que lo devolvería la base (más vendidos primero). */
    private final Map<UUID, ProductEntity> catalogo = new LinkedHashMap<>();
    private final Map<UUID, Integer> bolsas = new HashMap<>();
    private final Map<UUID, Integer> precios = new HashMap<>();
    private final Map<UUID, Integer> arancelNeto = new HashMap<>();
    private final Set<UUID> mismaLineaDeAduana = new HashSet<>();
    private final Set<UUID> elPagoLoRechaza = new HashSet<>();

    @BeforeEach
    void setUp() {
        PricingCountryHolder.set("ES");
        dutyBadges = Mockito.mock(CatalogDutyBadgeService.class);
        storefrontRead = Mockito.mock(CatalogStorefrontReadService.class);
        customsValuation = Mockito.mock(CustomsValuationService.class);
        shippingQuotes = Mockito.mock(ShippingQuoteService.class);
        checkoutPreview = Mockito.mock(CheckoutPreviewService.class);
        tarifas = Mockito.mock(CarrierRateService.class);
        elegibilidad = Mockito.mock(CarrierEligibilityService.class);
        router = Mockito.mock(FulfillmentRouter.class);
        productRepository = Mockito.mock(ProductRepository.class);
        CurrencyRateService currencyService = Mockito.mock(CurrencyRateService.class);
        transacciones = Mockito.mock(PlatformTransactionManager.class);
        Mockito.when(transacciones.getTransaction(Mockito.any())).thenReturn(estado);
        service = new CartSuggestionService(dutyBadges, storefrontRead, customsValuation, shippingQuotes,
                currencyService, checkoutPreview, tarifas, elegibilidad, router, productRepository, transacciones);

        Mockito.when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(i -> i.getArgument(0));
        Mockito.when(currencyService.formatDisplay(Mockito.any(), Mockito.any()))
                .thenAnswer(i -> i.getArgument(0).toString() + " €");
        Mockito.when(customsValuation.perArticleFeeUsdCents(Mockito.any())).thenReturn(330);
        Mockito.when(customsValuation.deMinimisUsdCentsFor(Mockito.any())).thenReturn(15_000);
        Mockito.when(elegibilidad.admiteCanal(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean()))
                .thenReturn(true);
        Mockito.when(shippingQuotes.topes()).thenReturn(new ParcelAggregator.Topes(TOPE, 0, 8000));
        Mockito.when(shippingQuotes.bultosDe(Mockito.any(), Mockito.anyBoolean()))
                .thenAnswer(i -> bultos(i.<List<ShippingQuoteService.Line>>getArgument(0).stream()
                        .mapToInt(l -> peso(l.productId(), l.variantId()) * l.quantity()).sum()));
        Mockito.when(shippingQuotes.quote(Mockito.any(), Mockito.any())).thenAnswer(i -> {
            int gramos = i.<List<ShippingQuoteService.Line>>getArgument(1).stream()
                    .mapToInt(l -> peso(l.productId(), l.variantId()) * l.quantity()).sum();
            return new ShippingQuote(true, "ES", REGISTRO + gramos, "YUNEXPRESS", "Ropa", 5, 9, "EU", List.of());
        });
        Mockito.when(router.pesoFacturable(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(i -> i.<ParcelSpec>getArgument(3).weightGrams());
        Mockito.when(checkoutPreview.compute(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(i -> cobra(i.getArgument(2)));

        Mockito.when(dutyBadges.lineasDe(Mockito.any())).thenReturn(List.of(new LineaDeclarada(grupo, "CN")));
        Mockito.when(dutyBadges.badgesFor(Mockito.any(), Mockito.any(), Mockito.any())).thenAnswer(i -> {
            Map<UUID, DutyBadge> salida = new HashMap<>();
            for (UUID id : i.<List<UUID>>getArgument(1)) {
                salida.put(id, new DutyBadge(mismaLineaDeAduana.contains(id) ? 0 : 330, "", grupo, false));
            }
            return salida;
        });
        Mockito.when(storefrontRead.productListFull(Mockito.anyInt(), Mockito.anyInt(), Mockito.any(),
                Mockito.any(ProductListFilters.class), Mockito.any())).thenAnswer(i -> {
                    List<ProductSummaryView> vistas = catalogo.keySet().stream().filter(mismaLineaDeAduana::contains)
                            .map(this::vista).toList();
                    return new PageResponse<>(vistas, 0, 12, vistas.size(), 1);
                });
        Mockito.when(storefrontRead.summaryFor(Mockito.any(), Mockito.any()))
                .thenAnswer(i -> vista(i.<ProductEntity>getArgument(0).getId()));
        Mockito.when(productRepository.findAllById(Mockito.any())).thenAnswer(i -> {
            List<ProductEntity> salida = new ArrayList<>();
            i.<Iterable<UUID>>getArgument(0).forEach(id -> salida.add(catalogo.get(id)));
            return salida;
        });
        Mockito.when(productRepository.findQueCabenEnElPaquete(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean(),
                Mockito.any(), Mockito.anyBoolean(), Mockito.any())).thenAnswer(i -> {
                    int gramos = i.getArgument(1);
                    Collection<UUID> fuera = i.getArgument(3);
                    return catalogo.values().stream()
                            .filter(p -> p.getWeightGrams() <= gramos && !fuera.contains(p.getId())).toList();
                });
    }

    @AfterEach
    void limpia() {
        PricingCountryHolder.clear();
    }

    private static List<ParcelSpec> bultos(int gramos) {
        List<ParcelSpec> salida = new ArrayList<>();
        for (int resto = gramos; resto > 0; resto -= TOPE) {
            salida.add(ParcelSpec.ofWeight(Math.min(resto, TOPE)));
        }
        return salida;
    }

    private int peso(UUID id, UUID variante) {
        ProductEntity p = catalogo.get(id);
        ProductVariantEntity v = p.getVariants().stream().filter(x -> x.getId().equals(variante)).findFirst()
                .orElse(null);
        return ParcelAggregator.unitWeightGrams(p, v);
    }

    /** El pago simulado: registro por bulto + 1 céntimo por gramo, menos las bolsas. */
    private CheckoutPreviewService.Preview cobra(List<CheckoutPreviewService.Line> lineas) {
        if (lineas.stream().anyMatch(l -> elPagoLoRechaza.contains(l.productId()))) {
            throw new IllegalStateException("el pago no admite este carrito");
        }
        int gramos = lineas.stream().mapToInt(l -> peso(l.productId(), l.variantId()) * l.quantity()).sum();
        int tarifa = REGISTRO * bultos(gramos).size() + gramos;
        int bolsa = lineas.stream().mapToInt(l -> bolsas.getOrDefault(l.productId(), 0) * l.quantity()).sum();
        int cubierto = Math.min(bolsa, tarifa);
        int arancel = lineas.stream().mapToInt(l -> arancelNeto.getOrDefault(l.productId(), 0)).sum();
        int subtotal = lineas.stream().mapToInt(l -> precios.get(l.productId()) * l.quantity()).sum();
        CustomsValuationService.CustomsValuation aduana = Mockito.mock(CustomsValuationService.CustomsValuation.class);
        CheckoutTotalsService.CheckoutTotals totales = new CheckoutTotalsService.CheckoutTotals(tarifa, arancel,
                tarifa - cubierto + arancel, 0, 0, aduana, cubierto, 0);
        ShippingOption opcion = new ShippingOption("FZZXR", "Ropa", tarifa, 5, 9, "YUNEXPRESS");
        return new CheckoutPreviewService.Preview(
                new ShippingQuote(true, "ES", tarifa, "YUNEXPRESS", "Ropa", 5, 9, "EU", List.of(opcion)), subtotal, 0,
                0, 0, 0, null, null, null, null, null, totales, null, null, null, List.of(), opcion, bolsa);
    }

    private UUID producto(UUID id, int gramos, int bolsa) {
        ProductEntity p = new ProductEntity();
        p.setId(id);
        p.setWeightGrams(gramos);
        p.setMoq(1);
        p.setBatteryType("NONE");
        p.setHsCode("611595");
        p.setVariants(new ArrayList<>());
        catalogo.put(id, p);
        bolsas.put(id, bolsa);
        precios.put(id, 1_000);
        return id;
    }

    private UUID producto(int gramos, int bolsa) {
        return producto(UUID.randomUUID(), gramos, bolsa);
    }

    private UUID variante(UUID producto, int gramos) {
        ProductVariantEntity v = new ProductVariantEntity();
        v.setId(UUID.randomUUID());
        v.setWeightGrams(gramos);
        v.setActive(true);
        catalogo.get(producto).getVariants().add(v);
        return v.getId();
    }

    private ProductSummaryView vista(UUID id) {
        return new ProductSummaryView(id, id.toString(), "Producto", "http://img", null, null, null, 0, 0, null, null,
                null, BigDecimal.valueOf(precios.get(id)).movePointLeft(2), null, null, null, null, null, false, null,
                null, null, null, null, null, false, false);
    }

    private Sugerencias consulta() {
        return service.para(List.of(new Linea(enCarrito, null, 1)), "es");
    }

    private static List<UUID> ids(Sugerencias s) {
        return s.items().stream().map(Sugerencia::id).toList();
    }

    @Test
    @DisplayName("Con el carrito vacío no hay paquete ni sugerencias")
    void carritoVacio() {
        assertTrue(service.para(List.of(), "es").items().isEmpty());
        assertNull(service.para(null, "es").paquete());
    }

    @Test
    @DisplayName("Pagando el envío: 70 g cuestan 3,70 y añadir 30 g suma exactamente 0,30")
    void pagandoElEnvio() {
        producto(enCarrito, 70, 0);
        UUID ligero = producto(30, 0);

        Sugerencias salida = consulta();

        assertEquals(70, salida.paquete().pesoGramos());
        assertEquals(1_930, salida.paquete().gramosLibres());
        assertEquals(1, salida.paquete().bultos());
        assertFalse(salida.paquete().envioGratis());
        assertEquals("3.70 €", salida.paquete().envioFormatted());
        // En España cada gramo cuenta: prometer «sin pagar más» sería falso.
        assertNull(salida.paquete().gramosSinPagarMas());
        Sugerencia s = salida.items().getFirst();
        assertEquals(ligero, s.id());
        assertEquals(30, s.pesoGramos());
        assertEquals(EfectoEnElEnvio.SUBE, s.efecto());
        assertEquals("0.30 €", s.diferenciaFormatted());
        // Por separado pagaría otra vez el cargo fijo.
        assertEquals("3.30 €", s.shippingAloneFormatted());
    }

    @Test
    @DisplayName("Con el envío cubierto, lo sugerido sigue gratis y no enseña ningún importe")
    void envioCubierto() {
        producto(enCarrito, 70, 400);
        producto(30, 330);

        Sugerencias salida = consulta();

        assertTrue(salida.paquete().envioGratis());
        assertEquals("0.00 €", salida.paquete().envioFormatted());
        assertEquals(EfectoEnElEnvio.SIGUE_GRATIS, salida.items().getFirst().efecto());
        assertNull(salida.items().getFirst().diferenciaFormatted());
    }

    @Test
    @DisplayName("Con el envío gratis, lo que lo quitaría no se sugiere")
    void noQuitaElEnvioGratis() {
        producto(enCarrito, 70, 400);
        // Pesa 900 g y no trae bolsa: el pedido pasaría a pagar envío.
        producto(900, 0);

        assertTrue(consulta().items().isEmpty());
    }

    @Test
    @DisplayName("Un producto con su propia bolsa puede bajar el envío, o dejarlo gratis")
    void bajaOQuedaGratis() {
        producto(enCarrito, 70, 0);
        UUID baja = producto(30, 100);
        UUID gratis = producto(40, 900);

        Sugerencias salida = consulta();

        assertEquals(List.of(gratis, baja), ids(salida));
        assertEquals(EfectoEnElEnvio.QUEDA_GRATIS, salida.items().get(0).efecto());
        assertEquals(EfectoEnElEnvio.BAJA, salida.items().get(1).efecto());
        assertEquals("0.70 €", salida.items().get(1).diferenciaFormatted());
    }

    @Test
    @DisplayName("Donde hay escalones dice cuánto cabe sin pagar más y busca primero lo que cabe ahí")
    void destinoConEscalones() {
        producto(enCarrito, 170, 0);
        UUID pesado = producto(500, 0);
        UUID cabe = producto(25, 0);
        Mockito.when(tarifas.gramosAlMismoPrecio("YUNEXPRESS", "FZZXR", "ES", 170)).thenReturn(30);

        Sugerencias salida = consulta();

        assertEquals(30, salida.paquete().gramosSinPagarMas());
        assertEquals(List.of(cabe, pesado), ids(salida));
    }

    @Test
    @DisplayName("Un escalón de diez gramos no se anuncia: no hay nada que quepa ahí")
    void escalonInutil() {
        producto(enCarrito, 105, 0);
        Mockito.when(tarifas.gramosAlMismoPrecio(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt()))
                .thenReturn(5);

        assertNull(consulta().paquete().gramosSinPagarMas());
    }

    @Test
    @DisplayName("Cuenta la variante MÁS pesada: una talla grande no puede abrir otro paquete")
    void mandaLaVarianteMasPesada() {
        producto(enCarrito, 1_800, 0);
        UUID abrigo = producto(150, 0);
        variante(abrigo, 150);
        variante(abrigo, 350);
        UUID calcetin = producto(100, 0);
        variante(calcetin, 90);
        variante(calcetin, 100);

        Sugerencias salida = consulta();

        assertEquals(200, salida.paquete().gramosLibres());
        assertEquals(List.of(calcetin), ids(salida));
        assertTrue(salida.items().getFirst().conVariantes());
        assertEquals(100, salida.items().getFirst().pesoGramos());
    }

    @Test
    @DisplayName("Más de un bulto: dice cuántos y el hueco del que tiene más sitio")
    void variosBultos() {
        producto(enCarrito, 1_500, 0);

        Sugerencias salida = service.para(List.of(new Linea(enCarrito, null, 2)), "es");

        assertEquals(2, salida.paquete().bultos());
        assertEquals(3_000, salida.paquete().pesoGramos());
        assertEquals(1_000, salida.paquete().gramosLibres());
    }

    @Test
    @DisplayName("El hueco cuenta el volumen: un bulto grande y ligero no está medio vacío")
    void elVolumenOcupa() {
        producto(enCarrito, 500, 0);
        Mockito.doReturn(List.of(new ParcelSpec(500, 280, 200, 200, false))).when(shippingQuotes)
                .bultosDe(Mockito.any(), Mockito.anyBoolean());

        // 280 x 200 x 200 / 8000 = 1.400 g ocupados, aunque pese 500.
        assertEquals(600, consulta().paquete().gramosLibres());
        assertEquals(500, consulta().paquete().pesoGramos());
    }

    /** Una chaqueta de 300 g en un paquete ya abultado abre otro: seis así seguidas dejaban la cesta sin sugerencias. */
    @Test
    @DisplayName("Lo que no cabe por volumen no gasta comprobaciones: se llega a lo que sí cabe")
    void loVoluminosoNoGastaComprobaciones() {
        producto(enCarrito, 500, 0);
        Mockito.doReturn(List.of(new ParcelSpec(500, 280, 200, 200, false))).when(shippingQuotes)
                .bultosDe(Mockito.any(), Mockito.anyBoolean());
        for (int i = 0; i < 8; i++) {
            ProductEntity abulta = catalogo.get(producto(300 - i, 0));
            abulta.setLengthMm(300);
            abulta.setWidthMm(250);
            abulta.setHeightMm(100);
        }
        ProductEntity fino = catalogo.get(producto(20, 0));
        fino.setLengthMm(200);
        fino.setWidthMm(150);
        fino.setHeightMm(20);

        assertEquals(List.of(fino.getId()), ids(consulta()));
        Mockito.verify(checkoutPreview, Mockito.times(2)).compute(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
    }

    @Test
    @DisplayName("Lo que no suma arancel va delante, y se dice lo que suma el que sí")
    void primeroLoQueNoSumaArancel() {
        producto(enCarrito, 70, 0);
        UUID otraPartida = producto(20, 0);
        arancelNeto.put(otraPartida, 500);
        UUID misma = producto(60, 0);
        mismaLineaDeAduana.add(misma);

        Sugerencias salida = consulta();

        assertEquals(List.of(misma, otraPartida), ids(salida));
        assertEquals(CartSuggestionService.POR_ARANCEL, salida.items().get(0).motivo());
        assertEquals("0.00 €", salida.items().get(0).dutyExtraFormatted());
        assertNull(salida.items().get(0).arancelExtraFormatted());
        assertEquals(CartSuggestionService.POR_ENVIO, salida.items().get(1).motivo());
        assertEquals("5.00 €", salida.items().get(1).arancelExtraFormatted());
    }

    @Test
    @DisplayName("Sin arancel por partida o sin grupo aprobado, también dice el peso y sugiere")
    void fueraDeLaUnion() {
        producto(enCarrito, 70, 0);
        producto(30, 0);
        Mockito.when(customsValuation.perArticleFeeUsdCents(Mockito.any())).thenReturn(0);

        Sugerencias salida = consulta();

        assertEquals(1, salida.items().size());
        assertNotNull(salida.paquete());
        // El dato del globo del asistente habla de aduana: ahí no se rellena.
        assertNull(salida.gramosLibres());
        assertNull(salida.otroBultoFormatted());
    }

    @Test
    @DisplayName("No propone batería, ni pedido mínimo, ni lo que no admite la línea del carrito")
    void noProponeLoQueCambiaElEnvio() {
        producto(enCarrito, 70, 0);
        catalogo.get(producto(20, 0)).setBatteryType("BUILT_IN");
        catalogo.get(producto(21, 0)).setMoq(3);
        ProductEntity taza = catalogo.get(producto(22, 0));
        Mockito.when(
                elegibilidad.admiteCanal(Mockito.any(), Mockito.any(), Mockito.eq(List.of(taza)), Mockito.anyBoolean()))
                .thenReturn(false);

        assertTrue(consulta().items().isEmpty());
    }

    @Test
    @DisplayName("Nunca sugiere algo que acerque el pedido a los 150 EUR, contando lo que se paga de verdad")
    void nuncaCruzaElUmbral() {
        producto(enCarrito, 70, 0);
        precios.put(enCarrito, 14_000);
        UUID cabe = producto(30, 0);
        precios.put(cabe, 400);
        UUID cruza = producto(30, 0);
        precios.put(cruza, 1_000);

        assertEquals(List.of(cabe), ids(consulta()));
    }

    @Test
    @DisplayName("Si el pago rechaza a un candidato, cae ese y no los demás")
    void unCandidatoRechazadoNoTumbaElResto() {
        producto(enCarrito, 70, 0);
        elPagoLoRechaza.add(producto(20, 0));
        UUID bueno = producto(30, 0);

        assertEquals(List.of(bueno), ids(consulta()));
    }

    @Test
    @DisplayName("Si el carrito no se puede cotizar no se enseña nada: sin cuenta no hay promesa")
    void carritoSinCotizacion() {
        producto(enCarrito, 70, 0);
        elPagoLoRechaza.add(enCarrito);

        Sugerencias salida = consulta();

        assertNull(salida.paquete());
        assertTrue(salida.items().isEmpty());
    }

    @Test
    @DisplayName("Para en cuanto tiene tres que no suman arancel: cada comprobación hace esperar a quien compra")
    void paraConTresBuenos() {
        producto(enCarrito, 70, 0);
        for (int i = 0; i < 20; i++) {
            producto(10 + i, 0);
        }

        assertEquals(3, consulta().items().size());
        // El carrito y los tres elegidos.
        Mockito.verify(checkoutPreview, Mockito.times(4)).compute(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
    }

    /** En PRO, con el cambio del 24-dic, 5 EUR de arancel y 5 de subvención no casaban por un céntimo. */
    @Test
    @DisplayName("Un céntimo de redondeo no es arancel: ni se anuncia ni hace seguir buscando")
    void unCentimoNoEsArancel() {
        producto(enCarrito, 70, 0);
        for (int i = 0; i < 6; i++) {
            arancelNeto.put(producto(10 + i, 0), 1);
        }

        Sugerencias salida = consulta();

        assertEquals(3, salida.items().size());
        salida.items().forEach(s -> assertNull(s.arancelExtraFormatted()));
        Mockito.verify(checkoutPreview, Mockito.times(4)).compute(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
    }

    @Test
    @DisplayName("Si todos suman arancel busca algo mejor, pero nunca con más de seis comprobaciones")
    void nuncaMasDeSeis() {
        producto(enCarrito, 70, 0);
        for (int i = 0; i < 20; i++) {
            arancelNeto.put(producto(10 + i, 0), 500);
        }

        assertEquals(3, consulta().items().size());
        Mockito.verify(checkoutPreview, Mockito.times(7)).compute(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
    }

    @Test
    @DisplayName("Donde se cobra arancel por partida pide antes lo que lo lleva cubierto; donde no, los más vendidos")
    void primeroLoQueLlevaElArancelCubierto() {
        producto(enCarrito, 70, 0);

        consulta();
        Mockito.when(customsValuation.perArticleFeeUsdCents(Mockito.any())).thenReturn(0);
        consulta();

        InOrder orden = Mockito.inOrder(productRepository);
        orden.verify(productRepository).findQueCabenEnElPaquete(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean(),
                Mockito.any(), Mockito.eq(true), Mockito.any());
        orden.verify(productRepository).findQueCabenEnElPaquete(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean(),
                Mockito.any(), Mockito.eq(false), Mockito.any());
    }

    @Test
    @DisplayName("Solo lee: la transacción se deshace siempre, y así un candidato rechazado no la hace fallar al cerrar")
    void nuncaConfirma() {
        producto(enCarrito, 70, 0);

        consulta();

        assertTrue(estado.isRollbackOnly());
    }

    @Test
    @DisplayName("Lo que ya está en el carrito no se sugiere, ni por aduana ni por peso")
    void noRepiteLoQueYaLleva() {
        producto(enCarrito, 70, 0);
        mismaLineaDeAduana.add(enCarrito);

        assertTrue(consulta().items().isEmpty());
    }
}
