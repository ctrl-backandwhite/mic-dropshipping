package com.nx036.dropshipping.orders.infrastructure.seed;

import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.MaskedEmail;
import com.nx036.dropshipping.orders.application.usecase.WalletUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Ensures every existing user has a wallet. New registrations also call WalletUseCase directly. */
@Slf4j
@Component
@RequiredArgsConstructor
public class WalletBootstrapListener {

    private final UserRepository userRepository;
    private final WalletUseCase walletUseCase;

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void ensureWallets(ApplicationReadyEvent event) {
        int created = 0;
        for (UserEntity u : userRepository.findAll()) {
            try {
                walletUseCase.getOrCreate(u.getId());
                created++;
            } catch (Exception e) {
                log.warn("Could not ensure wallet for {}: {}", MaskedEmail.de(u.getEmail()), e.getMessage());
            }
        }
        log.info("Wallet bootstrap: ensured {} wallets", created);
    }
}
