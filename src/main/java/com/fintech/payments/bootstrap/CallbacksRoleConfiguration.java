package com.fintech.payments.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Marks the callbacks role. The provider webhook controller activates on
 * {@code callbacks} or {@code local}.
 */
@Configuration
@Profile({"callbacks", "local"})
public class CallbacksRoleConfiguration {
}
