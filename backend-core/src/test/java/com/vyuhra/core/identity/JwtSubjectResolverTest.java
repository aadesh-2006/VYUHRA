package com.vyuhra.core.identity;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtSubjectResolverTest {

    private final JwtSubjectResolver resolver = new JwtSubjectResolver();

    @Test
    void resolvesValidIssuerAndSubject() {
        Jwt jwt = new Jwt(
                "token",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("alg", "RS256"),
                Map.of("iss", "https://idp.example.com", "sub", "user-123")
        );

        ExternalIdentity identity = resolver.resolve(jwt);

        assertThat(identity.issuer()).isEqualTo("https://idp.example.com");
        assertThat(identity.subject()).isEqualTo("user-123");
    }

    @Test
    void failsClosedWhenJwtIsNull() {
        assertThatThrownBy(() -> resolver.resolve(null))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void failsClosedWhenIssuerIsMissing() {
        Jwt jwt = new Jwt(
                "token",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("alg", "RS256"),
                Map.of("sub", "user-123")
        );

        assertThatThrownBy(() -> resolver.resolve(jwt))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void failsClosedWhenSubjectIsBlank() {
        Jwt jwt = new Jwt(
                "token",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("alg", "RS256"),
                Map.of("iss", "https://idp.example.com", "sub", "   ")
        );

        assertThatThrownBy(() -> resolver.resolve(jwt))
                .isInstanceOf(BadCredentialsException.class);
    }
}
