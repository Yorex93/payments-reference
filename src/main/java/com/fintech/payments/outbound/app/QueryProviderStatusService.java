package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.app.port.QueryProviderStatusUseCase;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;

import java.util.UUID;

/** Plain-Java status-query use case. A still-unknown answer leaves the hold in place. */
public final class QueryProviderStatusService implements QueryProviderStatusUseCase {
    private final TransferFlow flow;

    public QueryProviderStatusService(TransferFlow flow) {
        this.flow = flow;
    }

    @Override
    public Transfer query(UUID transferId) {
        return flow.checkStatus(transferId, Commands.caller(new Principal.SystemJob("scheduler")));
    }
}
