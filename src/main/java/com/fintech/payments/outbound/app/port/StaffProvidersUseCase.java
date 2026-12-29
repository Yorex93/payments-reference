package com.fintech.payments.outbound.app.port;

import com.fintech.payments.outbound.app.ProviderSwitchCommand;

import java.util.Set;

/** Lets staff stop sending to a provider. Payments already sent to it go on. */
public interface StaffProvidersUseCase {
    /** Applies here at once and on other instances within seconds. */
    void change(ProviderSwitchCommand command);

    Set<String> stopped();
}
