package com.fintech.payments.runtime;

import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.ports.ScreeningPort;
import com.fintech.payments.ports.VirtualAccountDirectoryPort;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Screening and the account directory with a deadline, whatever is behind them. Every payment
 * passes both, so one that hangs would hold every request and every recovery worker.
 */
public record BoundedLookups(ScreeningPort screening, VirtualAccountDirectoryPort directory, Duration limit, OutsideCalls calls)
        implements ScreeningPort, VirtualAccountDirectoryPort {

    @Override
    public ScreeningAdvice screenOutbound(UUID transferId, Money amount, Market market) {
        return within("screening", "screen", () -> screening.screenOutbound(transferId, amount, market));
    }

    @Override
    public ScreeningAdvice screenInbound(UUID creditId, Money amount, Market market) {
        return within("screening", "screen", () -> screening.screenInbound(creditId, amount, market));
    }

    @Override
    public Optional<ResolvedAccount> resolve(Market market, String accountRef) {
        return within("directory", "resolve", () -> directory.resolve(market, accountRef));
    }

    @Override
    public Optional<ResolvedAccount> resolve(Destination recipient) {
        return within("directory", "resolve", () -> directory.resolve(recipient));
    }

    private <T> T within(String system, String operation, Supplier<T> lookup) {
        Commands.requireNoneRunning(system);
        return calls.watch(system, operation, () -> Deadline.within(limit, system, lookup));
    }
}
