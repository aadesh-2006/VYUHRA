package com.vyuhra.core.organization;

import com.vyuhra.core.config.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Organization membership and invitation endpoints (API_CONTRACTS.md Section 8A).
 */
@RestController
@RequestMapping("/api/v1/orgs/{org_id}")
public class OrganizationMembershipController {

    private final MembershipService membershipService;
    private final InvitationService invitationService;

    public OrganizationMembershipController(
            MembershipService membershipService,
            InvitationService invitationService
    ) {
        this.membershipService = membershipService;
        this.invitationService = invitationService;
    }

    @GetMapping("/memberships")
    public ResponseEntity<MembershipPageResponse> listMemberships(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("org_id") UUID orgId,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "50") int size
    ) {
        return ResponseEntity.ok(membershipService.listMemberships(jwt, orgId, page, size));
    }

    @PatchMapping("/memberships/{membership_id}")
    public ResponseEntity<MembershipResponse> updateOrRevokeMembership(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("org_id") UUID orgId,
            @PathVariable("membership_id") UUID membershipId,
            @RequestBody UpdateMembershipRequest request,
            HttpServletRequest httpRequest
    ) {
        UUID correlationId = UUID.fromString(CorrelationIdFilter.resolveFromRequest(httpRequest));
        return ResponseEntity.ok(membershipService.updateOrRevokeMembership(
                jwt, orgId, membershipId, request, correlationId
        ));
    }

    @PostMapping("/invitations")
    public ResponseEntity<InvitationResponse> createInvitation(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("org_id") UUID orgId,
            @Valid @RequestBody CreateInvitationRequest request,
            HttpServletRequest httpRequest
    ) {
        UUID correlationId = UUID.fromString(CorrelationIdFilter.resolveFromRequest(httpRequest));
        InvitationResponse response = invitationService.createInvitation(jwt, orgId, request, correlationId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/invitations/{invitation_id}/accept")
    public ResponseEntity<MembershipResponse> acceptInvitation(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("org_id") UUID orgId,
            @PathVariable("invitation_id") UUID invitationId,
            HttpServletRequest httpRequest
    ) {
        UUID correlationId = UUID.fromString(CorrelationIdFilter.resolveFromRequest(httpRequest));
        return ResponseEntity.ok(invitationService.acceptInvitation(jwt, orgId, invitationId, correlationId));
    }
}
