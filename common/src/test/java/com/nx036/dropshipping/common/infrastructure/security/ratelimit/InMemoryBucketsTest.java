package com.nx036.dropshipping.common.infrastructure.security.ratelimit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryBucketsTest {

    private static final Duration HOUR = Duration.ofHours(1);

    @Test
    @DisplayName("llenar de claves una regla no expulsa los cubos de acceso")
    void oneRuleDoesNotEvictAnother() {
        InMemoryBuckets buckets = new InMemoryBuckets(2);
        buckets.bucket("auth.login.api:10:victima", 1, HOUR).tryConsume(1);

        for (int i = 0; i < 50; i++) {
            buckets.bucket("inbound.shop:240:inventada-" + i, 240, HOUR).tryConsume(1);
        }

        assertThat(buckets.bucket("auth.login.api:10:victima", 1, HOUR).tryConsume(1)).isFalse();
    }

    @Test
    @DisplayName("dentro de una regla el tope se cumple, y vaciar devuelve el cupo")
    void capAndDrain() {
        InMemoryBuckets buckets = new InMemoryBuckets(1);
        buckets.bucket("r:a", 1, HOUR).tryConsume(1);
        buckets.clear();

        assertThat(buckets.bucket("r:a", 1, HOUR).tryConsume(1)).isTrue();
    }
}
