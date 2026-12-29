package com.fintech.payments.ports;

import java.util.UUID;

/** Where money is before or after a posting. Each ledger has its own name for it: {@link CoreBankingPort#nameOf}. */
public sealed interface LedgerAccount {
    /** The world outside, behind a scheme or a provider. */
    record Outside() implements LedgerAccount {
    }

    record Hold(UUID transferId) implements LedgerAccount {
    }

    record Escrow(UUID creditId) implements LedgerAccount {
    }

    /** A customer, a merchant, or one of {@link LedgerAccounts}. */
    record Named(String accountRef) implements LedgerAccount {
    }
}
