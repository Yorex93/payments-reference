package com.fintech.payments;

import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.memory.InMemoryCoreBanking;

class InMemoryLedgerContractTest extends LedgerContract {
    private final InMemoryCoreBanking ledger = new InMemoryCoreBanking();

    @Override
    CoreBankingPort ledger() {
        return ledger;
    }

    @Override
    void fund(String account) {
        ledger.allowDebits(account);
    }

    @Override
    void empty(String account) {
        ledger.refuseDebits(account, "INSUFFICIENT_FUNDS");
    }
}
