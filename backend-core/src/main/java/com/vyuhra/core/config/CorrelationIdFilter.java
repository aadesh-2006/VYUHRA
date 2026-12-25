package com.vyuhra.core.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vyuhra.core.common.ApiErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Ensures every HTTP request and response carries a valid canonical UUID correlation_id (X-Correlation-Id)
 * and populates MDC before security filters execute.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final String HEADER_NAME = "X-Correlation-Id";
    public static final String MDC_KEY = "correlation_id";
    public static final String ATTR_NAME = CorrelationIdFilter.class.getName() + ".CORRELATION_ID";

    private static final Pattern CANONICAL_UUID_PATTERN =
            Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String header = request.getHeader(HEADER_NAME);
        String correlationId;
        if (!StringUtils.hasText(header)) {
            correlationId = UUID.randomUUID().toString();
        } else {
            try {
                correlationId = parseCanonicalUuid(header);
            } catch (IllegalArgumentException ex) {
                String generatedId = UUID.randomUUID().toString();
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setHeader(HEADER_NAME, generatedId);
                ApiErrorResponse errorResponse = ApiErrorResponse.of(
                        "INVALID_REQUEST",
                        "X-Correlation-Id must be a valid UUID.",
                        HttpServletResponse.SC_BAD_REQUEST,
                        generatedId,
                        false,
                        List.of(new ApiErrorResponse.ErrorDetail(HEADER_NAME, "Must be a valid UUID.")),
                        Map.of()
                );
                OBJECT_MAPPER.writeValue(response.getWriter(), errorResponse);
                return;
            }
        }
        request.setAttribute(ATTR_NAME, correlationId);
        response.setHeader(HEADER_NAME, correlationId);
        MDC.put(MDC_KEY, correlationId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }

    public static String resolveFromRequest(HttpServletRequest request) {
        Object attr = request.getAttribute(ATTR_NAME);
        if (attr instanceof String value && StringUtils.hasText(value)) {
            return value;
        }
        String header = request.getHeader(HEADER_NAME);
        if (StringUtils.hasText(header)) {
            try {
                return parseCanonicalUuid(header);
            } catch (IllegalArgumentException ignored) {
                return UUID.randomUUID().toString();
            }
        }
        return UUID.randomUUID().toString();
    }

    private static String parseCanonicalUuid(String raw) {
        String trimmed = raw.trim();
        if (!CANONICAL_UUID_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Non-canonical UUID format");
        }
        return UUID.fromString(trimmed).toString();
    }
}
