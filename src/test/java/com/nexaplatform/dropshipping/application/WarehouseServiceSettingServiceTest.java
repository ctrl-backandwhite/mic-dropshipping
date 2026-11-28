package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.controller.AdminWarehouseServicesController;
import com.nexaplatform.dropshipping.api.controller.AdminWarehouseServicesController.WarehouseServicesDtoIn;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService.Importes;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.WarehouseServiceSettingEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.WarehouseServiceSettingRepository;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** El importe global de los servicios de almacén y su endpoint de administración. */
class WarehouseServiceSettingServiceTest {

    private WarehouseServiceSettingRepository repo;
    private WarehouseServiceSettingService service;
    private InvalidacionDePreciosEntreReplicas invalidacion;

    @BeforeEach
    void setUp() {
        repo = mock(WarehouseServiceSettingRepository.class);
        invalidacion = mock(InvalidacionDePreciosEntreReplicas.class);
        service = new WarehouseServiceSettingService(repo, invalidacion);
    }

    @Test
    @DisplayName("lee los importes de la fila única")
    void leeLaFila() {
        WarehouseServiceSettingEntity e = new WarehouseServiceSettingEntity();
        e.setEtiquetadoCny(new BigDecimal("2"));
        e.setReempaquetadoCny(new BigDecimal("0.5"));
        when(repo.findById((short) 1)).thenReturn(Optional.of(e));

        Importes i = service.importesCny();

        assertThat(i.etiquetadoCny()).isEqualByComparingTo("2");
        assertThat(i.reempaquetadoCny()).isEqualByComparingTo("0.5");
    }

    @Test
    @DisplayName("sin fila valen cero y no revienta: el precio no se mueve")
    void sinFilaCero() {
        when(repo.findById((short) 1)).thenReturn(Optional.empty());

        Importes i = service.importesCny();

        assertThat(i.etiquetadoCny()).isZero();
        assertThat(i.reempaquetadoCny()).isZero();
    }

    @Test
    @DisplayName("lo leído se reutiliza: tarificar un listado no lee la base una vez por ficha")
    void seReutiliza() {
        when(repo.findById((short) 1)).thenReturn(Optional.empty());

        service.importesCny();
        service.importesCny();
        service.importesCny();

        verify(repo, times(1)).findById((short) 1);
    }

    @Test
    @DisplayName("al actualizar guarda la fila y la propia réplica ve el valor nuevo al instante")
    void actualizar() {
        when(repo.findById((short) 1)).thenReturn(Optional.empty());
        service.importesCny(); // deja una lectura vieja en memoria

        Importes nuevos = service.actualizar(new BigDecimal("2"), new BigDecimal("0.5"));

        ArgumentCaptor<WarehouseServiceSettingEntity> guardada = ArgumentCaptor
                .forClass(WarehouseServiceSettingEntity.class);
        verify(repo).save(guardada.capture());
        assertThat(guardada.getValue().getId()).isEqualTo((short) 1);
        assertThat(guardada.getValue().getEtiquetadoCny()).isEqualByComparingTo("2");
        assertThat(nuevos.reempaquetadoCny()).isEqualByComparingTo("0.5");
        // Sin refrescar la memoria, el administrador pondría 2 y seguiría viendo 0 hasta 30 s.
        assertThat(service.importesCny().etiquetadoCny()).isEqualByComparingTo("2");
        // Y avisa a las demás réplicas: sin esto el panel guarda y la ficha de la otra réplica no cambia.
        verify(invalidacion).publicarTrasCommit();
    }

    @Test
    @DisplayName("al olvidar lo leído, la siguiente lectura va a la base (aviso de otra réplica)")
    void olvidarLoLeido() {
        when(repo.findById((short) 1)).thenReturn(Optional.empty());
        service.importesCny();

        service.olvidarLoLeido();
        service.importesCny();

        verify(repo, times(2)).findById((short) 1);
    }

    @Test
    @DisplayName("el controlador devuelve los dos importes en GET y PUT")
    void controlador() {
        when(repo.findById((short) 1)).thenReturn(Optional.empty());
        AdminWarehouseServicesController c = new AdminWarehouseServicesController(service);

        assertThat(c.get().getBody().etiquetadoCny()).isZero();
        Importes puesto = c.update(new WarehouseServicesDtoIn(new BigDecimal("0.5"), new BigDecimal("2"))).getBody();

        assertThat(puesto.etiquetadoCny()).isEqualByComparingTo("0.5");
        assertThat(c.get().getBody().reempaquetadoCny()).isEqualByComparingTo("2");
        verify(repo).save(any(WarehouseServiceSettingEntity.class));
    }

    @Test
    @DisplayName("la validación del PUT: obligatorios, no negativos y con hasta 4 decimales")
    void validacion() {
        Validator v = Validation.buildDefaultValidatorFactory().getValidator();

        assertThat(v.validate(new WarehouseServicesDtoIn(new BigDecimal("0.5"), BigDecimal.ZERO))).isEmpty();
        assertThat(v.validate(new WarehouseServicesDtoIn(new BigDecimal("1.2345"), new BigDecimal("12")))).isEmpty();
        assertThat(v.validate(new WarehouseServicesDtoIn(new BigDecimal("-0.01"), BigDecimal.ZERO))).hasSize(1);
        assertThat(v.validate(new WarehouseServicesDtoIn(BigDecimal.ONE, null))).hasSize(1);
        assertThat(v.validate(new WarehouseServicesDtoIn(null, null))).hasSize(2);
        assertThat(v.validate(new WarehouseServicesDtoIn(new BigDecimal("1.23456"), BigDecimal.ZERO))).hasSize(1);
    }
}
