package com.vyuhra.core.organization;

import com.vyuhra.core.config.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Organization creation and tenant-scoped retrieval endpoints (API_CONTRACTS.md Section 8A).
 */
@RestController
@RequestMapping("/api/v1/orgs")
public class OrganizationController {

    private final OrganizationService organizationService;

    public OrganizationController(OrganizationService organizationService) {
        this.organizationService = organizationService;
    }

    @PostMapping
    public ResponseEntity<OrganizationResponse> createOrganization(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreateOrganizationRequest request,
            HttpServletRequest httpRequest
    ) {
        UUID correlationId = UUID.fromString(CorrelationIdFilter.resolveFromRequest(httpRequest));
        OrganizationResponse response = organizationService.createOrganization(jwt, request, correlationId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{org_id}")
    public ResponseEntity<OrganizationResponse> getOrganization(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("org_id") UUID orgId
    ) {
        return ResponseEntity.ok(organizationService.getOrganization(jwt, orgId));
    }
}
