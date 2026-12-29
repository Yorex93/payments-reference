package com.fintech.payments.ports;

/**
 * Delivers what is waiting in the outbox. A flow calls it after each commit: the demo and
 * the tests deliver there and then, so they observe the effect, while a deployment with
 * workers passes {@link #BACKGROUND} and lets them deliver. Nothing may depend on delivery
 * having happened when this returns.
 */
public interface OutboxDrainer {
    OutboxDrainer BACKGROUND = () -> 0;

    /** @return how many messages were delivered */
    int drain();
}
