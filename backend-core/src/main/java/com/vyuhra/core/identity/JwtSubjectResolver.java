package com.vyuhra.core.identity;

import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Extracts and validates the composite external identity (iss, sub) from a verified OIDC JWT.
 * Fails closed if either claim is missing or blank.
 */
@Component
public class JwtSubjectResolver {

    public ExternalIdentity resolve(Jwt jwt) {
        if (jwt == null) {
            throw new BadCredentialsException("Authenticated JWT is required.");
        }
        String issuer = jwt.getClaimAsString("iss");
        if (!StringUtils.hasText(issuer) && jwt.getIssuer() != null) {
            issuer = jwt.getIssuer().toString();
        }
        String subject = jwt.getSubject();
        if (!StringUtils.hasText(issuer) || !StringUtils.hasText(subject)) {
            throw new BadCredentialsException("JWT is missing required 'iss' or 'sub' identity claims.");
        }
        return new ExternalIdentity(issuer, subject);
    }
}
