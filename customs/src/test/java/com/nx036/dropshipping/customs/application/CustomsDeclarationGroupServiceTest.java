package com.nx036.dropshipping.customs.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.CustomsDeclarationGroupEntity;
import com.nx036.dropshipping.customs.infrastructure.persistence.repository.CustomsDeclarationGroupRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * De dónde sale la descripción con la que se declara un producto en la aduana.
 *
 * <p>El derecho de 3 EUR se cobra por LÍNEA de declaración, y lo que separa una línea de otra es la
 * terna clasificación + descripción + origen. Hasta ahora cada producto viajaba con su propio título,
 * así que dos productos distintos eran siempre dos líneas aunque compartieran partida: unas zapatillas
 * y unos boxers pagaban 5,99 EUR sobre 9,90 EUR de mercancía.
 *
 * <p>Lo que se prueba aquí es <b>cuándo se agrupa y cuándo no</b>, que es dinero en las dos direcciones:
 * agrupar sin permiso cobraría de menos y la diferencia la pondría el comercio al despachar; no agrupar
 * cuando se debe cobra de más al cliente.
 */
@ExtendWith(MockitoExtension.class)
class CustomsDeclarationGroupServiceTest {

    @Mock
    CustomsDeclarationGroupRepository groupRepository;
    @Mock
    CustomsValuationService customsValuation;

    @InjectMocks
    CustomsDeclarationGroupService service;

    @BeforeEach
    void switchedOn() {
        ReflectionTestUtils.setField(service, "groupingActive", true);
    }

    @Test
    void usesTheGroupDescriptionWhenApproved() {
        ProductEntity p = productWith("620443", "Cotton", "Casual wear", "Blue denim jeans");
        when(groupRepository.findByHs6AndMaterialAndUsageCode("620443", "COTTON", "CASUAL WEAR"))
                .thenReturn(Optional.of(CustomsDeclarationGroupEntity.builder().ename("Men's woven cotton trousers")
                        .approvedAt(Instant.now()).build()));

        assertThat(service.describeFor(p)).isEqualTo("Men's woven cotton trousers");
    }

    @Test
    void withoutApprovalItStillUsesTheProductTitle() {
        // Un grupo sin aprobar NO agrupa: cada producto es su propia línea y se cobra de más, nunca de
        // menos. Es la salvaguarda que impide que cargar productos abarate el arancel por accidente.
        ProductEntity p = productWith("620443", "Cotton", "Casual wear", "Blue denim jeans");
        when(groupRepository.findByHs6AndMaterialAndUsageCode("620443", "COTTON", "CASUAL WEAR"))
                .thenReturn(Optional.of(CustomsDeclarationGroupEntity.builder().ename("Men's woven cotton trousers")
                        .approvedAt(null).build()));

        assertThat(service.describeFor(p)).isEqualTo("Blue denim jeans");
    }

    @Test
    void withoutGroupItUsesTheProductTitle() {
        ProductEntity p = productWith("620443", "Cotton", "Casual wear", "Blue denim jeans");
        when(groupRepository.findByHs6AndMaterialAndUsageCode(any(), any(), any())).thenReturn(Optional.empty());

        assertThat(service.describeFor(p)).isEqualTo("Blue denim jeans");
    }

    @Test
    void withoutValidTariffLineItDoesNotEvenQueryTheGroup() {
        // Sin código HS no se agrupa con nadie: agruparlo sería atribuirle una clasificación que nadie
        // ha verificado, y de eso responde el declarante ante la aduana.
        ProductEntity p = productWith("62", "Cotton", "Casual wear", "Blue denim jeans");

        assertThat(service.describeFor(p)).isEqualTo("Blue denim jeans");
        verifyNoInteractions(groupRepository);
    }

    @Test
    void theTripleIsNormalizedBeforeSearching() {
        // «Cotton» y «  cotton » son el mismo material descrito por dos personas distintas. Tratarlos
        // como grupos separados partiría en dos un grupo que la aduana cuenta como uno.
        ProductEntity p = productWith("6204431234", "  cotton ", "casual  wear", "Blue denim jeans");
        when(groupRepository.findByHs6AndMaterialAndUsageCode("620443", "COTTON", "CASUAL WEAR"))
                .thenReturn(Optional.of(CustomsDeclarationGroupEntity.builder().ename("Men's woven cotton trousers")
                        .approvedAt(Instant.now()).build()));

        assertThat(service.describeFor(p)).isEqualTo("Men's woven cotton trousers");
    }

