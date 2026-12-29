/**
 * Payments modular monolith: one codebase, four African market fixtures ({@code NG}, {@code KE},
 * {@code EG}, {@code ZA}), and four process roles.
 *
 * <p>Bounded contexts live in sibling packages and talk through ports, not through each other's
 * aggregates. {@code outbound} moves customer money out. {@code inbound} accepts money in.
 * {@code routing} picks a provider. {@code adapters} speak to schemes. {@code ports} is the
 * anti-corruption layer for the ledger, screening, terminals, and the read model. {@code roles}
 * is the composition root and the four entrypoints. {@code shared} is the kernel.
 * {@code projection} is the customer-visible feed. {@code runtime} holds the Java 25
 * concurrency helpers.
 *
 * <p>Dependency rules, locked by ArchUnit: {@code shared} depends on nobody else here;
 * {@code outbound} and {@code inbound} do not depend on each other or on market adapter
 * implementations; {@code routing} does not depend on adapters or on either payments context;
 * {@code projection} does not depend on either payments context, adapters, or roles.
 * A Nigeria return is the one place an inbound decision starts an outbound transfer, and that
 * call sits in the Nigeria adapter, not inside {@code IncomingCredit}.
 */
package com.fintech.payments;
