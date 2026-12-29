package com.fintech.payments.adapter.web.api;

import com.fintech.payments.adapter.web.WebMappings;
import com.fintech.payments.adapter.web.dto.ConfirmTransferRequest;
import com.fintech.payments.adapter.web.dto.PrepareTransferRequest;
import com.fintech.payments.adapter.web.dto.PrepareTransferResponse;
import com.fintech.payments.adapter.web.dto.TransferResponse;
import com.fintech.payments.outbound.app.port.InitiateTransferUseCase;
import com.fintech.payments.outbound.app.port.PrepareTransferUseCase;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * API inbound adapter for transfer prepare and confirm. It calls use-case ports only.
 */
@RestController
@Profile({"api", "local"})
@RequestMapping("/api/transfers")
public class TransferController {
    private final PrepareTransferUseCase prepareTransfer;
    private final InitiateTransferUseCase initiateTransfer;

    public TransferController(PrepareTransferUseCase prepareTransfer, InitiateTransferUseCase initiateTransfer) {
        this.prepareTransfer = prepareTransfer;
        this.initiateTransfer = initiateTransfer;
    }

    @PostMapping("/prepare")
    public PrepareTransferResponse prepare(@Valid @RequestBody PrepareTransferRequest request) {
        return WebMappings.prepareResponse(prepareTransfer.prepare(WebMappings.valid(() -> WebMappings.prepareCommand(request))));
    }

    @PostMapping("/confirm")
    public TransferResponse confirm(@Valid @RequestBody ConfirmTransferRequest request) {
        return WebMappings.transferResponse(initiateTransfer.initiate(WebMappings.valid(() -> WebMappings.confirmCommand(request))));
    }
}