    // ---------- apagado: por país, general, y por fin del régimen ----------

    @Test
    void withTheCountrySwitchOffThatDestinationDoesNotGroup() {
        // Si una aduana concreta contase distinto hay que poder sacar ese destino sin parar los otros 26.
        ProductEntity p = productWith("620443", "Cotton", "Casual wear", "Blue denim jeans");
        when(customsValuation.groupsDeclarationLinesFor("FR")).thenReturn(false);

        assertThat(service.describeFor(p, "FR")).isEqualTo("Blue denim jeans");
        verifyNoInteractions(groupRepository);
    }

    @Test
    void withTheGlobalSwitchOffNoDestinationIsGrouped() {
        // Para apagarlo en caliente por variable de entorno, sin desplegar.
        ReflectionTestUtils.setField(service, "groupingActive", false);
        ProductEntity p = productWith("620443", "Cotton", "Casual wear", "Blue denim jeans");

        assertThat(service.describeFor(p, "ES")).isEqualTo("Blue denim jeans");
        verifyNoInteractions(groupRepository);
    }

    @Test
    void ifTheCountryDoesNotChargePerItemItTurnsItselfOff() {
        // El derecho de 3 EUR CADUCA el 1-jul-2028. Cuando termine bastará con poner el importe a cero
        // en los 27 países: sin importe no hay nada que agrupar. Un interruptor de interfaz aparte sería
        // una segunda fuente de verdad que alguien olvidaría mover.
        when(customsValuation.groupsDeclarationLinesFor("ES")).thenReturn(true);
        when(customsValuation.perArticleFeeUsdCents("ES")).thenReturn(0);
        ProductEntity p = productWith("620443", "Cotton", "Casual wear", "Blue denim jeans");

        assertThat(service.describeFor(p, "ES")).isEqualTo("Blue denim jeans");
        verifyNoInteractions(groupRepository);
    }

    @Test
    void turningOffDoesNotDeleteApprovedGroups() {
        // Al volver a encenderlo tiene que seguir funcionando sin repetir la aprobación de 185 grupos.
        ReflectionTestUtils.setField(service, "groupingActive", false);

        service.describeFor(productWith("620443", "Cotton", "Casual wear", "Blue denim jeans"), "ES");

        verify(groupRepository, never()).delete(any());
        verify(groupRepository, never()).save(any());
    }

    @Test
    void withEverythingOnAndApprovedGroupItGroups() {
        when(customsValuation.groupsDeclarationLinesFor("ES")).thenReturn(true);
        when(customsValuation.perArticleFeeUsdCents("ES")).thenReturn(350);
        when(groupRepository.findByHs6AndMaterialAndUsageCode("620443", "COTTON", "CASUAL WEAR"))
                .thenReturn(Optional.of(CustomsDeclarationGroupEntity.builder().ename("Men's woven cotton trousers")
                        .approvedAt(Instant.now()).build()));
        ProductEntity p = productWith("620443", "Cotton", "Casual wear", "Blue denim jeans");

        assertThat(service.describeFor(p, "ES")).isEqualTo("Men's woven cotton trousers");
    }

    @Test
    void aMaterialLongerThanTheColumnIsSearchedTruncated() {
        // La columna de la clave admite 120 caracteres y el catálogo trae materiales de hasta 255. Si la
        // búsqueda pidiera el texto entero contra una fila que guarda el trozo, el grupo no se encontraría
        // NUNCA: la agrupación dejaría de aplicarse sin dar un solo error y se cobrarían 3 EUR de más por
        // producto. Los dos lados —siembra y resolución— recortan aquí, que es el único sitio común.
        String materialLargo = "COTTON ".repeat(30).trim();
        ProductEntity p = productWith("620443", materialLargo, "Casual wear", "Blue denim jeans");
        when(groupRepository.findByHs6AndMaterialAndUsageCode(eq("620443"), argThat(m -> m.length() == 120),
                eq("CASUAL WEAR")))
                .thenReturn(Optional.of(CustomsDeclarationGroupEntity.builder()
                        .ename("Women's or girls' dresses, of synthetic fibres").approvedAt(Instant.now()).build()));

        assertThat(service.describeFor(p)).isEqualTo("Women's or girls' dresses, of synthetic fibres");
    }

