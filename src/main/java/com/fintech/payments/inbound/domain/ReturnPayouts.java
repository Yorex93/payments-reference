package com.fintech.payments.inbound.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Every transfer that tried to pay a return, oldest first. All of them are remembered, because a
 * provider can say long afterwards that it did pay one of them, or that it did not.
 */
public record ReturnPayouts(List<Payout> all) {
    public static final ReturnPayouts NONE = new ReturnPayouts(List.of());

    public enum State {
        /** It may still pay. Only the latest payout can be open. */
        OPEN,
        FAILED,
        PAID
    }

    public record Payout(UUID transferId, State state) {
        public Payout {
            if (transferId == null || state == null) {
                throw new IllegalArgumentException("a payout needs its transfer and a state");
            }
        }
    }

    public ReturnPayouts {
        all = List.copyOf(all);
    }

    /** The return now rests on this payout, or on none, so any other that was open is over. */
    ReturnPayouts resting(UUID transferId, State state) {
        var closed = new ReturnPayouts(all.stream()
                .map(payout -> payout.state() == State.OPEN ? new Payout(payout.transferId(), State.FAILED) : payout).toList());
        return transferId == null ? closed : closed.with(transferId, state);
    }

    ReturnPayouts with(UUID transferId, State state) {
        var next = new Payout(transferId, state);
        if (all.stream().noneMatch(payout -> payout.transferId().equals(transferId))) {
            var more = new ArrayList<>(all);
            more.add(next);
            return new ReturnPayouts(more);
        }
        return new ReturnPayouts(all.stream().map(payout -> payout.transferId().equals(transferId) ? next : payout).toList());
    }

    public List<UUID> in(State state) {
        return all.stream().filter(payout -> payout.state() == state).map(Payout::transferId).toList();
    }

    public boolean paid(UUID transferId) {
        return in(State.PAID).contains(transferId);
    }

    /** Payments beside the one that counted as the return. */
    public List<UUID> paidBesides(UUID returnTransferId) {
        return in(State.PAID).stream().filter(paid -> !paid.equals(returnTransferId)).toList();
    }
}
