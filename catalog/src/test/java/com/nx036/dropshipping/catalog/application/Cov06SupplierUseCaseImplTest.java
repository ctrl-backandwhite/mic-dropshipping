package com.nx036.dropshipping.catalog.application;

import com.nx036.dropshipping.catalog.application.usecase.SupplierUseCase;
import com.nx036.dropshipping.catalog.application.usecase.impl.SupplierUseCaseImpl;
import com.nx036.dropshipping.catalog.domain.model.Supplier;
import com.nx036.dropshipping.catalog.domain.repository.SupplierRepository;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.SupplierIndexer;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.SupplierSearchService;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.SupplierSearchService.IndexedSupplier;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.SupplierEntityMapper;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Alta, edición, baja y listado de proveedores del panel de administración, más los KPIs derivados de
 * la valoración que se pintan en la ficha.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov06SupplierUseCaseImplTest {

    @Mock
    SupplierRepository supplierRepository;
    @Mock
    SupplierIndexer supplierIndexer;
    @Mock
    SupplierSearchService supplierSearchService;
    @Mock
    SupplierEntityMapper supplierEntityMapper;
    @Mock
    com.nx036.dropshipping.catalog.infrastructure.persistence.repository.SupplierRepository jpaSupplierRepository;
    @Mock
    EntityManager em;
    @Mock
    Query countQuery;
    @Mock
    TypedQuery<Long> productsQuery;

    @InjectMocks
    SupplierUseCaseImpl useCase;

    @BeforeEach
    void prepare() {
        // El EntityManager entra por @PersistenceContext (inyección de campo): Mockito solo resuelve el
        // constructor, así que hay que ponerlo a mano o quedaría nulo.
        ReflectionTestUtils.setField(useCase, "em", em);
        when(em.createQuery(anyString())).thenReturn(countQuery);
        when(countQuery.getResultList()).thenReturn(List.of());
        when(em.createQuery(anyString(), eq(Long.class))).thenReturn(productsQuery);
        when(productsQuery.setParameter(anyString(), any())).thenReturn(productsQuery);
    }

    /* ------------------------------ KPIs derivados de la valoración ------------------------------ */

    /** Sin valoración se asume 4,0: los KPIs de la ficha nunca salen vacíos ni revientan por el nulo. */
    @Test
    void aSupplierWithoutRatingIsTreatedAsFourStars() {
        Supplier withoutRating = Supplier.builder().id(UUID.randomUUID()).build();
        when(supplierRepository.findAll()).thenReturn(List.of(withoutRating));

        Supplier result = useCase.findAll().get(0);

        assertThat(result.getOnTimePct()).isEqualTo(92);
        assertThat(result.getDefectRate()).isEqualTo(0.8);
        assertThat(result.getResponseHours()).isEqualTo(24);
        assertThat(result.getLeadTimeDays()).isEqualTo(14);
    }

    /** Tramo "excelente" (>= 4,7): los mejores valores de respuesta y plazo de entrega. */
    @Test
    void anExcellentSupplierGetsTheBestIndicators() {
        Supplier top = Supplier.builder().id(UUID.randomUUID()).rating(new BigDecimal("5.0")).build();
        when(supplierRepository.findAll()).thenReturn(List.of(top));

        Supplier result = useCase.findAll().get(0);

        assertThat(result.getOnTimePct()).isEqualTo(100);
        assertThat(result.getDefectRate()).isZero();
        assertThat(result.getResponseHours()).isEqualTo(4);
        assertThat(result.getLeadTimeDays()).isEqualTo(3);
    }

    /** Tramo intermedio "bueno" (>= 4,3 y < 4,7): valores medios, no los de excelente. */
    @Test
    void aGoodSupplierFallsInTheMiddleTier() {
        Supplier goodCode = Supplier.builder().id(UUID.randomUUID()).rating(new BigDecimal("4.5")).build();
        when(supplierRepository.findAll()).thenReturn(List.of(goodCode));

        Supplier result = useCase.findAll().get(0);

        assertThat(result.getResponseHours()).isEqualTo(12);
        assertThat(result.getLeadTimeDays()).isEqualTo(7);
        assertThat(result.getDefectRate()).isEqualTo(0.4);
    }

    /** El número de productos sale de una sola consulta agrupada; el proveedor sin productos va a 0. */
    @Test
    void theProductCountIsFilledPerSupplierAndZeroIfNone() {
        UUID withProducts = UUID.randomUUID();
        UUID withoutProducts = UUID.randomUUID();
        when(countQuery.getResultList()).thenReturn(List.<Object[]>of(new Object[]{withProducts, 12L}));
        when(supplierRepository.findAll()).thenReturn(
                List.of(Supplier.builder().id(withProducts).build(), Supplier.builder().id(withoutProducts).build()));

        List<Supplier> result = useCase.findAll();

        assertThat(result.get(0).getProductCount()).isEqualTo(12);
        assertThat(result.get(1).getProductCount()).isZero();
    }

    /* ------------------------------ listado paginado ------------------------------ */

    /** Con el índice disponible la página se sirve de ahí y NO se consulta la base de datos. */
    @Test
    void thePageIsServedFromTheIndexWhenAvailable() {
        IndexedSupplier row = new IndexedSupplier(UUID.randomUUID(), "ext-1", "Fábrica", "工厂", "CN", "Yiwu",
                new BigDecimal("4.8"), 6, true, false, 33);
        when(supplierSearchService.pageFromIndex(null, null, null, 0, 20))
                .thenReturn(Optional.of(new SupplierSearchService.IndexedPage(List.of(row), 1)));

        SupplierUseCase.SupplierPage currentPage = useCase.pageAdmin(null, null, null, 0, 20);

        assertThat(currentPage.total()).isEqualTo(1);
        assertThat(currentPage.items().get(0).getProductCount()).isEqualTo(33);
        assertThat(currentPage.items().get(0).getResponseHours()).isEqualTo(4); // KPIs también sobre el índice
        verify(jpaSupplierRepository, never()).findAll(any(Pageable.class));
    }

    /**
     * Índice caído: se cae a SQL paginado ordenado por fecha de alta descendente. Una página negativa se
     * normaliza a 0 en vez de propagar el error de {@code PageRequest}.
     */
    @Test
    void withoutIndexItFallsBackToPagedSqlAndNegativePageIsNormalized() {
        when(supplierSearchService.pageFromIndex(any(), any(), any(), anyInt(), anyInt())).thenReturn(Optional.empty());
        SupplierEntity entity = new SupplierEntity();
        UUID id = UUID.randomUUID();
        entity.setId(id);
        Page<SupplierEntity> currentPage = new PageImpl<>(List.of(entity),
                PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "createdAt")), 1);
        when(jpaSupplierRepository.findAll(any(Pageable.class))).thenReturn(currentPage);
        when(supplierEntityMapper.toDomain(entity)).thenReturn(Supplier.builder().id(id).build());
        when(countQuery.getResultList()).thenReturn(List.<Object[]>of(new Object[]{id, 4L}));

        SupplierUseCase.SupplierPage result = useCase.pageAdmin(null, null, null, -3, 20);

        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).getProductCount()).isEqualTo(4);
        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(jpaSupplierRepository).findAll(captor.capture());
        assertThat(captor.getValue().getPageNumber()).isZero();
        assertThat(captor.getValue().getSort().getOrderFor("createdAt").getDirection()).isEqualTo(Sort.Direction.DESC);
    }

    /* ------------------------------ alta ------------------------------ */

    @Test
    void aSupplierWithoutNameCannotBeCreated() {
        Supplier withoutName = Supplier.builder().name("  ").build();

        assertThatThrownBy(() -> useCase.create(withoutName)).isInstanceOf(BusinessException.class);
        verify(supplierRepository, never()).save(any());
    }

    /**
     * Alta manual desde el panel: se rellenan origen, identificador externo y país porque son obligatorios
     * en el esquema, y el id que venga en el cuerpo se ignora para que nunca pise un proveedor existente.
     */
    @Test
    void manualCreationFillsTheMandatoryValuesAndIgnoresTheReceivedId() {
        Supplier incoming = Supplier.builder().id(UUID.randomUUID()).name("Proveedor Nuevo").build();
        when(supplierRepository.save(any(Supplier.class))).thenAnswer(inv -> inv.getArgument(0));

        Supplier created = useCase.create(incoming);

        assertThat(created.getId()).isNull();
        assertThat(created.getSource()).isEqualTo("manual");
        assertThat(created.getExternalId()).startsWith("manual-");
        assertThat(created.getCountry()).isEqualTo("CN");
    }

    @Test
    void creationRespectsTheProvidedOriginAndCountry() {
        Supplier incoming = Supplier.builder().name("Proveedor").source("1688").externalId("ext-9").country("ES")
                .build();
        when(supplierRepository.save(any(Supplier.class))).thenAnswer(inv -> inv.getArgument(0));

        Supplier created = useCase.create(incoming);

        assertThat(created.getSource()).isEqualTo("1688");
        assertThat(created.getExternalId()).isEqualTo("ext-9");
        assertThat(created.getCountry()).isEqualTo("ES");
    }

    /* ------------------------------ edición ------------------------------ */

    @Test
    void editingAnUnknownSupplierIs404() {
        UUID id = UUID.randomUUID();
        when(supplierRepository.getById(id)).thenReturn(null);
        Supplier changes = Supplier.builder().name("X").build();

        assertThatThrownBy(() -> useCase.update(id, changes)).isInstanceOf(NotFoundException.class);
    }

    /**
     * En la edición, un nombre o país vacíos NO borran el valor guardado (el formulario manda cadenas
     * vacías para los campos que no se tocan), pero los interruptores verificado/trustPass sí se pisan
     * siempre: son casillas y desmarcarlas tiene que poder desactivarlas.
     */
    @Test
    void editingIgnoresBlankTextsButAlwaysAppliesTheToggles() {
        UUID id = UUID.randomUUID();
        Supplier existing = Supplier.builder().id(id).name("Fábrica").country("CN").verified(true).trustPass(true)
                .build();
        when(supplierRepository.getById(id)).thenReturn(existing);
        when(supplierRepository.update(any(Supplier.class))).thenAnswer(inv -> inv.getArgument(0));

        Supplier updated = useCase.update(id,
                Supplier.builder().name("   ").country("").city("Yiwu").verified(false).trustPass(false).build());

        assertThat(updated.getName()).isEqualTo("Fábrica");
        assertThat(updated.getCountry()).isEqualTo("CN");
        assertThat(updated.getCity()).isEqualTo("Yiwu");
        assertThat(updated.isVerified()).isFalse();
        assertThat(updated.isTrustPass()).isFalse();
        verify(supplierIndexer).indexSupplier(id);
    }

    /* ------------------------------ baja ------------------------------ */

    /**
     * Un proveedor con productos NO se borra: dejaría el catálogo apuntando a un proveedor inexistente.
     * El mensaje dice cuántos productos lo impiden para que el admin sepa qué mover primero.
     */
    @Test
    void aSupplierWithLinkedProductsIsNotDeleted() {
        UUID id = UUID.randomUUID();
        when(supplierRepository.getById(id)).thenReturn(Supplier.builder().id(id).build());
        when(productsQuery.getSingleResult()).thenReturn(3L);

        assertThatThrownBy(() -> useCase.delete(id)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("3 productos");
        verify(supplierRepository, never()).delete(any());
    }

    @Test
    void deletingASupplierWithoutProductsAlsoRemovesItFromTheIndex() {
        UUID id = UUID.randomUUID();
        when(supplierRepository.getById(id)).thenReturn(Supplier.builder().id(id).build());
        when(productsQuery.getSingleResult()).thenReturn(0L);

        useCase.delete(id);

        verify(supplierRepository).delete(id);
        verify(supplierIndexer).deleteFromIndex(id);
    }

    @Test
    void deletingAnUnknownSupplierIs404() {
        UUID id = UUID.randomUUID();
        when(supplierRepository.getById(id)).thenReturn(null);

        assertThatThrownBy(() -> useCase.delete(id)).isInstanceOf(NotFoundException.class);
        verify(supplierIndexer, never()).deleteFromIndex(any());
    }

    /* ------------------------------ verificación ------------------------------ */

    /** Fijar el verificado a un valor concreto (no alternar) y reindexar para que el listado lo refleje. */
    @Test
    void settingVerifiedSavesAndReindexes() {
        UUID id = UUID.randomUUID();
        Supplier supplier = Supplier.builder().id(id).verified(false).build();
        when(supplierRepository.getById(id)).thenReturn(supplier);
        when(supplierRepository.update(any(Supplier.class))).thenAnswer(inv -> inv.getArgument(0));

        Supplier result = useCase.setVerified(id, true);

        assertThat(result.isVerified()).isTrue();
        verify(supplierIndexer).indexSupplier(id);
    }
}
