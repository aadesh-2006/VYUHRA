package com.vyuhra.core.organization;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

public record UpdateMembershipRequest(
        @JsonProperty("system_role_id") UUID systemRoleId,
        @JsonProperty("org_role_id") UUID orgRoleId,
        @JsonProperty("status") MembershipStatus status
) {
}
