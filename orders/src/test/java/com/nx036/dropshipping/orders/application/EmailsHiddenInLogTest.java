package com.nx036.dropshipping.orders.application;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.orders.application.usecase.WalletUseCase;
import com.nx036.dropshipping.orders.infrastructure.seed.WalletBootstrapListener;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Los registros de la aplicación no llevan correos enteros. */
class EmailsHiddenInLogTest {

    @Test
    @DisplayName("el fallo al crear una cartera no escribe el correo del usuario")
    void wallet() {
        UserRepository users = mock(UserRepository.class);
        WalletUseCase wallets = mock(WalletUseCase.class);
        when(users.findAll())
                .thenReturn(List.of(UserEntity.builder().email("ana.perez@ejemplo.com").passwordHash("h").build()));
        when(wallets.getOrCreate(any())).thenThrow(new IllegalStateException("sin base"));
        Logger record = (Logger) LoggerFactory.getLogger(WalletBootstrapListener.class);
        ListAppender<ILoggingEvent> written = new ListAppender<>();
        written.start();
        record.addAppender(written);

        new WalletBootstrapListener(users, wallets).ensureWallets(null);

        record.detachAppender(written);
        assertThat(written.list).extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(m -> m.contains("a***@ejemplo.com")).noneMatch(m -> m.contains("ana.perez"));
    }
}
