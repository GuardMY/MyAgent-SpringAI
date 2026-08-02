package com.myagent.common.filter;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;

/**
 * 请求日志拦截器 — 全链路日志记录
 * 记录每次API请求的路径、方法、参数、耗时、响应状态
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLoggingFilter implements Filter {

    /** 超过此阈值的请求会输出WARN级别日志 */
    private static final long SLOW_REQUEST_THRESHOLD_MS = 3000;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response,
                         FilterChain chain) throws IOException, ServletException {

        if (!(request instanceof HttpServletRequest httpRequest)) {
            chain.doFilter(request, response);
            return;
        }

        HttpServletResponse httpResponse = (HttpServletResponse) response;
        Instant startTime = Instant.now();

        String uri = httpRequest.getRequestURI();

        // SSE / 流式端点不能使用 ContentCachingResponseWrapper，
        // 否则所有数据会被缓冲在内存中，直到请求结束才一次性写出，
        // 导致前端流式输出无反应。
        boolean isStreamingEndpoint = uri.contains("/chat/stream")
                || uri.contains("/config/models/stream");

        if (isStreamingEndpoint) {
            // 流式端点：仅包装请求以记录日志，响应直接透传
            ContentCachingRequestWrapper requestWrapper = new ContentCachingRequestWrapper(httpRequest);
            try {
                chain.doFilter(requestWrapper, response);
            } finally {
                long duration = Duration.between(startTime, Instant.now()).toMillis();
                int status = httpResponse.getStatus();

                String method = httpRequest.getMethod();
                String queryString = httpRequest.getQueryString();
                String path = queryString != null ? uri + "?" + queryString : uri;

                String requestBody = getBodySummary(requestWrapper.getContentAsByteArray(),
                        requestWrapper.getCharacterEncoding());

                if (status >= 500) {
                    log.error("API STREAM ERROR: {} {} -> {} ({}ms) body={}",
                            method, path, status, duration, requestBody);
                } else if (duration > SLOW_REQUEST_THRESHOLD_MS) {
                    log.warn("API STREAM SLOW: {} {} -> {} ({}ms)", method, path, status, duration);
                } else {
                    log.info("API STREAM: {} {} -> {} ({}ms)", method, path, status, duration);
                }
            }
            return;
        }

        // 普通端点：包装请求/响应以便读取body
        ContentCachingRequestWrapper requestWrapper = new ContentCachingRequestWrapper(httpRequest);
        ContentCachingResponseWrapper responseWrapper = new ContentCachingResponseWrapper(httpResponse);

        try {
            chain.doFilter(requestWrapper, responseWrapper);
        } finally {
            long duration = Duration.between(startTime, Instant.now()).toMillis();
            int status = responseWrapper.getStatus();

            String method = httpRequest.getMethod();
            String queryString = httpRequest.getQueryString();
            String path = queryString != null ? uri + "?" + queryString : uri;

            // 请求体摘要 (限制长度)
            String requestBody = getBodySummary(requestWrapper.getContentAsByteArray(),
                    requestWrapper.getCharacterEncoding());

            // 根据响应时间选择日志级别
            if (status >= 500) {
                log.error("API ERROR: {} {} -> {} ({}ms) body={}",
                        method, path, status, duration, requestBody);
            } else if (duration > SLOW_REQUEST_THRESHOLD_MS) {
                log.warn("API SLOW: {} {} -> {} ({}ms)", method, path, status, duration);
            } else {
                log.info("API: {} {} -> {} ({}ms)", method, path, status, duration);
            }

            // 确保响应体被正确写回
            responseWrapper.copyBodyToResponse();
        }
    }

    private String getBodySummary(byte[] content, String encoding) {
        if (content.length == 0) return "";
        String body = new String(content, encoding != null
                ? java.nio.charset.Charset.forName(encoding)
                : StandardCharsets.UTF_8);
        // 限制日志中的body长度
        if (body.length() > 200) {
            return body.substring(0, 200) + "...";
        }
        return body;
    }
}
