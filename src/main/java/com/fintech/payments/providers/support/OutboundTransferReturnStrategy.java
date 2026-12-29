package com.fintech.payments.providers.support;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.app.port.InitiateTransferUseCase;
import com.fintech.payments.outbound.app.port.PrepareTransferUseCase;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.providers.spi.ReturnInstruction;
import com.fintech.payments.providers.spi.ReturnResult;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Return for markets without a scheme message for it, Nigeria and Kenya: pay the original payer by confirming a new outbound transfer with
 * {@link com.fintech.payments.shared.TransferProfile#RETURN}.
 *
 * <p>This class is allowed to call the outbound service. The inbound aggregate is not,
 * which is why the dependency points from the adapter at both contexts instead of from
 * inbound at outbound. The idempotency key names the credit and the
 * attempt, so repeating one attempt cannot create a second payout. The transfer's outcome is
 * mapped back to a {@code ProviderOutcome}; {@code UNKNOWN} stays unknown and does not
 * complete the credit return.
 */
public final class OutboundTransferReturnStrategy implements ReturnStrategy {
    public static final String MECHANISM = "OUTBOUND_TRANSFER";
    /** The caller id of every payout this service makes on its own account. */
    private static final String CALLER = "payments-returns";
    private final Market market;
    private final PrepareTransferUseCase prepareTransfer;
    private final InitiateTransferUseCase initiateTransfer;
    private final Function<UUID, Transfer> transfers;

    public OutboundTransferReturnStrategy(
            Market market,
            PrepareTransferUseCase prepareTransfer,
            InitiateTransferUseCase initiateTransfer,
            Function<UUID, Transfer> transfers
    ) {
        this.market = market;
        this.transfers = transfers;
        this.prepareTransfer = prepareTransfer;
        this.initiateTransfer = initiateTransfer;
    }

    @Override
    public Market market() {
        return market;
    }

    /** The payout's idempotency key comes from the credit. */
    @Override
    public boolean repeatable() {
        return true;
    }

    @Override
    public ReturnResult execute(ReturnInstruction instruction) {
        if (instruction.market() != market) {
            throw new IllegalArgumentException("this return is configured for " + market);
        }
        var intent = prepareTransfer.prepare(new PrepareCommand(
                instruction.market(),
                CALLER,
                instruction.amount(),
                instruction.payerDestination(),
                "API",
                instruction.stamp()
        ));
        var transfer = initiateTransfer.initiate(new ConfirmCommand(
                intent.id(),
                CALLER,
                payoutKey(instruction),
                TransferProfile.RETURN,
                instruction.sourceAccountRef(),
                instruction.market()
        ));
        return resultOf(transfer);
    }

    @Override
    public Optional<ReturnResult> progress(UUID returnTransferId) {
        return Optional.ofNullable(returnTransferId).map(transfers).map(OutboundTransferReturnStrategy::resultOf);
    }

    /** A new attempt needs its own key: the old one would only find the transfer that failed. */
    private static IdempotencyKey payoutKey(ReturnInstruction instruction) {
        var first = "return-transfer:" + instruction.creditId();
        return new IdempotencyKey(instruction.attempt() == 1 ? first : first + ":" + instruction.attempt());
    }

    private static ReturnResult resultOf(Transfer transfer) {
        if (transfer.state() == TransferState.FUNDS_RELEASED
                && transfer.attempts().stream().anyMatch(attempt -> attempt.state() == AttemptState.DISPUTED || attempt.state() == AttemptState.SUCCEEDED)) {
            // Staff are finding out, or have found that it was paid and the credit is about to hear of it.
            return new ReturnResult(MECHANISM, transfer.id(), null, new ProviderOutcome.Unknown("return payout disputed"));
        }
        return new ReturnResult(MECHANISM, transfer.id(), null,
                outcomeOf(transfer.state(), transfer.failureReason(), transfer.providerReference()));
    }

    private static ProviderOutcome outcomeOf(TransferState state, String failureReason, String providerReference) {
        return switch (state) {
            case COMPLETED -> new ProviderOutcome.Succeeded(providerReference);
            case PENDING -> new ProviderOutcome.Accepted(providerReference);
            case UNKNOWN -> new ProviderOutcome.Unknown("return transfer outcome unknown");
            // FAILED still holds the money. Another attempt needs it back in the return account first.
            case FUNDS_RELEASED, REJECTED -> new ProviderOutcome.Failed(false, failureReason == null ? "DEMO_RETURN_FAILED" : failureReason);
            default -> new ProviderOutcome.Unknown("return transfer still " + state);
        };
    }
}
