package dev.tollgate.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PublicAccessTest {

    @ParameterizedTest
    @CsvSource({
            "203.0.113.7, 203.0.113.7",
            "2001:db8:1:2::1, 20010db800010002/64",
            "2001:db8:1:2:ffff:ffff:ffff:ffff, 20010db800010002/64",
            "2001:db8:1:3::1, 20010db800010003/64",
            "::ffff:203.0.113.7, 203.0.113.7",
            "unknown, unknown"})
    void oneIpv6NetworkCountsAsOneVisitor(String address, String group) {
        assertThat(ClientAddress.group(address)).isEqualTo(group);
    }

    @Test
    void aShortSecretIsRefusedOnlyWhenStrangersCanReachTheSignIn() {
        assertThatThrownBy(() -> AdminAuth.requireStrongSecretInPublic(true, "short"))
                .hasMessageContaining("at least 24 characters");
        assertThatCode(() -> AdminAuth.requireStrongSecretInPublic(false, "short")).doesNotThrowAnyException();
        assertThatCode(() -> AdminAuth.requireStrongSecretInPublic(true, "x".repeat(24))).doesNotThrowAnyException();
        // No secret at all keeps the admin API closed, which is safe.
        assertThatCode(() -> AdminAuth.requireStrongSecretInPublic(true, "")).doesNotThrowAnyException();
    }
}
