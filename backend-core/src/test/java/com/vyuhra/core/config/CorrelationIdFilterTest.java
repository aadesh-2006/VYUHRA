package com.vyuhra.core.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class CorrelationIdFilterTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private final CorrelationIdFilter filter = new CorrelationIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void generatesValidUuidWhenHeaderIsMissing() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> mdcInsideChain = new AtomicReference<>();

        FilterChain chain = (req, res) -> mdcInsideChain.set(MDC.get(CorrelationIdFilter.MDC_KEY));

        filter.doFilter(request, response, chain);

        String responseHeader = response.getHeader(CorrelationIdFilter.HEADER_NAME);
        assertThat(responseHeader).isNotBlank();
        UUID parsed = UUID.fromString(responseHeader);
        assertThat(parsed.toString()).isEqualTo(responseHeader);
        assertThat(request.getAttribute(CorrelationIdFilter.ATTR_NAME)).isEqualTo(responseHeader);
        assertThat(mdcInsideChain.get()).isEqualTo(responseHeader);
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void generatesValidUuidWhenHeaderIsBlank() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(CorrelationIdFilter.HEADER_NAME, "   ");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> mdcInsideChain = new AtomicReference<>();

        FilterChain chain = (req, res) -> mdcInsideChain.set(MDC.get(CorrelationIdFilter.MDC_KEY));

        filter.doFilter(request, response, chain);

        String responseHeader = response.getHeader(CorrelationIdFilter.HEADER_NAME);
        assertThat(responseHeader).isNotBlank();
        assertThat(UUID.fromString(responseHeader).toString()).isEqualTo(responseHeader);
        assertThat(request.getAttribute(CorrelationIdFilter.ATTR_NAME)).isEqualTo(responseHeader);
        assertThat(mdcInsideChain.get()).isEqualTo(responseHeader);
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void preservesValidCallerSuppliedUuid() throws Exception {
        String validUuid = "11111111-2222-4333-8444-555555555555";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(CorrelationIdFilter.HEADER_NAME, validUuid);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> mdcInsideChain = new AtomicReference<>();

        FilterChain chain = (req, res) -> mdcInsideChain.set(MDC.get(CorrelationIdFilter.MDC_KEY));

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(CorrelationIdFilter.HEADER_NAME)).isEqualTo(validUuid);
        assertThat(request.getAttribute(CorrelationIdFilter.ATTR_NAME)).isEqualTo(validUuid);
        assertThat(mdcInsideChain.get()).isEqualTo(validUuid);
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void rejectsMalformedCorrelationIdWithStandardErrorEnvelope() throws Exception {
        String malformed = "not-a-uuid";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(CorrelationIdFilter.HEADER_NAME, malformed);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Boolean> chainInvoked = new AtomicReference<>(false);

        FilterChain chain = (req, res) -> chainInvoked.set(true);

        filter.doFilter(request, response, chain);

        assertThat(chainInvoked.get()).isFalse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(request.getAttribute(CorrelationIdFilter.ATTR_NAME)).isNull();
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();

        String responseHeader = response.getHeader(CorrelationIdFilter.HEADER_NAME);
        assertThat(responseHeader).isNotBlank().isNotEqualTo(malformed);
        assertThat(UUID.fromString(responseHeader).toString()).isEqualTo(responseHeader);

        JsonNode body = OBJECT_MAPPER.readTree(response.getContentAsString());
        JsonNode error = body.get("error");
        assertThat(error).isNotNull();
        assertThat(error.get("code").asText()).isEqualTo("INVALID_REQUEST");
        assertThat(error.get("http_status").asInt()).isEqualTo(400);
        assertThat(error.get("correlation_id").asText()).isEqualTo(responseHeader);
        assertThat(error.get("retryable").asBoolean()).isFalse();
        assertThat(error.get("details").get(0).get("field").asText()).isEqualTo(CorrelationIdFilter.HEADER_NAME);
    }

    @Test
    void normalizesUppercaseCanonicalUuidToLowercase() throws Exception {
        String uppercaseUuid = "11111111-2222-4333-8444-5555555555AA";
        String expectedLowercase = uppercaseUuid.toLowerCase();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(CorrelationIdFilter.HEADER_NAME, uppercaseUuid);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> mdcInsideChain = new AtomicReference<>();

        FilterChain chain = (req, res) -> mdcInsideChain.set(MDC.get(CorrelationIdFilter.MDC_KEY));

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(CorrelationIdFilter.HEADER_NAME)).isEqualTo(expectedLowercase);
        assertThat(request.getAttribute(CorrelationIdFilter.ATTR_NAME)).isEqualTo(expectedLowercase);
        assertThat(mdcInsideChain.get()).isEqualTo(expectedLowercase);
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();

        MockHttpServletRequest resolveRequest = new MockHttpServletRequest();
        resolveRequest.addHeader(CorrelationIdFilter.HEADER_NAME, uppercaseUuid);
        assertThat(CorrelationIdFilter.resolveFromRequest(resolveRequest)).isEqualTo(expectedLowercase);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "1-1-1-1-1",
            "1234567-1234-1234-1234-123456789012",
            "12345678-123-1234-1234-123456789012",
            "12345678-1234-1234-1234-1234567890123",
            "11111111222243338444555555555555"
    })
    void rejectsNonCanonicalUuidFormats(String invalidUuid) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(CorrelationIdFilter.HEADER_NAME, invalidUuid);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Boolean> chainInvoked = new AtomicReference<>(false);

        FilterChain chain = (req, res) -> chainInvoked.set(true);

        filter.doFilter(request, response, chain);

        assertThat(chainInvoked.get()).isFalse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(request.getAttribute(CorrelationIdFilter.ATTR_NAME)).isNull();
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();

        String responseHeader = response.getHeader(CorrelationIdFilter.HEADER_NAME);
        assertThat(responseHeader).isNotBlank().isNotEqualTo(invalidUuid);
        assertThat(responseHeader).matches("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

        String resolved = CorrelationIdFilter.resolveFromRequest(request);
        assertThat(resolved).isNotEqualTo(invalidUuid);
        assertThat(resolved).matches("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    }
}
