package com.fintech.payments.adapter.web.staff;

import com.fintech.payments.adapter.web.WebMappings;
import com.fintech.payments.adapter.web.dto.ProviderSwitchRequest;
import com.fintech.payments.outbound.app.ProviderSwitchCommand;
import com.fintech.payments.outbound.app.port.StaffProvidersUseCase;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;

/** Takes a provider out of routing during an incident. As with the other staff paths, nothing here checks who is calling. */
@RestController
@Profile({"staff", "local"})
@RequestMapping("/staff/providers")
public class StaffProviderController {
    private final StaffProvidersUseCase providers;

    public StaffProviderController(StaffProvidersUseCase providers) {
        this.providers = providers;
    }

    @GetMapping("/stopped")
    public Set<String> stopped() {
        return providers.stopped();
    }

    @PostMapping("/{providerCode}/stop")
    public Set<String> stop(@PathVariable String providerCode, @Valid @RequestBody ProviderSwitchRequest request) {
        return change(providerCode, true, request);
    }

    @PostMapping("/{providerCode}/start")
    public Set<String> start(@PathVariable String providerCode, @Valid @RequestBody ProviderSwitchRequest request) {
        return change(providerCode, false, request);
    }

    private Set<String> change(String providerCode, boolean stop, ProviderSwitchRequest request) {
        providers.change(WebMappings.valid(() -> new ProviderSwitchCommand(providerCode, stop, request.actor(), request.reason())));
        return providers.stopped();
    }
}
