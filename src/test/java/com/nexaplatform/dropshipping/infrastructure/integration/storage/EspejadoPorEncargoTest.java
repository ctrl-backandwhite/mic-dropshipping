package com.nexaplatform.dropshipping.infrastructure.integration.storage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** La tienda no espeja desde que el espejado tiene despliegue propio: tiene que pedírselo al trabajador. */
@SuppressWarnings("unchecked")
class EspejadoPorEncargoTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ImageMirrorService espejado = mock(ImageMirrorService.class);
    private final ObjectProvider<RedisConnectionFactory> conexiones = mock(ObjectProvider.class);
    private EspejadoPorEncargo encargos;

    @BeforeEach
    void monta() {
        encargos = con(false);
    }

    private EspejadoPorEncargo con(boolean espeja) {
        ObjectProvider<StringRedisTemplate> plantilla = mock(ObjectProvider.class);
        when(plantilla.getIfAvailable()).thenReturn(redis);
        ObjectProvider<ImageMirrorService> servicio = mock(ObjectProvider.class);
        when(servicio.getIfAvailable()).thenReturn(espejado);
        return new EspejadoPorEncargo(plantilla, conexiones, servicio, espeja);
    }

    @Test
    void loQueEncargaLaTiendaEsLoQueEspejaElTrabajador() {
        List<UUID> ids = List.of(UUID.randomUUID(), UUID.randomUUID());
        encargos.encarga(ids);

        ArgumentCaptor<Object> mensaje = ArgumentCaptor.forClass(Object.class);
        verify(redis).convertAndSend(eq("nexadrop:imagenes:espejar"), mensaje.capture());
        con(true).recibe(mensaje.getValue().toString());

        verify(espejado).mirrorProductsAsync(ids);
    }

    @Test
    void unaCargaMasivaViajaEnVariosMensajes() {
        encargos.encarga(Stream.generate(UUID::randomUUID).limit(401).toList());

        verify(redis, times(3)).convertAndSend(anyString(), anyString());
    }

    @Test
    void conRedisCaidoNoSeRompeLaImportacion() {
        doThrow(new RedisConnectionFailureException("caído")).when(redis).convertAndSend(anyString(), anyString());

        assertThatCode(() -> encargos.encarga(List.of(UUID.randomUUID()))).doesNotThrowAnyException();
    }

    @Test
    void unEncargoIlegibleSeIgnora() {
        encargos.recibe("no-es-un-id,,");

        verifyNoInteractions(espejado);
    }

    @Test
    void laTiendaNoEscucha() {
        encargos.suscribirse();

        verify(conexiones, never()).getIfAvailable();
        assertThat(encargos).isNotNull();
    }
}
