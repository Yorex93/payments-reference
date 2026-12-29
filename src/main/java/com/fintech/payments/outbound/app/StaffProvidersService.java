package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.app.port.StaffProvidersUseCase;
import com.fintech.payments.ports.ProviderSwitches;
import com.fintech.payments.routing.KillSwitch;
import com.fintech.payments.shared.NotFoundException;

import java.util.Set;

/** Keeps the routing of this instance in step with what staff decided on any instance. */
public final class StaffProvidersService implements StaffProvidersUseCase {
    private final ProviderSwitches switches;
    private final KillSwitch killSwitch;
    private final Set<String> known;

    /** @param known the providers there are, because stopping a misspelt one would seem to work */
    public StaffProvidersService(ProviderSwitches switches, KillSwitch killSwitch, Set<String> known) {
        this.switches = switches;
        this.killSwitch = killSwitch;
        this.known = Set.copyOf(known);
        refresh();
    }

    @Override
    public void change(ProviderSwitchCommand command) {
        if (!known.contains(command.providerCode())) {
            throw new NotFoundException("unknown provider " + command.providerCode());
        }
        switches.record(command.providerCode(), command.stop(), command.actor(), command.reason());
        refresh();
    }

    @Override
    public Set<String> stopped() {
        return switches.stopped();
    }

    /** If this fails, the last known list stays in force. */
    public void refresh() {
        killSwitch.stopOnly(switches.stopped());
    }

    /** Every provider this service can send through. */
    public Set<String> known() {
        return known;
    }
}
