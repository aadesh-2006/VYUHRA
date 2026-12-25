package com.vyuhra.core.organization;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

public record MembershipResponse(
        @JsonProperty("id") UUID id,
        @JsonProperty("org_id") UUID orgId,
        @JsonProperty("user_id") UUID userId,
        @JsonProperty("email") String email,
        @JsonProperty("display_name") String displayName,
        @JsonProperty("status") MembershipStatus status,
        @JsonProperty("system_role_id") UUID systemRoleId,
        @JsonProperty("system_role_name") String systemRoleName,
        @JsonProperty("org_role_id") UUID orgRoleId,
        @JsonProperty("org_role_name") String orgRoleName,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("updated_at") Instant updatedAt
) {
}
