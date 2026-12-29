package com.fintech.payments.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Marks the API role. Transfer, merchant, and customer-feed controllers activate on
 * {@code api} or {@code local} through their own {@code @Profile}.
 */
@Configuration
@Profile({"api", "local"})
public class ApiRoleConfiguration {
}
