package com.vyuhra.core.organization;

import com.vyuhra.core.common.DomainException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SlugNormalizerTest {

    @Test
    void derivesKebabCaseSlugFromNameWhenOmitted() {
        assertThat(SlugNormalizer.resolveAndValidate("Luminary Brands Group", null))
                .isEqualTo("luminary-brands-group");
        assertThat(SlugNormalizer.resolveAndValidate("Café & Co. — 2026!", null))
                .isEqualTo("cafe-co-2026");
    }

    @Test
    void truncatesDerivedSlugAt128CharsWithoutTrailingHyphen() {
        String longName = "a".repeat(126) + " bbb";
        String derived = SlugNormalizer.resolveAndValidate(longName, null);
        assertThat(derived.length()).isLessThanOrEqualTo(128);
        assertThat(derived).doesNotEndWith("-");
    }

    @Test
    void normalizesSuppliedSlugByTrimmingAndLowercasing() {
        assertThat(SlugNormalizer.resolveAndValidate("Luminary", "  Luminary-Brands-2026  "))
                .isEqualTo("luminary-brands-2026");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "-leading", "trailing-", "double--hyphen", "bad_underscore", "has space"})
    void rejectsInvalidSuppliedSlugWithValidationError(String badSlug) {
        assertThatThrownBy(() -> SlugNormalizer.resolveAndValidate("Valid Name", badSlug))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> {
                    DomainException de = (DomainException) ex;
                    assertThat(de.getHttpStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                    assertThat(de.getErrorCode()).isEqualTo("VALIDATION_ERROR");
                });
    }

    @Test
    void rejectsSuppliedSlugExceeding128Characters() {
        String tooLong = "a".repeat(129);
        assertThatThrownBy(() -> SlugNormalizer.resolveAndValidate("Valid Name", tooLong))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> {
                    DomainException de = (DomainException) ex;
                    assertThat(de.getHttpStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                    assertThat(de.getErrorCode()).isEqualTo("VALIDATION_ERROR");
                });
    }

    @Test
    void rejectsEmptyDerivedSlugWithValidationError() {
        assertThatThrownBy(() -> SlugNormalizer.resolveAndValidate("!!! ???", null))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> {
                    DomainException de = (DomainException) ex;
                    assertThat(de.getHttpStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                    assertThat(de.getErrorCode()).isEqualTo("VALIDATION_ERROR");
                });
    }
}
