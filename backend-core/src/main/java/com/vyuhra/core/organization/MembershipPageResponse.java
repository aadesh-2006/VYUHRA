package com.vyuhra.core.organization;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record MembershipPageResponse(
        @JsonProperty("items") List<MembershipResponse> items,
        @JsonProperty("page") int page,
        @JsonProperty("size") int size,
        @JsonProperty("total_elements") long totalElements,
        @JsonProperty("total_pages") int totalPages
) {
}
