package com.fintech.payments.inbound.app.port;

import com.fintech.payments.inbound.app.CreditAttention;
import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.app.ResolveReturnCommand;
import com.fintech.payments.inbound.app.StaffDecisionCommand;

import java.util.List;

/**
 * Driving port: what only staff may decide. Every decision names a person, and a lost race
 * returns {@code Unchanged}. The service does not check that the person is who they say.
 */
public interface StaffCreditsUseCase {
    /** What waits for a person, longest first. */
    List<CreditAttention> attention(int limit);

    /** Lets a credit that screening stopped continue to its owner. */
    DecisionResult release(StaffDecisionCommand command);

    /** Sends a credit that screening stopped, or that is for an unknown account, back to the payer. */
    DecisionResult giveBack(StaffDecisionCommand command);

    /** Sends a failed return once more. */
    DecisionResult retryReturn(StaffDecisionCommand command);

    /** Gives up a return that failed because the customer has spent the money. */
    DecisionResult cancelReturn(StaffDecisionCommand command);

    /** Records what became of an interrupted return in a market that cannot tell the service itself. */
    DecisionResult resolveReturn(ResolveReturnCommand command);
}
