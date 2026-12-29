package com.fintech.payments.outbound.app.port;

import com.fintech.payments.outbound.app.ResolveAttemptCommand;
import com.fintech.payments.outbound.app.TransferAttention;
import com.fintech.payments.outbound.app.TransferDecision;

import java.util.List;

/**
 * Driving port: transfers whose provider does not settle them. The service does not check that
 * the person is who they say.
 */
public interface StaffTransfersUseCase {
    /** What waits for a person, longest first. */
    List<TransferAttention> attention(int limit);

    /** Records whether an attempt paid the beneficiary, and lets the transfer finish. */
    TransferDecision resolve(ResolveAttemptCommand command);
}
