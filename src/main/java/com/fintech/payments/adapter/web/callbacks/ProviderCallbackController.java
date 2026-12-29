package com.fintech.payments.adapter.web.callbacks;

import com.fintech.payments.adapter.web.WebMappings;
import com.fintech.payments.adapter.web.dto.InboundCallbackRequest;
import com.fintech.payments.adapter.web.dto.InboundCreditResponse;
import com.fintech.payments.adapter.web.dto.OutboundCallbackRequest;
import com.fintech.payments.adapter.web.dto.TransferResponse;
import com.fintech.payments.inbound.app.port.HandleInboundNotificationUseCase;
import com.fintech.payments.outbound.app.ProviderCallbackCommand;
import com.fintech.payments.outbound.app.port.HandleProviderCallbackUseCase;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Callbacks inbound adapter for provider webhooks. Outbound callbacks call
 * {@link HandleProviderCallbackUseCase}. Inbound notifications go to
 * {@link HandleInboundNotificationUseCase}, which lets the market adapter read them.
 */
@RestController
@Profile({"callbacks", "local"})
@RequestMapping("/callbacks")
public class ProviderCallbackController {
    private final HandleProviderCallbackUseCase outboundCallbacks;
    private final HandleInboundNotificationUseCase inboundNotifications;

    public ProviderCallbackController(
            HandleProviderCallbackUseCase outboundCallbacks,
            HandleInboundNotificationUseCase inboundNotifications
    ) {
        this.outboundCallbacks = outboundCallbacks;
        this.inboundNotifications = inboundNotifications;
    }

    @PostMapping("/outbound")
    public TransferResponse outbound(@Valid @RequestBody OutboundCallbackRequest request) {
        var transfer = outboundCallbacks.handle(WebMappings.valid(() -> new ProviderCallbackCommand(
                request.providerCode(),
                request.providerReference(),
                WebMappings.outcome(request)
        )));
        return WebMappings.transferResponse(transfer);
    }

    @PostMapping("/inbound")
    public InboundCreditResponse inbound(@Valid @RequestBody InboundCallbackRequest request) {
        return WebMappings.credit(inboundNotifications.handle(WebMappings.valid(() -> WebMappings.inbound(request))));
    }
}
