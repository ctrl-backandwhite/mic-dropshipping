package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.domain.enums.ShippingErrorCode;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * A qué países llega cada transportista: la cobertura, editable desde el panel.
 *
 * <p><b>Por qué existe este servicio.</b> Hasta el 9-nov-2026 la cobertura solo se cambiaba con
 * migraciones SQL —la entidad decía en su javadoc que era «editable desde el admin» y no lo era—, y con
 * un solo transportista se podía vivir con eso. Con dos deja de poderse: el segundo llega a 17 destinos
 * que el primero no cubre, y encender cada uno no puede costar un despliegue. Encender aquí un país
 * surte efecto <b>de inmediato</b>: el desplegable del escaparate sale de
 * {@code FulfillmentRouter.paisesCubiertos()} y esa consulta no se cachea.
 *
 * <p><b>El transportista se valida contra los que existen de verdad.</b> Un nombre mal escrito crearía
 * cobertura que nadie consulta nunca: la fila se guardaría, la pantalla la enseñaría, y el destino
 * seguiría sin servirse sin que nada dé error. Es el mismo fallo silencioso que llevó a meter el
 * transportista en la clave de estas tablas.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CarrierCoverageService {

    /** Comodín del país en el resto de tablas de logística; aquí NO vale: la cobertura es país a país. */
    private static final String WILDCARD_COUNTRY = "*";

    private final CarrierShippingZoneRepository repository;
    /**
     * Los transportistas registrados, solo para validar el nombre. Se piden en lista y no uno concreto
     * porque la lista es justamente lo que decide qué nombres son válidos.
     */
    private final List<ShippingCarrier> carriers;

    /** La tabla entera para el panel, destinos apagados incluidos. */
    @Transactional(readOnly = true)
    public List<CarrierShippingZoneEntity> listAll() {
        return repository.findAllByOrderByCarrierAscCountryNameAsc();
    }

    /** Los nombres de transportista que se pueden usar, para que la pantalla ofrezca una lista y no texto libre. */
    public List<String> availableCarriers() {
        return carriers.stream().map(ShippingCarrier::name).filter(n -> n != null && !n.isBlank())
                .map(n -> n.toUpperCase(Locale.ROOT)).distinct().sorted().toList();
    }

    /**
     * Alta o edición de la cobertura de un (transportista, país).
     *
     * <p>La tarifa de aquí es la de <b>reserva</b>: lo normal es que el porte salga de
     * {@code carrier_rate}, que un cron refresca midiendo contra el transportista. Esta solo responde
     * cuando no hay fila medida ni se puede preguntar en vivo — y para 4PX eso es el caso mientras se
     * apunte a su entorno de pruebas, porque allí su cotización no existe.
     */
    @Transactional
    public CarrierShippingZoneEntity upsert(CarrierShippingZoneEntity input) {
        String carrier = requireCarrier(input.getCarrier());
        String country = requireCountry(input.getCountryCode());
        if (input.getEtaMinDays() > input.getEtaMaxDays() && input.getEtaMaxDays() > 0) {
            throw new BusinessException(ShippingErrorCode.DELIVERY_DAYS_INVALID, input.getEtaMinDays(),
                    input.getEtaMaxDays());
        }
        CarrierShippingZoneEntity fila = repository.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(carrier, country)
                .orElseGet(CarrierShippingZoneEntity::new);
        fila.setCarrier(carrier);
        fila.setCountryCode(country);
        fila.setCountryName(input.getCountryName());
        fila.setZone(input.getZone());
        fila.setBaseCents(input.getBaseCents());
        fila.setPerKgCents(input.getPerKgCents());
        fila.setEtaMinDays(input.getEtaMinDays());
        fila.setEtaMaxDays(input.getEtaMaxDays());
        fila.setEnabled(input.isEnabled());
        CarrierShippingZoneEntity stored = repository.save(fila);
        log.info("Cobertura {}/{} guardada: {} (plazo {}-{} días)", carrier, country,
                stored.isEnabled() ? "habilitada" : "deshabilitada", stored.getEtaMinDays(), stored.getEtaMaxDays());
        return stored;
    }

    /**
     * Borra la fila de cobertura de un (transportista, país).
     *
     * <p><b>Lo normal es deshabilitar, no borrar.</b> Deshabilitar deja la tarifa de reserva y el plazo
     * ya medidos para cuando el destino vuelva; borrar los pierde y hay que volver a averiguarlos. Por
     * eso la pantalla ofrece el interruptor como acción principal y el borrado como excepción.
     *
     * @return {@code false} si no había nada que borrar, para que la pantalla no diga «hecho» sobre una
     *     terna mal escrita
     */
    @Transactional
    public boolean delete(String carrier, String countryCode) {
        Optional<CarrierShippingZoneEntity> fila = repository
                .findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(normalize(carrier), normalize(countryCode));
        fila.ifPresent(f -> {
            repository.delete(f);
            log.info("Cobertura {}/{} borrada", f.getCarrier(), f.getCountryCode());
        });
        return fila.isPresent();
    }

    /**
     * El transportista, validado contra los que existen.
     *
     * <p>Se valida aunque esté apagado: un transportista sin credenciales sigue teniendo nombre, y lo que
     * no puede pasar es sembrar cobertura para un nombre que no es de nadie.
     */
    private String requireCarrier(String carrier) {
        String name = normalize(carrier);
        List<String> validOnes = availableCarriers();
        if (!validOnes.contains(name)) {
            throw new BusinessException(ShippingErrorCode.CARRIER_NOT_FOUND, carrier, String.join(", ", validOnes));
        }
        return name;
    }

    /**
     * El país, validado como ISO-2.
     *
     * <p>El comodín {@code *} que admiten los límites por canal <b>aquí no vale</b>: «llego a todas
     * partes» no es una afirmación que ningún transportista pueda sostener, y una fila así habilitaría
     * destinos que no sirve.
     */
    private String requireCountry(String countryCode) {
        String country = normalize(countryCode);
        if (WILDCARD_COUNTRY.equals(country)) {
            throw new BusinessException(ShippingErrorCode.COVERAGE_WILDCARD_NOT_ALLOWED);
        }
        if (country.length() != 2 || !country.chars().allMatch(Character::isLetter)) {
            throw new BusinessException(ShippingErrorCode.COUNTRY_CODE_INVALID, countryCode);
        }
        return country;
    }

    private static String normalize(String valor) {
        return valor == null ? "" : valor.trim().toUpperCase(Locale.ROOT);
    }
}
