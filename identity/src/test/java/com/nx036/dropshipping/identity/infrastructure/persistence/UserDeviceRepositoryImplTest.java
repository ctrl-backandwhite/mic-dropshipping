package com.nx036.dropshipping.identity.infrastructure.persistence;

import com.nx036.dropshipping.identity.domain.model.UserDevice;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserDeviceEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserDeviceJpaRepositoryAdapter;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.impl.UserDeviceRepositoryImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El alta de dispositivos.
 *
 * <p>La identidad es el TOKEN y no la persona: alguien puede tener varios dispositivos y un
 * dispositivo puede cambiar de manos.
 */
class UserDeviceRepositoryImplTest {

    private static final UUID ANA = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID LUIS = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String TOKEN = "fcm-token-abc";

    private UserDeviceJpaRepositoryAdapter jpa;
    private UserDeviceRepositoryImpl repository;

    @BeforeEach
    void setUp() {
        jpa = mock(UserDeviceJpaRepositoryAdapter.class);
        when(jpa.save(any(UserDeviceEntity.class))).thenAnswer(i -> i.getArgument(0));
        repository = new UserDeviceRepositoryImpl(jpa);
    }

    private static UserDeviceEntity fila(UUID owner, String token) {
        UserEntity user = new UserEntity();
        user.setId(owner);
        return UserDeviceEntity.builder().id(UUID.randomUUID()).user(user).pushToken(token).platform("android")
                .createdAt(Instant.now()).lastSeenAt(Instant.now()).build();
    }

    @Test
    void registersANewDevice() {
        when(jpa.findByPushToken(TOKEN)).thenReturn(Optional.empty());

        UserDevice stored = repository.registra(ANA, TOKEN, "ios", null);

        assertThat(stored.getPushToken()).isEqualTo(TOKEN);
        assertThat(stored.getUserId()).isEqualTo(ANA);
        assertThat(stored.getPlatform()).isEqualTo("ios");
    }

    /**
     * Un teléfono que cambia de manos: si la fila vieja se quedara con el dueño anterior, quien lo
     * compró recibiría los avisos —con su título y su cuerpo— de una cuenta que no es suya.
     */
    @Test
    void reassignsADeviceThatChangesOwner() {
        when(jpa.findByPushToken(TOKEN)).thenReturn(Optional.of(fila(ANA, TOKEN)));

        repository.registra(LUIS, TOKEN, "android", null);

        ArgumentCaptor<UserDeviceEntity> captor = ArgumentCaptor.forClass(UserDeviceEntity.class);
        verify(jpa).save(captor.capture());
        assertThat(captor.getValue().getUser().getId()).isEqualTo(LUIS);
    }

    /** Sin plataforma se guarda «UNKNOWN»: la columna no admite nulos y el dato es informativo. */
    @Test
    void handlesARegistrationWithoutPlatform() {
        when(jpa.findByPushToken(TOKEN)).thenReturn(Optional.empty());

        UserDevice stored = repository.registra(ANA, TOKEN, "  ", null);

        assertThat(stored.getPlatform()).isEqualTo("UNKNOWN");
    }

    /**
     * La baja lleva el usuario además del token: sin ese filtro, cualquiera con una sesión podría
     * dejar sin avisos a otra persona con solo conocer su token.
     */
    @Test
    void unregistrationOnlyAffectsTheOneWhoAsks() {
        repository.olvida(ANA, TOKEN);

        verify(jpa).deleteByUser_IdAndPushToken(ANA, TOKEN);
    }

    @Test
    void listsAPersonsDevices() {
        when(jpa.findByUser_Id(ANA)).thenReturn(List.of(fila(ANA, TOKEN), fila(ANA, "otro")));

        assertThat(repository.ofUser(ANA)).hasSize(2).extracting(UserDevice::getPushToken).containsExactly(TOKEN,
                "otro");
    }

    @Test
    void removesAnUnusableToken() {
        repository.retiraToken(TOKEN);

        verify(jpa).deleteByPushToken(TOKEN);
    }

    /** Qué se rompe sin esto: no se podría avisar «hay versión nueva» solo a quien tiene la vieja. */
    @Test
    void storesTheVersionReportedByTheApp() {
        when(jpa.findByPushToken(TOKEN)).thenReturn(Optional.empty());

        UserDevice stored = repository.registra(ANA, TOKEN, "android", 7);

        assertThat(stored.getAppVersionCode()).isEqualTo(7);
    }

    @Test
    void updatesTheVersionOfAnExistingDevice() {
        UserDeviceEntity oldOne = fila(ANA, TOKEN);
        oldOne.setAppVersionCode(6);
        when(jpa.findByPushToken(TOKEN)).thenReturn(Optional.of(oldOne));

        UserDevice stored = repository.registra(ANA, TOKEN, "android", 8);

        assertThat(stored.getAppVersionCode()).isEqualTo(8);
    }

    /** Una app vieja que no manda la cabecera no borra lo que ya se sabía del dispositivo. */
    @Test
    void withoutHeaderKeepsThePreviousVersion() {
        UserDeviceEntity oldOne = fila(ANA, TOKEN);
        oldOne.setAppVersionCode(6);
        when(jpa.findByPushToken(TOKEN)).thenReturn(Optional.of(oldOne));

        UserDevice stored = repository.registra(ANA, TOKEN, "android", null);

        assertThat(stored.getAppVersionCode()).isEqualTo(6);
    }

    @Test
    void outdatedOnesCarryTheOwnerLanguage() {
        UserDeviceEntity d = fila(ANA, TOKEN);
        d.getUser().setLanguage("fr");
        when(jpa.findDesactualizados("Android", 8)).thenReturn(List.of(d));

        List<UserDevice> r = repository.desactualizados("Android", 8);

        assertThat(r).singleElement().satisfies(x -> {
            assertThat(x.getLanguage()).isEqualTo("fr");
            assertThat(x.getUserId()).isEqualTo(ANA);
        });
    }
}