    @Test
    void theGroupChineseGoesWithTheGroupEnglish() {
        // La línea fusionada lleva UN EName y UN CName. Si el inglés es el genérico del grupo y el chino
        // el título concreto del primer producto que cayó en la línea, la misma línea de la declaración
        // dice dos cosas distintas en los dos idiomas — y el CName es campo que el transportista valida.
        ProductEntity p = productWith("620443", "Polyester", "Casual wear", "Blue denim jeans");
        when(customsValuation.groupsDeclarationLinesFor("ES")).thenReturn(true);
        when(customsValuation.perArticleFeeUsdCents("ES")).thenReturn(300);
        when(groupRepository.findByHs6AndMaterialAndUsageCode("620443", "POLYESTER", "CASUAL WEAR")).thenReturn(Optional
                .of(CustomsDeclarationGroupEntity.builder().ename("Women's or girls' dresses, of synthetic fibres")
                        .cname("女式合成纤维制连衣裙").approvedAt(Instant.now()).build()));

        assertThat(service.describeZhFor(p, "ES")).isEqualTo("女式合成纤维制连衣裙");
    }

    @Test
    void withoutApprovalThereIsNoGroupChinese() {
        // Si el grupo no agrupa, el inglés será el del producto: devolver aquí el chino del grupo volvería
        // a descuadrar los dos idiomas de la línea, ahora al revés.
        ProductEntity p = productWith("620443", "Polyester", "Casual wear", "Blue denim jeans");
        when(customsValuation.groupsDeclarationLinesFor("ES")).thenReturn(true);
        when(customsValuation.perArticleFeeUsdCents("ES")).thenReturn(300);
        when(groupRepository.findByHs6AndMaterialAndUsageCode("620443", "POLYESTER", "CASUAL WEAR")).thenReturn(Optional
                .of(CustomsDeclarationGroupEntity.builder().ename("Women's or girls' dresses, of synthetic fibres")
                        .cname("女式合成纤维制连衣裙").approvedAt(null).build()));

        assertThat(service.describeZhFor(p, "ES")).isNull();
    }

    @Test
    void chineseWithoutIdeogramsIsNotDeclared() {
        // YunExpress rechaza la guía si el CName no lleva ideogramas. Un grupo aprobado con el chino a
        // medio escribir tumbaría todos los envíos de esa partida; se prefiere el respaldo de siempre.
        ProductEntity p = productWith("620443", "Polyester", "Casual wear", "Blue denim jeans");
        when(customsValuation.groupsDeclarationLinesFor("ES")).thenReturn(true);
        when(customsValuation.perArticleFeeUsdCents("ES")).thenReturn(300);
        when(groupRepository.findByHs6AndMaterialAndUsageCode("620443", "POLYESTER", "CASUAL WEAR")).thenReturn(Optional
                .of(CustomsDeclarationGroupEntity.builder().ename("Women's or girls' dresses, of synthetic fibres")
                        .cname("Dresses").approvedAt(Instant.now()).build()));

        assertThat(service.describeZhFor(p, "ES")).isNull();
    }

    @Test
    void withGroupingOffInTheCountryThereIsNoGroupChineseEither() {
        ProductEntity p = productWith("620443", "Polyester", "Casual wear", "Blue denim jeans");
        when(customsValuation.groupsDeclarationLinesFor("ES")).thenReturn(false);

        assertThat(service.describeZhFor(p, "ES")).isNull();
        verifyNoInteractions(groupRepository);
    }

    private static ProductEntity productWith(String hs, String material, String uso, String titleEn) {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        p.setHsCode(hs);
        p.setCountryOfOrigin("CN");
        p.setCustomsMaterial(material);
        p.setCustomsUsage(uso);
        if (titleEn != null) {
            ProductTranslationEntity en = new ProductTranslationEntity();
            en.setLanguage("en");
            en.setTitle(titleEn);
            p.setTranslations(List.of(en));
        }
        return p;
    }
}
