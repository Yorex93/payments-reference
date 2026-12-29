package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.InternalCreditNotice;
import com.fintech.payments.ports.InternalCreditPort;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.shared.Caller;

/**
 * Breaks the construction cycle: outbound is built first and given this port, then
 * inbound is built, then {@link #setDelegate} points here at inbound. Without the
 * indirection the two services would each need the other in their constructor, and
 * outbound would depend on the inbound type.
 */
public final class DelegatingInternalCreditPort implements InternalCreditPort {
    private InternalCreditPort delegate;

    public void setDelegate(InternalCreditPort delegate) {
        this.delegate = delegate;
    }

    @Override
    public void record(InternalCreditNotice notice, Caller caller) {
        wired().record(notice, caller);
    }

    @Override
    public void payoutChanged(OutboxIntent.ReturnPayoutChanged change, Caller caller) {
        wired().payoutChanged(change, caller);
    }

    private InternalCreditPort wired() {
        if (delegate == null) {
            throw new IllegalStateException("internal credit port is not wired");
        }
        return delegate;
    }
}
