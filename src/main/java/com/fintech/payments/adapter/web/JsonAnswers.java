package com.fintech.payments.adapter.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.accept.ContentNegotiationStrategy;
import org.springframework.web.accept.HeaderContentNegotiationStrategy;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.servlet.config.annotation.ContentNegotiationConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;

/**
 * Answers in JSON whatever a client asks for. Spring looks at {@code Accept} when it writes the answer,
 * after the payment was made, and a 406 would then say that nothing was done. The metrics do come in
 * more than one format.
 */
@Configuration
class JsonAnswers implements WebMvcConfigurer {
    @Override
    public void configureContentNegotiation(ContentNegotiationConfigurer negotiation) {
        var asked = new HeaderContentNegotiationStrategy();
        negotiation.strategies(List.of(request -> management(request) ? asked.resolveMediaTypes(request) : ContentNegotiationStrategy.MEDIA_TYPE_ALL_LIST));
    }

    private static boolean management(NativeWebRequest request) {
        return request.getNativeRequest(HttpServletRequest.class).getRequestURI().startsWith("/actuator");
    }
}
