package com.fintech.payments.adapter.web.api;

import com.fintech.payments.adapter.web.WebMappings;
import com.fintech.payments.adapter.web.dto.CreditDecisionResponse;
import com.fintech.payments.adapter.web.dto.MerchantDecisionRequest;
import com.fintech.payments.inbound.app.AcceptIncomingCreditCommand;
import com.fintech.payments.inbound.app.RejectIncomingCreditCommand;
import com.fintech.payments.inbound.app.port.AcceptIncomingCreditUseCase;
import com.fintech.payments.inbound.app.port.RejectIncomingCreditUseCase;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * API inbound adapter for merchant accept and reject. It calls use-case ports only.
 */
@RestController
@Profile({"api", "local"})
@RequestMapping("/api/credits")
public class MerchantCreditController {
    private final AcceptIncomingCreditUseCase acceptCredit;
    private final RejectIncomingCreditUseCase rejectCredit;

    public MerchantCreditController(
            AcceptIncomingCreditUseCase acceptCredit,
            RejectIncomingCreditUseCase rejectCredit
    ) {
        this.acceptCredit = acceptCredit;
        this.rejectCredit = rejectCredit;
    }

    @PostMapping("/{creditId}/accept")
    public CreditDecisionResponse accept(
            @PathVariable UUID creditId,
            @Valid @RequestBody MerchantDecisionRequest request
    ) {
        return WebMappings.decision(acceptCredit.accept(WebMappings.valid(() -> new AcceptIncomingCreditCommand(
                creditId,
                request.expectedVersion(),
                request.actorOrReason()
        ))));
    }

    @PostMapping("/{creditId}/reject")
    public CreditDecisionResponse reject(
            @PathVariable UUID creditId,
            @Valid @RequestBody MerchantDecisionRequest request
    ) {
        return WebMappings.decision(rejectCredit.reject(WebMappings.valid(() -> new RejectIncomingCreditCommand(
                creditId,
                request.expectedVersion(),
                request.actorOrReason(),
                request.actor() == null || request.actor().isBlank() ? null : request.actor()
        ))));
    }
}
