/**
 * Provider adapters: the only place a market is allowed to look different.
 *
 * <p>{@code spi} is the port the two payments contexts depend on. {@code ng}, {@code ke},
 * {@code eg}, and {@code za} are the implementations, and each market package is forbidden
 * from importing the others. {@code support} holds the scripted doubles the demo and the
 * tests use to drive {@code ProviderOutcome}s without a network.
 *
 * <p>Address shapes live on the sealed {@code Destination} type. Return mechanics live on
 * {@code ReturnStrategy}. Core aggregates stay free of scheme conditionals because anything
 * that would have been {@code if (market == NG)} is a class in one of these packages instead.
 */
package com.fintech.payments.providers;
