package com.fintech.payments.inbound.app.port;

import com.fintech.payments.inbound.domain.IncomingCredit;

import java.util.UUID;

/** Continues a credit whose worker stopped between two steps. */
public interface RecoverIncomingCreditUseCase {
    IncomingCredit recover(UUID creditId);
}
