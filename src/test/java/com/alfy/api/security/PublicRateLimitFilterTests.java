package com.alfy.api.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class PublicRateLimitFilterTests {

    private final PublicRateLimitFilter filter = new PublicRateLimitFilter(new ObjectMapper());

    @Test
    void blocksExcessiveRequestsFromSameIpAndIsolatesOtherIps() throws Exception {
        for (int i = 0; i < 10; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/public/inquiries");
            request.setRemoteAddr("203.0.113.10");
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response, new MockFilterChain());
            assertThat(response.getStatus()).isEqualTo(200);
        }

        MockHttpServletRequest blockedRequest = new MockHttpServletRequest("POST", "/api/v1/public/inquiries");
        blockedRequest.setRemoteAddr("203.0.113.10");
        MockHttpServletResponse blockedResponse = new MockHttpServletResponse();
        filter.doFilter(blockedRequest, blockedResponse, new MockFilterChain());
        assertThat(blockedResponse.getStatus()).isEqualTo(429);
        assertThat(blockedResponse.getContentAsString()).contains("42900");

        MockHttpServletRequest otherIpRequest = new MockHttpServletRequest("POST", "/api/v1/public/inquiries");
        otherIpRequest.setRemoteAddr("203.0.113.11");
        MockHttpServletResponse otherIpResponse = new MockHttpServletResponse();
        filter.doFilter(otherIpRequest, otherIpResponse, new MockFilterChain());
        assertThat(otherIpResponse.getStatus()).isEqualTo(200);
    }
}
