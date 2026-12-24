package com.nx036.dropshipping.common.application;

import com.nx036.dropshipping.common.application.service.PublicHttpUrl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Los rangos que no salen a Internet, escritos de todas las maneras en que se pueden pedir. */
class InternalAddressesTest {

    @ParameterizedTest
    @ValueSource(strings = {"[fc00::1]", "[fd12:3456::1]", "[fe80::1]", "[ff02::1]", "[::]", "[::1]",
            "[64:ff9b::a00:1]", "[64:ff9b:1::1]", "[::ffff:127.0.0.1]", "[::ffff:10.0.0.1]", "[::10.0.0.1]",
            "[2002:a00:1::1]", "[2001:db8::1]", "[100::1]", "0.0.0.0", "0.1.2.3", "100.127.255.254", "192.0.0.8",
            "192.0.2.1", "198.18.0.1", "198.19.255.1", "198.51.100.1", "203.0.113.1", "224.0.0.1", "239.1.1.1",
            "240.0.0.1", "255.255.255.255"})
    @DisplayName("se rechaza")
    void internal(String host) {
        assertThat(PublicHttpUrl.isPublic("https://" + host + "/x")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "100.128.0.1", "192.0.1.1", "198.20.0.1", "223.255.255.1",
            "[2606:4700:4700::1111]"})
    @DisplayName("lo público sigue pasando")
    void publicHost(String host) {
        assertThat(PublicHttpUrl.isPublic("https://" + host + "/x")).isTrue();
    }
}
