package com.nexaplatform.dropshipping.application;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.nexaplatform.dropshipping.application.usecase.WalletUseCase;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.seed.WalletBootstrapListener;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Los registros de la aplicación no llevan correos enteros. */
class CorreosOcultosEnElRegistroTest {

    @Test
    @DisplayName("el fallo al crear una cartera no escribe el correo del usuario")
    void cartera() {
        UserRepository usuarios = mock(UserRepository.class);
        WalletUseCase carteras = mock(WalletUseCase.class);
        when(usuarios.findAll())
                .thenReturn(List.of(UserEntity.builder().email("ana.perez@ejemplo.com").passwordHash("h").build()));
        when(carteras.getOrCreate(any())).thenThrow(new IllegalStateException("sin base"));
        Logger registro = (Logger) LoggerFactory.getLogger(WalletBootstrapListener.class);
        ListAppender<ILoggingEvent> escrito = new ListAppender<>();
        escrito.start();
        registro.addAppender(escrito);

        new WalletBootstrapListener(usuarios, carteras).ensureWallets(null);

        registro.detachAppender(escrito);
        assertThat(escrito.list).extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(m -> m.contains("a***@ejemplo.com")).noneMatch(m -> m.contains("ana.perez"));
    }
}
