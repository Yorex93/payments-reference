package com.fintech.payments.adapter.web;

import com.fintech.payments.runtime.CorrelationContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Gives every request a correlation id: the caller's, or a new one. It is on every log line, on
 * the domain events the request causes, and on the response, so that a customer's complaint leads to both.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationFilter extends OncePerRequestFilter {
    static final String HEADER = "X-Correlation-Id";
    /** Nothing that could forge a log line, and no longer than its column. */
    private static final Pattern ACCEPTABLE = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) {
        var asked = request.getHeader(HEADER);
        var id = asked != null && ACCEPTABLE.matcher(asked).matches() ? asked : UUID.randomUUID().toString();
        response.setHeader(HEADER, id);
        try (var ignored = MDC.putCloseable("correlationId", id)) {
            CorrelationContext.call(id, () -> {
                chain.doFilter(request, response);
                return null;
            });
        }
    }
}
