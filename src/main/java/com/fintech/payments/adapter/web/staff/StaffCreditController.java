package com.fintech.payments.adapter.web.staff;

import com.fintech.payments.adapter.web.WebMappings;
import com.fintech.payments.adapter.web.dto.CreditAttentionResponse;
import com.fintech.payments.adapter.web.dto.CreditDecisionResponse;
import com.fintech.payments.adapter.web.dto.ResolveReturnRequest;
import com.fintech.payments.adapter.web.dto.StaffDecisionRequest;
import com.fintech.payments.inbound.app.ResolveReturnCommand;
import com.fintech.payments.inbound.app.StaffDecisionCommand;
import com.fintech.payments.inbound.app.port.StaffCreditsUseCase;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Staff decisions about credits that cannot finish by themselves. A role of its own, because
 * nothing here checks who is calling: keep it off any network that customers can reach.
 */
@RestController
@Profile({"staff", "local"})
@RequestMapping("/staff/credits")
public class StaffCreditController {
    private static final int LISTED = 200;

    private final StaffCreditsUseCase credits;

    public StaffCreditController(StaffCreditsUseCase credits) {
        this.credits = credits;
    }

    @GetMapping("/attention")
    public List<CreditAttentionResponse> attention() {
        return credits.attention(LISTED).stream().map(WebMappings::attention).toList();
    }

    @PostMapping("/{creditId}/release")
    public CreditDecisionResponse release(@PathVariable UUID creditId, @Valid @RequestBody StaffDecisionRequest request) {
        return WebMappings.decision(credits.release(command(creditId, request)));
    }

    @PostMapping("/{creditId}/give-back")
    public CreditDecisionResponse giveBack(@PathVariable UUID creditId, @Valid @RequestBody StaffDecisionRequest request) {
        return WebMappings.decision(credits.giveBack(command(creditId, request)));
    }

    @PostMapping("/{creditId}/retry-return")
    public CreditDecisionResponse retryReturn(@PathVariable UUID creditId, @Valid @RequestBody StaffDecisionRequest request) {
        return WebMappings.decision(credits.retryReturn(command(creditId, request)));
    }

    @PostMapping("/{creditId}/cancel-return")
    public CreditDecisionResponse cancelReturn(@PathVariable UUID creditId, @Valid @RequestBody StaffDecisionRequest request) {
        return WebMappings.decision(credits.cancelReturn(command(creditId, request)));
    }

    @PostMapping("/{creditId}/resolve-return")
    public CreditDecisionResponse resolveReturn(@PathVariable UUID creditId, @Valid @RequestBody ResolveReturnRequest request) {
        return WebMappings.decision(credits.resolveReturn(WebMappings.valid(() -> new ResolveReturnCommand(
                creditId, request.expectedVersion(), request.actor(), request.paid(), request.evidence()))));
    }

    private static StaffDecisionCommand command(UUID creditId, StaffDecisionRequest request) {
        return WebMappings.valid(() -> new StaffDecisionCommand(creditId, request.expectedVersion(), request.actor(), request.reason()));
    }
}
