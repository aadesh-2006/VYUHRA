package com.vyuhra.core.common;

import com.vyuhra.core.config.CorrelationIdFilter;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.BadCredentialsException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void mapsUserDisabledTo403WithCorrelationId() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        String cid = UUID.randomUUID().toString();
        request.setAttribute(CorrelationIdFilter.ATTR_NAME, cid);

        ResponseEntity<ApiErrorResponse> response = handler.handleDomain(DomainException.userDisabled(), request);

        assertThat(response.getStatusCode().value()).isEqualTo(403);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().error().code()).isEqualTo("USER_DISABLED");
        assertThat(response.getBody().error().httpStatus()).isEqualTo(403);
        assertThat(response.getBody().error().correlationId()).isEqualTo(cid);
    }

    @Test
    void mapsUserNotProvisionedTo403() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        ResponseEntity<ApiErrorResponse> response = handler.handleDomain(DomainException.userNotProvisioned(), request);

        assertThat(response.getStatusCode().value()).isEqualTo(403);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().error().code()).isEqualTo("USER_NOT_PROVISIONED");
    }

    @Test
    void mapsNotFoundAndConflictAndAuthentication() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        ResponseEntity<ApiErrorResponse> notFound = handler.handleDomain(DomainException.notFound("missing"), request);
        assertThat(notFound.getStatusCode().value()).isEqualTo(404);
        assertThat(notFound.getBody().error().code()).isEqualTo("NOT_FOUND");

        ResponseEntity<ApiErrorResponse> conflict = handler.handleDomain(
                DomainException.conflict("ORG_SLUG_CONFLICT", "slug exists"), request);
        assertThat(conflict.getStatusCode().value()).isEqualTo(409);
        assertThat(conflict.getBody().error().code()).isEqualTo("ORG_SLUG_CONFLICT");

        ResponseEntity<ApiErrorResponse> unauth = handler.handleAuthentication(
                new BadCredentialsException("missing sub"), request);
        assertThat(unauth.getStatusCode().value()).isEqualTo(401);
        assertThat(unauth.getBody().error().code()).isEqualTo("UNAUTHORIZED");
    }
}
