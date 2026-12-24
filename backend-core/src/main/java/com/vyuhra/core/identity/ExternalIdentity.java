package com.vyuhra.core.identity;

import java.util.Objects;

/**
 * Immutable external OIDC identity keyed by (issuer, subject).
 * Subject (sub) is only unique within a given issuer (iss), never globally across IdPs.
 */
public record ExternalIdentity(String issuer, String subject) {

    public ExternalIdentity {
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalArgumentException("External identity issuer must not be blank.");
        }
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("External identity subject must not be blank.");
        }
        issuer = issuer.trim();
        subject = subject.trim();
        Objects.requireNonNull(issuer);
        Objects.requireNonNull(subject);
    }
}
