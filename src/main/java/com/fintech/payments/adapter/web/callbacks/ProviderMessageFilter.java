package com.fintech.payments.adapter.web.callbacks;

import com.fintech.payments.adapter.web.BufferedRequest;
import com.fintech.payments.ports.ProviderMessageLog;
import com.fintech.payments.runtime.CorrelationContext;
import com.fintech.payments.shared.Limits;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistration;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.util.UUID;

/**
 * Stores each provider message as it arrived, before anything reads it. A message that cannot be
 * read is the one that will be needed. If storing fails so does the request, and the provider sends
 * it again. The server matches the path, so it is the same path that chooses the controller.
 */
@Component
@FilterRegistration(urlPatterns = "/callbacks/*", order = 0)
@Profile({"callbacks", "local"})
public class ProviderMessageFilter extends OncePerRequestFilter {
    private final ProviderMessageLog messages;

    public ProviderMessageFilter(ProviderMessageLog messages) {
        this.messages = messages;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var buffered = BufferedRequest.of(request);
        var id = UUID.randomUUID();
        // One that is too long is kept as far as it was read, which is enough to ask the provider about it.
        messages.received(new ProviderMessageLog.Message(id, Limits.shorten(request.getRequestURI(), Limits.IDENTIFIER),
                buffered.text(), CorrelationContext.current()));
        var held = new ContentCachingResponseWrapper(response);
        chain.doFilter(buffered, held);
        // After a 5xx the provider sends it again. After a 4xx it does not, so staff must be able to see it
        // before the provider gets the answer.
        if (held.getStatus() >= 400 && held.getStatus() < 500) {
            messages.refused(id, held.getStatus());
        }
        held.copyBodyToResponse();
    }
}
