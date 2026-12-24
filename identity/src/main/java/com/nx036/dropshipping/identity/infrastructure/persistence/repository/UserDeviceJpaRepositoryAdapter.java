package com.nx036.dropshipping.identity.infrastructure.persistence.repository;

import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserDeviceEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Adaptador de Spring Data para el puerto {@code UserDeviceRepository}. */
public interface UserDeviceJpaRepositoryAdapter extends JpaRepository<UserDeviceEntity, UUID> {

    Optional<UserDeviceEntity> findByPushToken(String pushToken);

    List<UserDeviceEntity> findByUser_Id(UUID userId);

    /**
     * Dispositivos de esa plataforma con una versión anterior a {@code ultima}, o sin versión conocida. El usuario
     * se trae en la misma consulta: hace falta su idioma para escribirle el aviso.
     */
    @Query("select d from UserDeviceEntity d join fetch d.user where lower(d.platform) = lower(:plataforma)"
            + " and (d.appVersionCode is null or d.appVersionCode < :ultima)")
    List<UserDeviceEntity> findDesactualizados(@Param("plataforma") String platform, @Param("ultima") int ultima);

    void deleteByPushToken(String pushToken);

    void deleteByUser_IdAndPushToken(UUID userId, String pushToken);
}
