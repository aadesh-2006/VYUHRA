package com.vyuhra.core.organization;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CreateInvitationRequest(
        @NotBlank(message = "must not be blank")
        @Email(message = "must be a valid email address")
        @Size(max = 320, message = "must not exceed 320 characters")
        @JsonProperty("email")
        String email,

        @JsonProperty("system_role_id")
        UUID systemRoleId,

        @JsonProperty("org_role_id")
        UUID orgRoleId
) {
}
