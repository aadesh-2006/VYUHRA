package com.vyuhra.core.organization;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request payload for POST /api/v1/orgs.
 */
public record CreateOrganizationRequest(
        @NotBlank(message = "must not be blank")
        @Size(max = 255, message = "must not exceed 255 characters")
        @JsonProperty("name")
        String name,

        @JsonProperty("slug")
        String slug
) {
}
