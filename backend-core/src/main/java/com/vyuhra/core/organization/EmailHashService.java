package com.vyuhra.core.organization;

import com.vyuhra.core.common.DomainException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Normalizes email addresses and computes keyed HMAC-SHA-256 digests for invitation matching.
 * Never falls back to an unkeyed hash.
 */
@Service
public class EmailHashService {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private final byte[] secretKeyBytes;

    public EmailHashService(@Value("${vyuhra.security.invitation.email-hash-secret}") String secret) {
        if (!StringUtils.hasText(secret)) {
            throw new IllegalStateException("vyuhra.security.invitation.email-hash-secret must be configured.");
        }
        this.secretKeyBytes = secret.getBytes(StandardCharsets.UTF_8);
    }

    public String normalizeEmail(String rawEmail) {
        if (!StringUtils.hasText(rawEmail)) {
            throw DomainException.validationError("Email must not be blank.");
        }
        return rawEmail.trim().toLowerCase(Locale.ROOT);
    }

    public String hashEmail(String rawEmail) {
        String normalized = normalizeEmail(rawEmail);
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secretKeyBytes, HMAC_ALGORITHM));
            byte[] digest = mac.doFinal(normalized.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute invitation email HMAC.", ex);
        }
    }

    public boolean matches(String rawEmail, String expectedHash) {
        if (!StringUtils.hasText(expectedHash)) {
            return false;
        }
        String computed = hashEmail(rawEmail);
        return MessageDigest.isEqual(
                computed.getBytes(StandardCharsets.UTF_8),
                expectedHash.getBytes(StandardCharsets.UTF_8)
        );
    }
}
