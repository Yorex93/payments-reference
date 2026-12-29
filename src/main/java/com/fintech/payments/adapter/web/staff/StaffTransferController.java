package com.fintech.payments.adapter.web.staff;

import com.fintech.payments.adapter.web.WebMappings;
import com.fintech.payments.adapter.web.dto.ResolveAttemptRequest;
import com.fintech.payments.adapter.web.dto.TransferAttentionResponse;
import com.fintech.payments.adapter.web.dto.TransferDecisionResponse;
import com.fintech.payments.outbound.app.ResolveAttemptCommand;
import com.fintech.payments.outbound.app.port.StaffTransfersUseCase;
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
 * Staff decisions about transfers that their provider does not settle. As with
 * {@link StaffCreditController}, nothing here checks who is calling.
 */
@RestController
@Profile({"staff", "local"})
@RequestMapping("/staff/transfers")
public class StaffTransferController {
    private static final int LISTED = 200;

    private final StaffTransfersUseCase transfers;

    public StaffTransferController(StaffTransfersUseCase transfers) {
        this.transfers = transfers;
    }

    @GetMapping("/attention")
    public List<TransferAttentionResponse> attention() {
        return transfers.attention(LISTED).stream().map(WebMappings::attention).toList();
    }

    @PostMapping("/{transferId}/attempts/{attemptId}/resolve")
    public TransferDecisionResponse resolve(
            @PathVariable UUID transferId, @PathVariable UUID attemptId, @Valid @RequestBody ResolveAttemptRequest request
    ) {
        return WebMappings.decision(transfers.resolve(WebMappings.valid(() -> new ResolveAttemptCommand(
                transferId, attemptId, WebMappings.reason(request.reason()), request.actor(), request.paid(), request.evidence()))));
    }
}
