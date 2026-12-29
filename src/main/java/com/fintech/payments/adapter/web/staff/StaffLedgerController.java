package com.fintech.payments.adapter.web.staff;

import com.fintech.payments.adapter.web.dto.ExplainedDifferenceRequest;
import com.fintech.payments.adapter.web.dto.LedgerDifferenceResponse;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.shared.NotFoundException;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Payments that do not agree with the ledger. Explaining one closes it; it changes neither side. */
@RestController
@Profile({"staff", "local"})
@RequestMapping("/staff/ledger/differences")
public class StaffLedgerController {
    private static final int LONGEST_LIST = 100;

    private final LedgerDifferences differences;

    public StaffLedgerController(LedgerDifferences differences) {
        this.differences = differences;
    }

    @GetMapping
    public List<LedgerDifferenceResponse> open() {
        return differences.open(LONGEST_LIST).stream().map(LedgerDifferenceResponse::from).toList();
    }

    @PostMapping("/{paymentId}/settle")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void settle(@PathVariable UUID paymentId, @Valid @RequestBody ExplainedDifferenceRequest request) {
        if (!differences.settle(paymentId, request.what(), request.actor(), request.note())) {
            throw new NotFoundException("no open difference for " + paymentId);
        }
    }
}
