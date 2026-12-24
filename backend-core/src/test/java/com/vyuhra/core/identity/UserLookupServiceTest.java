package com.vyuhra.core.identity;

import com.vyuhra.core.common.DomainException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.jwt.Jwt;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserLookupServiceTest {

    @Mock
    private UserRepository userRepository;

    private final JwtSubjectResolver jwtSubjectResolver = new JwtSubjectResolver();

    @Test
    void resolvesActiveUserByIssuerAndSubject() throws Exception {
        UserLookupService service = new UserLookupService(jwtSubjectResolver, userRepository);
        UUID userId = UUID.randomUUID();
        UserEntity user = buildUser(userId, "https://idp-a.example.com", "sub-1", UserStatus.ACTIVE);

        when(userRepository.findByExternalIssuerAndExternalSubjectId("https://idp-a.example.com", "sub-1"))
                .thenReturn(Optional.of(user));

        Jwt jwt = jwt("https://idp-a.example.com", "sub-1");
        UserEntity resolved = service.resolveActiveUser(jwt);

        assertThat(resolved.getId()).isEqualTo(userId);
        assertThat(resolved.getStatus()).isEqualTo(UserStatus.ACTIVE);
    }

    @Test
    void differentIssuerWithSameSubjectDoesNotResolveWrongUser() {
        UserLookupService service = new UserLookupService(jwtSubjectResolver, userRepository);

        when(userRepository.findByExternalIssuerAndExternalSubjectId("https://idp-b.example.com", "sub-1"))
                .thenReturn(Optional.empty());

        Jwt jwt = jwt("https://idp-b.example.com", "sub-1");

        assertThatThrownBy(() -> service.resolveActiveUser(jwt))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> {
                    DomainException de = (DomainException) ex;
                    assertThat(de.getHttpStatus().value()).isEqualTo(403);
                    assertThat(de.getErrorCode()).isEqualTo("USER_NOT_PROVISIONED");
                });
    }

    @Test
    void disabledUserReturnsUserDisabled() throws Exception {
        UserLookupService service = new UserLookupService(jwtSubjectResolver, userRepository);
        UserEntity user = buildUser(UUID.randomUUID(), "https://idp-a.example.com", "sub-2", UserStatus.DISABLED);

        when(userRepository.findByExternalIssuerAndExternalSubjectId("https://idp-a.example.com", "sub-2"))
                .thenReturn(Optional.of(user));

        Jwt jwt = jwt("https://idp-a.example.com", "sub-2");

        assertThatThrownBy(() -> service.resolveActiveUser(jwt))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> {
                    DomainException de = (DomainException) ex;
                    assertThat(de.getHttpStatus().value()).isEqualTo(403);
                    assertThat(de.getErrorCode()).isEqualTo("USER_DISABLED");
                });
    }

    @Test
    void missingIssuerOrSubjectFailsClosed() {
        UserLookupService service = new UserLookupService(jwtSubjectResolver, userRepository);
        Jwt missingIss = new Jwt(
                "token",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("alg", "RS256"),
                Map.of("sub", "sub-1")
        );

        assertThatThrownBy(() -> service.resolveActiveUser(missingIss))
                .isInstanceOf(BadCredentialsException.class);
    }

    private static Jwt jwt(String iss, String sub) {
        return new Jwt(
                "token",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("alg", "RS256"),
                Map.of("iss", iss, "sub", sub)
        );
    }

    private static UserEntity buildUser(UUID id, String iss, String sub, UserStatus status) throws Exception {
        UserEntity entity = new UserEntity();
        setField(entity, "id", id);
        setField(entity, "externalIssuer", iss);
        setField(entity, "externalSubjectId", sub);
        setField(entity, "email", "user@example.com");
        setField(entity, "displayName", "Test User");
        setField(entity, "status", status);
        setField(entity, "createdAt", Instant.now());
        setField(entity, "updatedAt", Instant.now());
        return entity;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
