package com.vyuhra.core.organization;

import com.vyuhra.core.common.DomainException;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Derives and validates canonical organization slugs matching the PostgreSQL schema (max 128 chars).
 */
final class SlugNormalizer {

    private static final int MAX_SLUG_LENGTH = 128;
    private static final Pattern SLUG_PATTERN = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");
    private static final Pattern DIACRITICS_PATTERN = Pattern.compile("\\p{M}+");
    private static final Pattern NON_ALNUM_PATTERN = Pattern.compile("[^a-z0-9]+");

    private SlugNormalizer() {
    }

    static String resolveAndValidate(String normalizedName, String rawSlug) {
        if (rawSlug == null) {
            return deriveFromName(normalizedName);
        }
        String candidate = rawSlug.trim().toLowerCase(Locale.ROOT);
        if (candidate.length() > MAX_SLUG_LENGTH || !SLUG_PATTERN.matcher(candidate).matches()) {
            throw DomainException.validationError(
                    "Organization slug must be 1 to 128 lowercase alphanumeric characters separated by single hyphens."
            );
        }
        return candidate;
    }

    private static String deriveFromName(String name) {
        String decomposed = Normalizer.normalize(name, Normalizer.Form.NFD);
        String ascii = DIACRITICS_PATTERN.matcher(decomposed).replaceAll("").toLowerCase(Locale.ROOT);
        String kebab = NON_ALNUM_PATTERN.matcher(ascii).replaceAll("-");
        String trimmed = stripHyphens(kebab);
        if (trimmed.length() > MAX_SLUG_LENGTH) {
            trimmed = stripHyphens(trimmed.substring(0, MAX_SLUG_LENGTH));
        }
        if (trimmed.isEmpty() || !SLUG_PATTERN.matcher(trimmed).matches()) {
            throw DomainException.validationError(
                    "Could not derive a valid slug from organization name; please supply an explicit slug."
            );
        }
        return trimmed;
    }

    private static String stripHyphens(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && value.charAt(start) == '-') {
            start++;
        }
        while (end > start && value.charAt(end - 1) == '-') {
            end--;
        }
        return value.substring(start, end);
    }
}
