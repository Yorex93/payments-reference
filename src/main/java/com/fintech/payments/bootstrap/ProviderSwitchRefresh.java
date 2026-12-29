package com.fintech.payments.bootstrap;

import com.fintech.payments.outbound.app.StaffProvidersService;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Runs in every role that can send a payment, so that a provider stopped on one instance is stopped on all. */
@Configuration
@Profile("!migrate")
@EnableScheduling
public class ProviderSwitchRefresh {
    private final StaffProvidersService providers;

    public ProviderSwitchRefresh(StaffProvidersService providers) {
        this.providers = providers;
    }

    @Scheduled(fixedDelay = 5_000, initialDelay = 5_000)
    public void refresh() {
        providers.refresh();
    }
}
