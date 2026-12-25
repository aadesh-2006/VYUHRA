package com.vyuhra.core.organization;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Authenticated user's pending invitation discovery endpoint.
 */
@RestController
@RequestMapping("/api/v1/me")
public class UserInvitationController {

    private final InvitationService invitationService;

    public UserInvitationController(InvitationService invitationService) {
        this.invitationService = invitationService;
    }

    @GetMapping("/invitations")
    public ResponseEntity<List<InvitationResponse>> listMyInvitations(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(invitationService.listMyInvitations(jwt));
    }
}
