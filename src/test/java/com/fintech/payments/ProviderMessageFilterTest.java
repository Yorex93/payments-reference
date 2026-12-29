package com.fintech.payments;

import com.fintech.payments.adapter.web.callbacks.ProviderMessageFilter;
import com.fintech.payments.ports.ProviderMessageLog;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** After a 4xx the provider does not send its message again, so staff must be able to find it by then. */
class ProviderMessageFilterTest {
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private boolean away;

    @Test
    void aRefusalIsNotSentBeforeStaffCanSeeIt() {
        away = true;

        assertThrows(IllegalStateException.class, this::refuse);

        assertFalse(response.isCommitted(), "the provider has its 4xx, and nobody will look at the message");
    }

    @Test
    void theRefusalArrivesAsItWasWritten() throws Exception {
        refuse();

        assertEquals(409, response.getStatus());
        assertEquals("demo-refusal", response.getContentAsString());
    }

    private void refuse() throws Exception {
        new ProviderMessageFilter(log()).doFilter(new MockHttpServletRequest("POST", "/callbacks/inbound"), response, (request, answer) -> {
            ((HttpServletResponse) answer).setStatus(409);
            answer.getWriter().write("demo-refusal");
            answer.flushBuffer();
        });
    }

    private ProviderMessageLog log() {
        return (ProviderMessageLog) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ProviderMessageLog.class}, (proxy, method, arguments) -> {
            if (away && method.getName().equals("refused")) {
                throw new IllegalStateException("the database is away");
            }
            return null;
        });
    }
}
