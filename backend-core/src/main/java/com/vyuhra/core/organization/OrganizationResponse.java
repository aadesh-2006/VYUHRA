package com.vyuhra.core.organization;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

/**
 * Response payload for POST /api/v1/orgs and GET /api/v1/orgs/{org_id}.
 */
public record OrganizationResponse(
        @JsonProperty("id") UUID id,
        @JsonProperty("name") String name,
        @JsonProperty("slug") String slug,
        @JsonProperty("status") OrganizationStatus status,
        @JsonProperty("created_at") Instant createdAt
) {
    public static OrganizationResponse from(OrganizationEntity entity) {
        return new OrganizationResponse(
                entity.getId(),
                entity.getName(),
                entity.getSlug(),
                entity.getStatus(),
                entity.getCreatedAt()
        );
    }
}
