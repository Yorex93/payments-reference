# Principles

Why this service is built the way it is, for somebody who takes its ideas or its code to another platform. [Architecture](architecture.md) says how it works, and [decisions](decisions.md) has the individual choices. This document explains the beliefs behind both.

Each principle has the same parts: what we believe, how the code does it, what happens without it, what it costs, and what to keep when you move it. Ids such as R4-1 are real defects of this project, described in [FINDINGS.md](../FINDINGS.md).

## In one page

| # | Principle | Where it lives |
|---|---|---|
| [1](#1-not-knowing-is-an-answer) | Not knowing is an answer | `ProviderOutcome`, `Transfer.recordOutcome` |
| [2](#2-write-it-down-before-you-do-it) | Write it down before you do it | `StartAttempt`, `StartReturn`, `ProviderMessageFilter` |
| [3](#3-decide-first-then-commit-once) | Decide first, then commit once | `Command`, `Commands`, `UnitOfWork` |
| [4](#4-never-call-outside-while-deciding) | Never call outside while deciding | `TransferFlow`, `Commands.requireNoneRunning` |
| [5](#5-everything-may-happen-twice) | Everything may happen twice | Unique keys, `LedgerKeys` |
| [6](#6-what-you-owe-is-stored-with-why-you-owe-it) | What you owe is stored with why you owe it | `OutboxIntent`, `OutboxRelay` |
| [7](#7-make-wrong-states-impossible) | Make wrong states impossible | Aggregate constructors, sealed types, ledger accounts |
| [8](#8-no-change-without-an-explanation) | No change without an explanation | `Change`, `Caller`, `CommandLog` |
| [9](#9-one-authority-for-balances-and-a-second-look) | One authority for balances, and a second look | `CoreBankingPort`, `LedgerPosting`, `LedgerCheck` |
| [10](#10-every-state-has-a-way-out) | Every state has a way out | `PaymentsScheduler`, staff queues |
| [11](#11-people-decide-what-machines-cannot-know) | People decide what machines cannot know | `ResolveAttempt`, `LedgerDifferences.settle` |
| [12](#12-one-slow-thing-must-not-stop-the-others) | One slow thing must not stop the others | `ProviderBulkhead`, `Deadline`, `OutboxRelay` |
| [13](#13-the-rules-know-no-technology-and-no-market) | The rules know no technology and no market | Ports, `ArchitectureBoundariesTest` |
| [14](#14-say-only-what-you-know) | Say only what you know | `ApiErrors`, metrics that become gaps |
| [15](#15-refuse-to-start-rather-than-run-wrong) | Refuse to start rather than run wrong | `PaymentsBuilder`, `SpannerMigrations` |
| [16](#16-a-rule-nobody-checks-is-a-wish) | A rule nobody checks is a wish | Tests of failures, boundaries, and documents |

If you keep only five, keep 1 to 5. Together they are what stops a payment from being made twice.

When two of them conflict, this order decides:

1. **Never pay twice, and never release money that may be gone.**
2. **Never lose track of a payment.**
3. Finish without a person.
4. Be fast.

That is why a payment sometimes stays "processing" for a day when a guess would have finished it in a second.

## 1 Not knowing is an answer

**We believe** the dangerous moment in payments is not failure but silence. A request that timed out may have been paid. Code with only "success" and "failure" must put silence into one of them, and either is wrong.

**In the code,** a provider can answer in exactly four ways:

```java
public sealed interface ProviderOutcome {
    record Succeeded(String providerRef) implements ProviderOutcome { … }
    record Accepted(String providerRef) implements ProviderOutcome { … }
    record Failed(boolean moneyMoved, String reason) implements ProviderOutcome { … }
    record Unknown(String reason) implements ProviderOutcome { … }
}
```

`Failed` must also say whether money moved. Only `Failed(moneyMoved = false)` lets another provider be tried or the money be released. A timeout, an exception, or an answer nobody can read becomes `Unknown`. What follows from each answer is decided in one place, `Transfer.recordOutcome`.

**Without it,** a timeout is treated as a failure, the next provider pays, and then the first one turns out to have paid too.

**It costs** patience. Customers see "processing" for longer, and somebody has to settle what never clears up.

**Keep** the four answers for every outside system that moves money. **Check each real adapter for this:** a reference the provider does not know is `Unknown`, never `Failed`, because the request may still be on its way. No code can check that for you.

## 2 Write it down before you do it

**We believe** that after a crash you know only what you stored. So store the intention first, then act.

**In the code:**

| Before | This is stored |
|---|---|
| Calling a provider | An attempt in `SENDING`, by `StartAttempt` |
| Sending a return | The return as `REQUESTED`, by `StartReturn` |
| Reading a provider's message | The message, word for word, by `ProviderMessageFilter` |

Only the worker whose `StartAttempt` succeeded may send:

```java
if (!transfer.readyToSend() || transfer.attempts().size() != params.attemptsSeen()) {
    return Optional.empty();
}
var sending = uow.save(transfer.beginAttempt(params.route(), clock.instant()));
```

After a crash, recovery finds `SENDING` and asks the provider. It never sends again. If instead nothing was stored, nothing was sent, and it is safe to continue.

The reverse matters as well: **a worker that wakes up late must not act on an old note.** By then somebody else may have dealt with it, so an attempt older than 88 seconds (by default) is not sent.

**Without it,** a crash between the call and the save leaves no trace of a payment that was made.

**It costs** one more commit before each call.

**Keep** the order: store, call, store the answer. It is easy to lose when someone "simplifies" two saves into one.

## 3 Decide first, then commit once

**We believe** consistency is easiest to reason about when each change is one small, complete step. Between two steps the system may stop for ever and still be correct.

**In the code,** such a step is a *command*. It reads, decides, and registers what it wants to save. It does not write.

```java
public interface Command<P, R> {
    R run(Caller caller, P params, UnitOfWork uow);
}
```

`Commands` then stores everything in one short transaction:

```java
transactions.inTransaction(() -> {
    uow.flush(outbox, context);   // states, their events, outgoing messages
    log.record(context);          // this command happened
});
```

Three things follow from this shape:

- **Conflicts are normal, not errors.** Every aggregate has a version. If somebody else changed it, the command decides again from the new state. It does not repeat its old decision.
- **A lost attempt leaves nothing behind.** Each attempt gets a new `UnitOfWork`.
- **An unclear commit can be settled.** If the database does not answer, `command_log` says whether the command is in it.

**Why not one big transaction around the whole payment?** It would stay open while a provider takes 30 seconds, hold locks, and still not include the provider. No transaction covers somebody else's system. We therefore accept states in between, name them, and make each one safe to stop in.

**Why not simply annotate a method as transactional?** Nothing would then stop an outside call from slipping inside, a retry would have to be added by hand, and what gets saved would be spread over the method.

**It costs** more classes, one for each step, and discipline: a command must be safe to run twice, because it will be.

**Keep** `Command`, `Commands`, and `UnitOfWork` together. They know nothing about payments, so on Java and Spanner they can be taken as they are, with their tests.

## 4 Never call outside while deciding

**We believe** anything that can be retried must have no effect outside the database. This makes principle 3 safe.

**In the code,** *flows* call the outside, and *commands* decide. `TransferFlow` reads almost like the story of a payment: screen, hold, `run(reserveFunds)`, `run(startAttempt)`, submit, `run(recordOutcome)`.

It is also enforced. While a command runs, the wrappers around outside systems refuse:

```java
public ProviderOutcome submit(ProviderSubmit request) {
    Commands.requireNoneRunning("a provider");
    …
}
```

Ledger reads and looking up a return are allowed, because they move nothing.

**Without it,** two customers' payments touch the same row, one command is retried, and the provider is paid again by the retry.

**It costs** a second layer. A reader has to know that "what happens next" is in the flow and "what is allowed" is in the command.

**Keep** the guard, and **add it to every new kind of outside call.** It was missing for terminals and returns until somebody asked where it was enforced (X-3).

## 5 Everything may happen twice

**We believe** "exactly once" does not exist between two systems. Clients repeat, providers call back twice, and workers die after doing the work but before noting it. So we deliver at least once and make the second time harmless.

**In the code,** every way in and out has a key that recognises a repeat:

| Where | Key | A repeat gets |
|---|---|---|
| Client pays | Caller and idempotency key | The same transfer |
| Money arrives | Provider and its reference | The same credit |
| Ledger posting | For example `hold:{id}` | The first posting |
| Payout of a return | Credit and attempt number | The same transfer |
| Customer view | A higher `source_version` | Nothing, if it is not newer |

- **Keys say what they are for.** `hold:{id}` is made from the payment, not drawn at random at the time of the call. After a crash, anyone can work out the same key and ask whether it happened.
- **Something that can rightly happen twice has a version in its key.** A loss can be booked, reversed, and booked again.
- **The same key with different content is refused** (409). Returning the first payment would make the caller believe the second was made.

**Without it,** every retry anywhere is a possible double payment. That makes people afraid to retry, and then payments get lost instead.

**It costs** thought about what "the same" means at every edge.

**Keep** unique indexes in the database behind these keys. A check in code alone loses the race between two instances.

## 6 What you owe is stored with why you owe it

**We believe** "save, then send a message" loses the message when the process dies between the two.

**In the code,** a command registers its outgoing messages together with the state:

```java
var accepted = uow.save(credit.accept(params.actor(), now));
uow.enqueue(new OutboxIntent.Settle(accepted.id(), accepted.amount(), …, LedgerKeys.settle(accepted.id())));
```

Both are in the same transaction, so either both exist or neither does. `OutboxRelay` delivers later, repeats until it works, and never drops money. A message that always fails goes to a list for staff.

`OutboxIntent` is a sealed type and `IntentDelivery` handles every case, so a new kind of message does not compile until somebody says how to deliver it.

**What goes directly instead:** a hold and the money for a return. There the flow needs the answer before it may continue. Both have keys, so a crash is still safe.

**It costs** delay. A payment is complete a moment before the ledger shows it. That is acceptable only because the money was already on hold, and because the age of the oldest message is the first thing to alert on.

**Keep** order within one payment, independence between payments, and separate room for money and for everything else (X-2).

## 7 Make wrong states impossible

**We believe** a rule in a constructor beats a rule in a comment, and a rule in the database beats one in code.

**In the code,** the strongest place that can hold a rule does:

| Rule | Held by |
|---|---|
| At most one provider may be paying | The constructor of `Transfer` |
| A transfer is not finished while a provider may still pay it | The constructor of `Transfer` |
| A credit is `RETURNED` exactly when its return is complete | The constructor of `IncomingCredit` |
| Every answer and every message is handled | Sealed types with `switch`; the compiler complains |
| One transfer for each quote | A unique index |
| Money is captured or released, never both | The ledger: the hold account cannot go below zero |

```java
if (open == 1 && settled(state)) {
    throw new IllegalStateException("a transfer is not " + state + " while a provider may still pay it");
}
```

The last row of the table is the one to remember. **Each payment gets ledger accounts of its own,** so the ledger prevents a double use even if our code has a bug. Exceptions must stay narrow: when loss accounts were allowed to go negative for everything, somebody could pay out of one (R1-1).

Amounts are whole numbers in the smallest unit, with their currency. There is no floating point, and adding two currencies fails.

**It costs** strictness when data is old or damaged: a row that breaks a rule cannot be loaded. Jobs must therefore step over one bad row and carry on with the rest (R3-7, R4-2).

**Keep** immutable aggregates whose constructor checks everything, also when loading from the database.

## 8 No change without an explanation

**We believe** a payment system must be able to answer, years later: what happened, in what order, who asked, and what did they know?

**In the code,** history cannot be forgotten, because a repository accepts only a state together with its events:

```java
public record Change<T>(T state, List<DomainEvent> events) { … }
```

`Change.requireComplete` also checks that there is an event for every version. A gap in the history cannot be saved.

| Question | Answered by |
|---|---|
| What happened, in what order? | `domain_events`, one row for each version, never deleted |
| Who asked? | `Principal`: client, provider, merchant, staff, or system job |
| What belonged to the same request? | The correlation id, on events, messages, logs, and stored callbacks |
| What caused this? | The causation id: the command that led to this one |
| Why this provider? | The routing decision, kept in the event that starts an attempt |
| What exactly did the provider say? | `provider_messages`, word for word, for 90 days |
| Why did staff decide this? | Their name and reason or evidence, kept with the decision |

`Caller` is a parameter of every command, not something looked up from a thread. It cannot be forgotten, and background work has to say who it is too: the scheduler and the relay have names of their own.

**This is not event sourcing.** The current state is stored and is what the code reads. Events explain it, and other systems can follow them. We wanted the history without having to rebuild every payment from it.

**What the audit trail does not show,** so that nobody relies on it:

- **Who somebody really was.** There is no authentication, so the principal is only what the request claimed.
- **Requests that changed nothing,** such as a decision that came too late. A command that saves nothing leaves no row.
- **Who looked at something.** Reading is not recorded.

**It costs** storage that only grows, and care with event formats: they are read for ever, so `stored-json-format.txt` pins them in a test.

**Keep** `Change`, `Caller`, and the rule that they are the only way to save. **Add** real identities on the first day.

## 9 One authority for balances, and a second look

**We believe** two systems that both compute a balance will disagree one day. And we believe our own code has bugs.

**In the code:**

- **Only the ledger knows balances.** This service knows what should happen to a payment and never computes a balance itself.
- **Each movement is defined once,** in `LedgerPosting`. The adapter books it, staff see it when they must book by hand, and the comparison checks against it. When these were three descriptions, a wrong guess charged a customer twice and nothing noticed (X-1).
- **`LedgerCheck` compares finished payments with the ledger every 15 minutes,** although every posting is delivered until it succeeds. A difference means a bug or a change by hand.
- **It reports and does not correct,** apart from releasing a leftover hold of a rejected transfer. A program that repairs what it does not understand makes the second mistake.

**It costs** extra reads, and a queue somebody has to look at.

**Keep** the comparison even when it has found nothing for months. That is when it is easy to break unnoticed, so its own silence raises an alert.

## 10 Every state has a way out

**We believe** "that should not happen" is where money gets stuck. For each state somebody must be able to say what moves it on if everything goes wrong.

**In the code,** there are four ways, and every unfinished state has at least one:

1. An answer arrives, by callback or because we asked.
2. Recovery continues a step that was interrupted. It looks only at the stored state, never at what a dead worker had in memory.
3. A deadline passes.
4. A person decides. The payment appears in a list, with a reason, and an alert counts it.

`docs/operations.md` has the table of all states and their ways out.

**Retries are limited or slow down, and end with a person.** A return is tried five times. Status questions come less and less often. A transfer without an answer reaches staff after a day.

**Without it,** payments stay "processing" until a customer complains. It also happens in subtle ways: a slow provider had only 89 of 600 payments ever asked about, always the same ones (R6-1).

**Keep** this habit: whenever you add a state, add its line to that table first.

## 11 People decide what machines cannot know

**We believe** automatic is right when the facts are clear. When they contradict each other, a program that guesses is worse than one that asks.

**In the code:**

- **A provider that contradicts itself about settled money moves nothing.** The attempt becomes `DISPUTED`, and staff find out which answer is true.
- **Money that screening stopped is never released by a timer.**
- **A decision covers only what the person had read.** They send back the version, the reason, or the text they saw. If it has changed since, nothing happens and they look again.

```java
/** {@code expectedVersion} is what the merchant was looking at when they decided. */
public record Params(UUID creditId, long expectedVersion, String actor) { }
```

This last point took us four attempts (R3-1, R5-2, R6-2, R7-3). Each time something new could happen while a person was thinking, and their old answer was applied to it.

**It costs** staff time, and a screen or tool for them, which this service does not include.

**Keep** "what did they see?" as a required field of every decision by a person.

## 12 One slow thing must not stop the others

**We believe** slow is more dangerous than down. Something that is down fails at once. Something slow takes your threads, connections, and queues with it.

**In the code:**

- **Every outside call has a time limit** that covers the whole call, not just the first byte (R7-6).
- **Every provider has a fixed number of slots,** and asking about payments has slots of its own.
- **Whoever shares workers leaves room for the others.** Money and other messages each keep a quarter of the deliveries free.
- **What waits for different things runs separately.** Recovery is one job for each state.
- **A list of work must not grow with history.** Queues read only open payments, through indexes that finished ones are not in.

**Without it:** this was our most common serious defect. A terminal that never answered could stop all postings (R7-1). Staff queues timed out once there were 20,000 finished payments (R4-1). A backlog could no longer be read just when it mattered (R3-3, R5-1).

**It costs** settings that must fit your traffic. Too few slots, and payments fail although the provider is fine.

**Keep** the question "what else waits behind this?" for every shared thread, slot, partition, and query. **Test with a big backlog and with something that hangs,** because small tests never show this.

## 13 The rules know no technology and no market

**We believe** the rules about money outlive the framework, the database, and the list of countries.

**In the code,** `outbound.domain` and `inbound.domain` are plain Java. Everything outside is behind an interface. Markets differ in their adapters, addresses, routes, and way of returning money. No `if (market == NG)` appears in the rules.

Money we send and money we receive are separate models that do not know each other. They look alike, but one is protected by a hold and the other by recognising a repeated notification. One shared model would mix those rules.

**It costs** mapping code between the layers, and more small types.

**Keep** the direction of the dependencies. What is behind the interfaces is meant to be replaced: another ledger, other providers, other markets.

## 14 Say only what you know

**We believe** a wrong answer does more harm than no answer, because people act on it.

**In the code:**

- **4xx means nothing was done. 5xx means it may be under way, so send the same request again.** Only refusals made on purpose become 4xx. A client that wrongly hears "failed" pays again with a new key (R7-2).
- **A count that fails becomes a gap,** not the last known number.
- **Silence has an alert.** `NobodyIsCounting` fires when the counts themselves are missing.
- **The customer's list never says "unknown".** It says "processing". It says the same for incoming money that screening stopped, because the truth could warn somebody.
- **Error messages of others are not logged,** only their kind and place. They may quote account numbers.

**It costs** some comfort: "send it again to learn the outcome" is less friendly than a clear yes or no.

**Keep** the meaning of 4xx and 5xx exactly, and explain it to every client. Their safety depends on it.

## 15 Refuse to start rather than run wrong

**We believe** a mistake in a setting should be found during a deployment, by the person doing it, and not by a customer.

**In the code,** the service does not start when:

- recovery could begin while a provider call may still be running
- the database lacks a migration, or one was changed after it was applied
- scripted demo parts stand beside a real database, unless that was asked for
- a market has no way to return money, or a setting names a provider that does not exist
- the container was given no role

**It costs** a failed deployment now and then. That is the intention.

**Keep** this for every combination of settings that is each valid alone but wrong together.

## 16 A rule nobody checks is a wish

**We believe** people forget, so whatever matters must fail a build.

**In the code:**

| Rule | Checked by |
|---|---|
| Modules keep their boundaries | `ArchitectureBoundariesTest` |
| The books balance whatever happens | `RandomPaymentsTest`: random histories with crashes and lying providers |
| The in-memory ledger behaves like the real one | One contract test, run against both |
| Tests would notice a bug | `pitest` plants bugs; 80% must be found |
| Documents name real settings and metrics | `DocumentedNamesTest` |
| Alerts fire when they should | `ops/alerts.test.yml` |
| Stored formats stay readable | `stored-json-format.txt` |

**Three habits** came out of this project's mistakes:

- **See the test fail before you fix.** One important test passed even without the guard it was meant to check (R1-6).
- **After a fix, look for the same mistake elsewhere.** Many of our findings end with "was incomplete".
- **Change stored things by adding.** Migrations only add, and a new kind of event takes two releases: first code that reads it, then code that writes it.

**It costs** build time, and tests that are harder to write than the happy path.

**Keep** the tests together with the code you take. They are the exact version of this document.

## One payment, seen through the principles

| Step | Principle |
|---|---|
| The client confirms with a key | A repeat finds the same transfer (5) |
| `CreateTransfer` stores it with its event and who asked | One commit (3), with an explanation (8) |
| The flow screens it and places the hold | Between commands (4), with the key `hold:{id}` (5) |
| `StartAttempt` stores `SENDING` | Before the call (2), and only one can be open (7) |
| The provider is called | In its own slots, with a time limit (12) |
| No answer comes | `UNKNOWN`; the money stays held (1), and the client is told it is in progress (14) |
| The scheduler asks again | A way out (10) |
| "Paid" arrives, by callback and by query at once | One wins, the other changes nothing (3, 5) |
| `RecordOutcome` stores `COMPLETED` and the capture it owes | Together (6) |
| The relay books it; the comparison agrees | One authority, and a second look (9) |

## Taking this to a new platform

### What to take, adapt, and decide again

| Take it | Adapt it | Decide it again |
|---|---|---|
| The sixteen principles | States and flows, to your products | All times and limits: 24 hours, 15 minutes, five attempts |
| `Command`, `Commands`, `UnitOfWork`, `Change`, `Caller` | Tables, starting from one new first migration | Who bears a loss, and its account |
| `OutboxRelay`, `Deadline`, `ProviderBulkhead` | Events and their formats | What to do with blocked money |
| The Spanner transaction code and the migration runner | Provider contract and routing rules | How long to keep data |
| Their tests | `RandomPaymentsTest`, for your flows | Which ledger |

The third column holds business choices, not technical ones. Nobody has confirmed the ones made here; [DECISIONS.md](../DECISIONS.md) lists them.

### An order that works

1. Money, identities, and `Change`: what may happen, and how it is explained.
2. Commands, versions, and the command log.
3. Ledger postings with keys, and one account for each payment.
4. The outbox.
5. One flow with a scripted provider that can be slow, silent, and wrong.
6. Recovery and status questions, tested by crashing between every two steps.
7. Staff queues and the comparison with the ledger.
8. Real providers, one at a time.

**Authentication and callback signatures belong in step 1.** They are missing here, and the audit trail is only as good as the identities in it.

### Questions for every new feature

1. What if this happens twice?
2. What if we crash right after it?
3. What if the other side never answers? What if it answers late, or changes its mind?
4. What moves this on if nobody does anything?
5. What else waits behind it when it is slow?
6. What if there are a million of them?
7. How will we explain it in a year?
8. Which test fails if somebody removes this rule?

### What not to copy

- **The demo providers and their routes.** They are scripts.
- **The confidence.** This has run only on an emulator and a laptop. Real Cloud Spanner and real providers will teach you things that are not written here.
