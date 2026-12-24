package com.vyuhra.core.identity;

import com.vyuhra.core.common.DomainException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resolves an authenticated external OIDC identity (iss, sub) to an existing ACTIVE VYUHRA user.
 * Fails closed on unknown or disabled users; never performs automatic/JIT user provisioning.
 */
@Service
public class UserLookupService {

    private final JwtSubjectResolver jwtSubjectResolver;
    private final UserRepository userRepository;

    public UserLookupService(JwtSubjectResolver jwtSubjectResolver, UserRepository userRepository) {
        this.jwtSubjectResolver = jwtSubjectResolver;
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public UserEntity resolveActiveUser(Jwt jwt) {
        ExternalIdentity identity = jwtSubjectResolver.resolve(jwt);
        return resolveActiveUser(identity);
    }

    @Transactional(readOnly = true)
    public UserEntity resolveActiveUser(ExternalIdentity identity) {
        if (identity == null) {
            throw DomainException.userNotProvisioned();
        }
        UserEntity user = userRepository
                .findByExternalIssuerAndExternalSubjectId(identity.issuer(), identity.subject())
                .orElseThrow(DomainException::userNotProvisioned);

        if (user.getStatus() != UserStatus.ACTIVE) {
            throw DomainException.userDisabled();
        }
        return user;
    }
}
