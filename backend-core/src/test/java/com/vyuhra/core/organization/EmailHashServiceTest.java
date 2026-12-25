package com.vyuhra.core.organization;

import com.vyuhra.core.common.DomainException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EmailHashServiceTest {

    @Test
    void rejectsBlankSecretAtStartup() {
        assertThatThrownBy(() -> new EmailHashService("   "))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void normalizesAndHashesDeterministicallyWithKeyedHmac() {
        EmailHashService serviceA = new EmailHashService("secret-a");
        EmailHashService serviceB = new EmailHashService("secret-b");

        String hash1 = serviceA.hashEmail("  Alice.Example@Company.COM ");
        String hash2 = serviceA.hashEmail("alice.example@company.com");
        String hashOtherKey = serviceB.hashEmail("alice.example@company.com");

        assertThat(hash1).isEqualTo(hash2);
        assertThat(hash1).hasSize(64).matches("^[0-9a-f]{64}$");
        assertThat(hash1).isNotEqualTo(hashOtherKey);
        assertThat(serviceA.matches("ALICE.EXAMPLE@COMPANY.COM", hash1)).isTrue();
        assertThat(serviceA.matches("bob@company.com", hash1)).isFalse();
    }

    @Test
    void rejectsBlankEmail() {
        EmailHashService service = new EmailHashService("secret-a");
        assertThatThrownBy(() -> service.normalizeEmail("  "))
                .isInstanceOf(DomainException.class);
    }
}
