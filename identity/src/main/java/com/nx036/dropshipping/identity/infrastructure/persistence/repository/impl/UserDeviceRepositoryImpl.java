package com.nx036.dropshipping.identity.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.identity.domain.model.UserDevice;
import com.nx036.dropshipping.identity.domain.repository.UserDeviceRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserDeviceEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserDeviceJpaRepositoryAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Adaptador JPA del puerto de dispositivos. */
@Repository
@RequiredArgsConstructor
public class UserDeviceRepositoryImpl implements UserDeviceRepository {

    private final UserDeviceJpaRepositoryAdapter jpa;

    @Override
    @Transactional
    public UserDevice register(UUID userId, String pushToken, String platform, Integer appVersionCode) {
        Instant now = Instant.now();
        // Se busca por TOKEN y no por usuario: si ese dispositivo ya estaba —del mismo dueño o de
        // otro— la fila se reasigna. Insertar sin más chocaría con la clave única, y dejar la fila
        // vieja haría que el teléfono de quien lo vendió siguiera recibiendo los avisos anteriores.
        UserDeviceEntity row = jpa.findByPushToken(pushToken).orElseGet(
                () -> UserDeviceEntity.builder().id(UUID.randomUUID()).pushToken(pushToken).createdAt(now).build());

        UserEntity owner = new UserEntity();
        owner.setId(userId);
        row.setUser(owner);
        row.setPlatform(platform == null || platform.isBlank() ? "UNKNOWN" : platform);
        row.setLastSeenAt(now);
        if (appVersionCode != null) {
            row.setAppVersionCode(appVersionCode);
        }
        if (row.getCreatedAt() == null) {
            row.setCreatedAt(now);
        }
        return toModel(jpa.save(row));
    }

    @Override
    @Transactional
    public void forget(UUID userId, String pushToken) {
        // Solo se borra si el token es de quien lo pide: sin ese filtro, cualquiera con una sesión
        // podría dar de baja el dispositivo de otra persona sabiendo su token.
        jpa.deleteByUser_IdAndPushToken(userId, pushToken);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserDevice> ofUser(UUID userId) {
        return jpa.findByUser_Id(userId).stream().map(UserDeviceRepositoryImpl::toModel).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserDevice> outdated(String platform, int last) {
        return jpa.findOutdated(platform == null ? "" : platform.trim(), last).stream().map(e -> {
            UserDevice model = toModel(e);
            model.setLanguage(e.getUser().getLanguage());
            return model;
        }).toList();
    }

    @Override
    @Transactional
    public void removeToken(String pushToken) {
        jpa.deleteByPushToken(pushToken);
    }

    private static UserDevice toModel(UserDeviceEntity e) {
        return UserDevice.builder().id(e.getId()).userId(e.getUser() != null ? e.getUser().getId() : null)
                .pushToken(e.getPushToken()).platform(e.getPlatform()).createdAt(e.getCreatedAt())
                .lastSeenAt(e.getLastSeenAt()).appVersionCode(e.getAppVersionCode()).build();
    }
}
