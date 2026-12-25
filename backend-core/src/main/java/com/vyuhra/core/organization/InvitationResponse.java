package com.vyuhra.core.organization;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

public record InvitationResponse(
        @JsonProperty("id") UUID id,
        @JsonProperty("org_id") UUID orgId,
        @JsonProperty("org_name") String orgName,
        @JsonProperty("org_slug") String orgSlug,
        @JsonProperty("system_role_id") UUID systemRoleId,
        @JsonProperty("system_role_name") String systemRoleName,
        @JsonProperty("org_role_id") UUID orgRoleId,
        @JsonProperty("org_role_name") String orgRoleName,
        @JsonProperty("status") InvitationStatus status,
        @JsonProperty("expires_at") Instant expiresAt,
        @JsonProperty("created_at") Instant createdAt
) {
}
