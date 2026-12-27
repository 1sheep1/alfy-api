package com.alfy.api.security;

import com.alfy.api.common.ApiResponse;
import com.alfy.api.common.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 针对公开写接口与后台登录接口的内存滑动窗口限流，防止垃圾询盘刷库、404 表膨胀和暴力破解。
 */
@Component
@RequiredArgsConstructor
public class PublicRateLimitFilter extends OncePerRequestFilter {

    private static final int MAX_BUCKETS = 20_000;
    private static final RateRule INQUIRY_RULE = new RateRule("inquiry", 10, 10 * 60_000L);
    private static final RateRule NOT_FOUND_RULE = new RateRule("not-found", 60, 60_000L);
    private static final RateRule LOGIN_RULE = new RateRule("login", 10, 10 * 60_000L);

    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, CounterWindow> windows = new ConcurrentHashMap<>();

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        RateRule rule = matchRule(request);
        if (rule == null) {
            filterChain.doFilter(request, response);
            return;
        }
        String clientIp = extractClientIp(request);
        long now = System.currentTimeMillis();
        if (!allow(rule, clientIp, now)) {
            response.setStatus(ErrorCode.TOO_MANY_REQUESTS.getHttpStatus().value());
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setHeader("Retry-After", String.valueOf(Math.max(1L, rule.windowMillis() / 1000L)));
            objectMapper.writeValue(
                    response.getWriter(),
                    ApiResponse.failure(ErrorCode.TOO_MANY_REQUESTS.getCode(), ErrorCode.TOO_MANY_REQUESTS.getMessage())
            );
            return;
        }
        filterChain.doFilter(request, response);
    }

    boolean allow(RateRule rule, String clientIp, long nowMillis) {
        if (windows.size() >= MAX_BUCKETS) {
            windows.entrySet().removeIf(entry -> entry.getValue().expiresAt <= nowMillis);
            if (windows.size() >= MAX_BUCKETS) {
                windows.clear();
            }
        }
        String key = rule.name() + ":" + clientIp;
        CounterWindow current = windows.compute(key, (ignored, existing) -> {
            if (existing == null || existing.expiresAt <= nowMillis) {
                return new CounterWindow(1, nowMillis + rule.windowMillis());
            }
            return new CounterWindow(existing.count + 1, existing.expiresAt);
        });
        return current.count <= rule.maxRequests();
    }

    private static RateRule matchRule(HttpServletRequest request) {
        if (!HttpMethod.POST.matches(request.getMethod())) {
            return null;
        }
        String path = request.getRequestURI();
        if ("/api/v1/public/inquiries".equals(path)) {
            return INQUIRY_RULE;
        }
        if ("/api/v1/public/not-found".equals(path)) {
            return NOT_FOUND_RULE;
        }
        if ("/api/v1/admin/auth/login".equals(path)) {
            return LOGIN_RULE;
        }
        return null;
    }

    private static String extractClientIp(HttpServletRequest request) {
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        String remote = request.getRemoteAddr();
        return remote == null || remote.isBlank() ? "unknown" : remote;
    }

    record RateRule(String name, int maxRequests, long windowMillis) { }

    private record CounterWindow(int count, long expiresAt) { }
}
