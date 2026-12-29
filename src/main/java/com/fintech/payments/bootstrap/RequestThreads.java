package com.fintech.payments.bootstrap;

import org.apache.tomcat.util.threads.VirtualThreadExecutor;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Gives each request a virtual thread. A request mostly waits for a provider, and with a fixed number
 * of threads one slow provider would keep every other request waiting, the health check included. What
 * limits the work is the provider's slots and the server's connections.
 *
 * <p>{@code spring.threads.virtual.enabled} would do this too, but it also runs every scheduled job
 * with a fixed delay on one thread, where a slow one would hold up the relay.
 */
@Configuration
class RequestThreads {
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> requestsOnVirtualThreads() {
        return server -> server.addProtocolHandlerCustomizers(
                handler -> handler.setExecutor(new VirtualThreadExecutor("request-")));
    }
}
