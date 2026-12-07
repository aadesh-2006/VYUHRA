package com.vyuhra.core.common;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

/**
 * Standard error response envelope aligned with API_CONTRACTS.md Section 7.
 */
public record ApiErrorResponse(
        @JsonProperty("error") ErrorBody error
) {
    public static ApiErrorResponse of(
            String code,
            String message,
            int httpStatus,
            String correlationId,
            boolean retryable,
            List<ErrorDetail> details,
            Map<String, Object> context
    ) {
        return new ApiErrorResponse(new ErrorBody(
                code,
                message,
                httpStatus,
                correlationId,
                retryable,
                details == null ? List.of() : details,
                context == null ? Map.of() : context
        ));
    }

    public record ErrorBody(
            @JsonProperty("code") String code,
            @JsonProperty("message") String message,
            @JsonProperty("http_status") int httpStatus,
            @JsonProperty("correlation_id") String correlationId,
            @JsonProperty("retryable") boolean retryable,
            @JsonProperty("details") List<ErrorDetail> details,
            @JsonProperty("context") Map<String, Object> context
    ) {}

    public record ErrorDetail(
            @JsonProperty("field") String field,
            @JsonProperty("issue") String issue
    ) {}
}
