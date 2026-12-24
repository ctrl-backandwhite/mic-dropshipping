package com.nx036.dropshipping.catalog.infrastructure.integration.storage;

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
class OnDemandMirroringTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ImageMirrorService mirroring = mock(ImageMirrorService.class);
    private final ObjectProvider<RedisConnectionFactory> connections = mock(ObjectProvider.class);
    private OnDemandMirroring requests;

    @BeforeEach
    void buildSetup() {
        requests = with(false);
    }

    private OnDemandMirroring with(boolean mirrors) {
        ObjectProvider<StringRedisTemplate> template = mock(ObjectProvider.class);
        when(template.getIfAvailable()).thenReturn(redis);
        ObjectProvider<ImageMirrorService> service = mock(ObjectProvider.class);
        when(service.getIfAvailable()).thenReturn(mirroring);
        return new OnDemandMirroring(template, connections, service, mirrors);
    }

    @Test
    void whatTheStoreRequestsIsWhatTheWorkerMirrors() {
        List<UUID> ids = List.of(UUID.randomUUID(), UUID.randomUUID());
        requests.request(ids);

        ArgumentCaptor<Object> message = ArgumentCaptor.forClass(Object.class);
        verify(redis).convertAndSend(eq("nexadrop:imagenes:espejar"), message.capture());
        with(true).receive(message.getValue().toString());

        verify(mirroring).mirrorProductsAsync(ids);
    }

    @Test
    void aBulkLoadTravelsInSeveralMessages() {
        requests.request(Stream.generate(UUID::randomUUID).limit(401).toList());

        verify(redis, times(3)).convertAndSend(anyString(), anyString());
    }

    @Test
    void withRedisDownTheImportDoesNotBreak() {
        doThrow(new RedisConnectionFailureException("caído")).when(redis).convertAndSend(anyString(), anyString());

        assertThatCode(() -> requests.request(List.of(UUID.randomUUID()))).doesNotThrowAnyException();
    }

    @Test
    void anUnreadableRequestIsIgnored() {
        requests.receive("no-es-un-id,,");

        verifyNoInteractions(mirroring);
    }

    @Test
    void theStoreDoesNotListen() {
        requests.subscribe();

        verify(connections, never()).getIfAvailable();
        assertThat(requests).isNotNull();
    }
}
