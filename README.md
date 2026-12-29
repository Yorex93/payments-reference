# Multi-market payments experiments

A small, runnable Java 25 modular monolith for inbound and outbound payments across four African markets. The domain core is plain Java. Markets differ in adapters, address types, and return strategies. `Transfer` and `IncomingCredit` stay the same everywhere.

Sample institution ids, account numbers, amounts, acceptance windows, and health thresholds in this repository are demo fixtures. They are not real bank or scheme codes and they are not regulatory limits.

**Nothing checks who is calling.** The API, the provider callbacks, and the staff paths are all open, and callbacks carry no signature check. Do not put any role on a network you do not trust until that exists.

Further reading: [architecture](docs/architecture.md) for how it all works, with diagrams, [principles](docs/principles.md) for the ideas behind it and how to take them elsewhere, [operations](docs/operations.md) for deploying and for what to do when an alert fires, [decisions](docs/decisions.md) for why things are the way they are, and [the schema](schema/spanner/README.md).

## Markets

| Market | Region | Outbound shown here | Inbound shown here | Return |
|---|---|---|---|---|
| `NG` | West Africa | Sync and async instant account transfer, with failover and status query | POS terminal virtual account, merchant accept or reject | New outbound `Transfer` with `profile = RETURN` |
| `KE` | East Africa | Async mobile-money payout (`Accepted`, then callback) | C2B confirmation and STK push | New outbound `Transfer` with `profile = RETURN` |
| `EG` | North Africa | Instant push (`SUCCEEDED` or `UNKNOWN`) and ACH batch (`ACCEPTED`, then settlement callback) | Instant push and ACH batch file items | `EgyptianSchemeReturnStrategy` (`DEMO-EG-SCHEME-RETURN`) |
| `ZA` | Southern Africa | Instant proxy / RTC and batch EFT | Instant proxy and batch EFT | `SouthAfricanSchemeReturnStrategy` (`DEMO-ZA-SCHEME-RETURN`) |

Address types live on the sealed `Destination` type:

- Nigeria: `NigerianBankAccount`
- Kenya: `KenyanMpesaWallet`, `KenyanPaybill`, `KenyanTill`
- Egypt: `EgyptianIban`, `EgyptianIpa` (a sample payment address such as `demo.user@instapay.example`)
- South Africa: `SouthAfricanShapId`, `SouthAfricanBankAccount` (account number plus branch code)

Over HTTP the second part of an address, a paybill's account reference or a branch code, is `identifierDetail`.

## Context map

```mermaid
flowchart LR
  subgraph Payments["One codebase, one role per deployment"]
    SK["Shared kernel"]
    OUT["Outbound<br/>PaymentIntent, Transfer, Attempt"]
    IN["Inbound<br/>IncomingCredit, CreditReturn, InternalCredit"]
    RT["Routing and health"]
    ACL["Provider adapters"]
    RM["Read model"]
    CP["Customer payments"]
  end
  CBA["Core banking port"]
  POS["POS terminal port"]
  ACCT["Virtual-account directory"]
  SCREEN["Screening port"]

  OUT --> RT
  RT --> ACL
  IN --> ACL
  IN -. "NG and KE returns create a Transfer with profile RETURN" .-> OUT
  OUT --> CBA
  IN --> CBA
  IN --> POS
  IN --> ACCT
  OUT --> SCREEN
  IN --> SCREEN
  OUT --> RM
  IN --> RM
  OUT --> CP
  IN --> CP
  SK -.-> OUT
  SK -.-> IN
  SK -.-> RT
  SK -.-> ACL
```

Money moves only through idempotent core-banking keys: `hold:{id}`, `post:{id}`, `release:{id}`, `credit:{id}`, `escrow:{id}`, `settle:{id}`, `return:{id}`, `refund:{id}`, and four corrections that carry the version they were decided with, because a provider can change its answer more than once: `return-sent:{id}:{version}`, `return-sent-reversed:…`, `write-off:…`, and `write-off-reversed:…`. A return is funded into its own `return:{id}` account before anything is paid out, and a hold the ledger refuses rejects the transfer. A provider answer is one of `Succeeded`, `Accepted`, `Failed(moneyMoved, reason)`, or `Unknown`. Failover to the next provider happens only for `Failed` with `moneyMoved = false`. `Unknown`, and `Failed` when money may already have moved, keep the hold and do not start another attempt.

### Book transfers

A transfer with the profile `INTERNAL` pays another account of ours. The directory decides who that is: an unknown account, or the same number at another institution, is refused as `RECIPIENT_NOT_OURS`, and one whose owner must accept each payment as `RECIPIENT_MUST_ACCEPT`.

### Payments that need a person

A transfer waits for staff when its provider gives no clear answer for 24 hours, accepts it but does not confirm within 5 days, or contradicts itself after the money was dealt with: "paid" after "failed", or "failed" after "paid". A contradiction is recorded as `DISPUTED` and moves no money until staff say which answer is true. Paid after all, it is booked as a loss of ours; not paid after all, the customer gets the money back. A loss that turns out to be none is reversed. `GET /staff/transfers/attention` lists them, and `POST /staff/transfers/{id}/attempts/{attemptId}/resolve` records what the provider's statement shows, with the evidence. It takes the `reason` from the list: if the provider has contradicted itself since, nothing is changed.

Anything that waits for no person and no provider, but has not moved for 30 minutes, is listed as `STUCK`: screening, the directory, or the ledger is away. It continues by itself. After 24 hours no transfer is sent any more, to a first provider or to another: without a hold it is refused, with one the money is released. A return is then tried again with a new transfer. A credit that could not be screened goes to staff.

A credit waits in these cases:

- **Nobody has the account:** the money goes to escrow at once. It is credited by itself if the account appears, or staff give it back.
- **Screening stops a credit** (`IN_REVIEW` or `BLOCKED`): the money goes to escrow and stays there until staff release it or give it back. The customer sees "processing" either way.
- **A return fails without moving money:** it is sent again after 15 minutes, 1, 4, and 18 hours, each time as a new payout. After five attempts it waits for staff, with the money in the return account. If the customer had already spent the money, it waits for staff at once: they can retry it, or give it up with `/cancel-return`, and the customer keeps the credit.
- **A payout of a return changes its answer:** every payout is remembered, so an older one that was paid after all counts as the return and nothing more is sent. A payout in dispute never hides a newer one that is still on its way. If two were paid, one is our loss. If the one that counted came back, another that was paid takes its place, or the return is open again.
- **A return cannot be sent at all:** staff record that the payer was paid another way, with `/resolve-return`.
- **A return may or may not have been paid:** it is never sent again by itself. In Egypt and South Africa, where the service cannot find out, staff look it up and record the answer.

Staff use the `staff` role: `GET /staff/credits/attention`, and `POST /staff/credits/{id}/release`, `/give-back`, `/retry-return`, `/cancel-return`, and `/resolve-return`. Each decision needs a name and is stored with the event.

A callback the service cannot use (4xx) will not be sent again and may be about money. `GET /staff/messages/refused` lists those, and `POST /staff/messages/{id}/handled` records what was done.

`GET /staff/ledger/differences` lists payments that do not agree with the ledger. One disappears when the two agree again, or when staff explain it with `POST /staff/ledger/differences/{id}/settle`. They send back `what` as they read it, and get a 409 if something else is wrong by now.

`GET /staff/postings/failing` lists postings that failed eight times or more. For each posting, `ledgerRequest` is what the ledger is asked to book, word for word. If one can never succeed, book exactly that by hand and then set it aside with `POST /staff/postings/{id}/set-aside`, so that what waits behind it goes on. The steps are in `docs/operations.md`.

During an incident, `POST /staff/providers/{code}/stop` takes a provider out of routing on every instance within seconds, and `/start` puts it back.

## Package layout

```text
com.fintech.payments
├── shared          Money, Market, Destination, ProviderOutcome, idempotency, events
├── ports           Core banking, accounts, POS, screening, outbox, read model
│   └── memory      In-memory doubles used by the demo and the tests
├── routing         RoutingPolicy, RoutingEngine, sliding-window health, kill switch
├── outbound        PaymentIntent, Transfer, Attempt, transfer flow and commands
├── inbound         IncomingCredit, CreditReturn, InternalCredit, credit flow and commands
├── projection      customer_payments, keyset feed, shards, drift repair
├── runtime         Virtual threads, provider bulkhead, detached calls, ScopedValue
├── adapter         Web controllers, Spanner stores, Formance ledger
├── bootstrap       Spring wiring, settings, schedules, metrics
├── providers
│   ├── spi         Outbound, inbound, and return ports
│   ├── ng ke eg za Market adapters
│   └── support     Returns paid as transfers, scripted providers, message mapping
└── roles           What each role can do, and the wiring of the core
```

The `api` role prepares, confirms, and takes a merchant's accept or reject. Returns are a staff decision. `callbacks` stores each provider message as it arrived and applies it. `workers` relays the outbox. `scheduler` runs status queries, recovery, acceptance timeouts, drift repair, and the comparison with the ledger. ArchUnit tests keep `outbound` and `inbound` off each other's packages and off market adapter implementations. `shared` has no outward dependencies. `routing` does not depend on market adapters. `projection` reads snapshots, not aggregates.

Primary keys are `UUID.randomUUID()` values, suitable as non-monotonic identifiers.

## Spanner schema

`schema/spanner/migrations` holds the GoogleSQL schema behind `adapter/spanner`, one numbered file per change. The `migrate` role applies what is missing, and every other role refuses to start until it has. The demo does not start Spanner.

- Primary keys are UUIDv4 strings. Sequential, ULID, and timestamp-prefixed keys hotspot a split.
- `transfer_attempts` is `INTERLEAVE IN PARENT transfers ON DELETE CASCADE`.
- Heterogeneous payloads (`destination_details`, `policy_version_body`) are `JSON`. State-machine and queried fields stay typed.
- `idx_customer_payments_feed` is a covering index (`STORING (...)`). The comments in the DDL explain the write-amplification trade-off.
- `ROW DELETION POLICY (OLDER_THAN(expires_at, INTERVAL 0 DAY))` removes a row once `expires_at` passes. Nothing sets it for payments yet, because there is no archive to move the row to first. Quotes are removed 90 days after they expire.
- `domain_events_stream` and `payments_change_stream` use `value_capture_type = 'NEW_ROW'` and `retention_period = '7d'`.

See `schema/spanner/README.md`.

## Customer payment projection

`customer_payments` is the customer-visible feed. An outbound `Transfer`, an `IncomingCredit`, and a `CreditReturn` each project one leg. An internal book transfer projects two legs, `DEBIT` and `CREDIT`, keyed by `(payment_id, leg)`.

Upserts apply only when `incoming_version > existing.source_version`. Status mapping is explicit: `SUBMITTED` and `UNKNOWN` both become `PROCESSING`. `UNKNOWN` is never stored on a customer row.

The feed uses keyset pagination. The opaque cursor is URL-safe base64 of `(created_at, payment_id, source, leg)`. A page asks for `pageSize + 1` rows and sets `hasMore` from that lookahead. There is no `OFFSET`.

An account named in `payments.hot-accounts` writes `shard_id` 0..15. The reader fans in sixteen shard queries and merges them in Java.

Drift repair compares source aggregates against `customer_payments` and rewrites missing or version-lagging rows through the same projector the outbox uses.

## Java 25 concurrency and provider resilience

Prepare checks the request, whether the address can exist, and its route, stores a quote, and never calls a provider. Screening happens at confirm.

Each provider has a `Semaphore` bulkhead with bounded permits and an acquire timeout. One slow scheme cannot occupy another scheme's permits. A rejected acquire never reached the provider, so it is `Failed(moneyMoved = false)`. A call that takes longer than 30 seconds is `Unknown`, never a failure. Status queries have slots of their own, a quarter as many again, so a backlog of questions cannot block new payments.

A pending or unknown payment is asked about after 5 seconds, then less and less often as it ages, up to every 30 minutes. Scheduled jobs stream what is due from the store, and each has its own thread and runs at most 32 at once. Status queries are the exception: each provider gets as many workers as it has slots for them, so a slow one delays no other and is still asked about every payment. Recovery is one job for each state, so that payments whose dependency hangs hold up no others.

Confirm can take a wait budget. The HTTP endpoint does not use one and waits for the provider, 30 seconds at most. `SENDING` is persisted first, then the provider call runs on a detached virtual thread. If the user budget expires, the API returns the in-flight transfer (`SUBMITTED`, customer status `PROCESSING`) and does not cancel the provider socket. A late provider response races a webhook or a status query on the aggregate `version`; the loser sees a closed attempt and does not capture or release again.

A provider that keeps timing out is skipped for a minute, then tried again. Declines do not count against it, because a few wrong account numbers would otherwise close the route for everyone.

Correlation ids travel in a `ScopedValue`, not a `ThreadLocal`, so a virtual thread does not pin a carrier map.

## Ports and adapters

Application use cases are inbound ports: `PrepareTransferUseCase`, `InitiateTransferUseCase`, `HandleProviderCallbackUseCase`, `ReceiveIncomingCreditUseCase`, `AcceptIncomingCreditUseCase`, `RejectIncomingCreditUseCase`, `ExpireIncomingCreditUseCase`, `QueryCustomerPaymentsUseCase`, and the other driving ports beside them. Each port has a plain-Java implementation. Domain aggregates and those implementations have no Spring, Jackson, or persistence annotations.

Every `Transfer` transition returns a `Change`: the next state plus the event that explains it. The repository accepts only a `Change` and stores the state and its events in one transaction. Outbound writes are small commands. A command receives the `Caller` (a typed `Principal` plus correlation and causation ids), reads, decides, and registers changes with `uow.save(change)`; `Commands` then commits them in one transaction and, on a version conflict, decides again from current state. `DomainRegistry` maps each model to its repository. `TransferFlow` orders the commands and makes every screening, ledger, and provider call between them, so a retry never repeats a payment. The scheduler continues transfers whose worker stopped between two steps. Each stored event names its command, principal, correlation id, and causation id. Inbound works the same way through `IncomingCreditFlow`. `CommandInterceptor` wraps every attempt for cross-cutting concerns; logging and Micrometer observations are built that way. `CommandLog` keeps one row per committed command, which also settles commits whose answer was lost.

Spring Boot sits at the edges. `PaymentsApplication` and the `@Configuration` classes in `bootstrap` are the composition root. Web DTOs and domain aggregates are distinct models. A durable store maps between its own columns and the aggregate, and rehydrates through `reconstitute(...)`. Domain events go to `EventLog` in the same transaction as the state. `TransactionRunner` marks tiny write scopes; provider and ledger calls stay outside those scopes.

## Real infrastructure

Each part is switched on by its own property. Without them everything runs in memory.

| Property | Effect |
|---|---|
| `payments.spanner.database` | Stores everything in Spanner. Value: `projects/{p}/instances/{i}/databases/{d}` |
| `payments.spanner.emulator-host` | Uses an emulator, for example `localhost:9010` |
| `payments.formance.url` | Posts to a [Formance Ledger](https://github.com/formancehq/ledger) v2 |
| `payments.formance.ledger`, `payments.formance.timeout` | Ledger name (`payments`) and call timeout (`5s`) |
| `payments.spanner.timeout` | How long one database call may take (`10s`). For a query, how long each piece of the answer may take: a long scan is not cut off |
| `payments.demo.adapters` | Must be `true` to run any demo part beside a real database. Otherwise the start is refused, and the message names the parts |

`adapter/spanner` implements the stores. State, events, outbox rows, and the command log commit in one transaction, and the tests build their databases with the same migrations. With Spanner on, delivery is left to the `workers` role.

`adapter/formance` implements `CoreBankingPort`. Money set aside for a payment sits in its own account (`transfers:{id}:hold`, `credits:{id}:escrow`, `returns:{id}`), which the ledger never lets go negative, so a hold is captured or released and never both.

### Bringing real providers

Provide these as Spring beans. As soon as there is one `OutboundProviderPort`, none of the scripted providers, routes, or return schemes is used.

| Bean | How many |
|---|---|
| `OutboundProviderPort`, `InboundProviderPort` | One per provider |
| `RoutingPolicy` | One per market |
| `ReturnStrategy` | One for Egypt and one for South Africa. Nigeria and Kenya return money with a new payout |
| `ScreeningPort`, `VirtualAccountDirectoryPort`, `PosTerminalPort` | One each |

What an outbound provider adapter must keep to, because the code relies on it and cannot check it:

- `Failed(moneyMoved = false)` only when the provider is sure that it did not and will not pay. It frees the hold or lets another provider pay.
- **A reference the provider does not know is `Unknown`, not `Failed`.** The request may still be on its way.
- Anything unclear, such as a timeout or a response that cannot be read, is `Unknown`.
- The provider gets our `providerReference` and refuses a second payment with the same one, if it can.
- `Accepted` is not paid. It stays pending until a callback or a status query says more.

`./gradlew integrationTest` runs both in containers, including whole payments across several instances and crashes. It needs Docker and is skipped without it.

## Settings and monitoring

| Property | Default | Meaning |
|---|---|---|
| `payments.provider.at-once` | `32` | Calls at once to one provider, per instance |
| `payments.provider.limits.{provider-code}` | | The same for one provider. An unknown code stops the start |
| `payments.provider.wait-for-slot` | `2s` | After this the payment tries another provider or fails |
| `payments.provider.timeout` | `30s` | After this the outcome of a call counts as unknown |
| `payments.relay.at-once` | `64` | Outbox deliveries at once, per instance |
| `payments.ledger-check-at-once` | `32` | Payments compared with the ledger at once. Each takes about two reads. Raise it if `payments.jobs.behind` grows |
| `payments.lookup-timeout` | `5s` | How long screening, the account directory, or a terminal may take to answer |
| `payments.stuck-after` | `30m` | How long a step that waits for no person and no provider may take, retries included |
| `payments.hot-accounts` | | Customer accounts so busy that their feed is spread over 16 shards. Adding one is safe. **Do not remove one**: the feed of an account that is not listed reads one shard, so what was written to the others would be missing from it |
| `payments.recover-after` | `2m` | Untouched for this long, a payment is continued by recovery. The start is refused unless it exceeds the provider timeout plus the wait for a slot |
| `payments.returns.retry-after` | `15m,1h,4h,18h` | The wait after each failed return. Then staff take over |
| `payments.review-within` | `24h` | How long a credit may wait for a person, or a transfer for any answer, before it counts as overdue |
| `payments.give-up-sending-after` | `24h` | An older payment is not sent any more, to a first provider or to another. Its money goes back to the customer |
| `payments.confirm-within` | `5d` | How long a provider that accepted a payment may take to confirm it |
| `payments.quote-valid-for`, `payments.acceptance-window` | `15m` | How long a quote and a POS decision stay open |

A provider needs about payments per second times its response time in seconds, divided by the number of instances: 300 a second at 0.3 s is 90 calls at once.

| Metric | Watch for |
|---|---|
| `payments.outbox.oldest` | Growing: money is not reaching the ledger. The most important alert |
| `payments.outbox.others.oldest` | Above 30 minutes: what customers see is out of date. No balance is wrong |
| `payments.credits.overdue` | Above 0: a credit waits for a person. Tag `reason`: `no_account`, `in_review`, `blocked`, `return_failed`, `return_unclear`, `stuck`. Every scheduler counts all of them, so take the maximum and not the sum |
| `payments.transfers.overdue` | Above 0: a transfer waits for a person. Tag `reason`: `no_answer`, `money_left`, `not_confirmed`, `paid_after_failure`, `failed_after_paid`, `stuck`. `paid_after_failure` and `failed_after_paid` may mean money was lost |
| `payments.ledger.mismatches` | Above 0: a payment does not agree with the ledger in amount, account, or losses booked, and nobody has explained it |
| `payments.jobs.behind` | Above 2 hours: the ledger comparison or the drift repair does not finish. Tag `job` |
| `payments.callbacks.refused` | Above 0: a provider message waits for a person |
| `payments.outside` | Time and outcome of each call, by `system` (a provider code, `ledger`, `screening`, `directory`, `terminals`) |
| `payments.outbox.messages` | Growing: the relay needs more deliveries at once, or more instances |
| `payments.provider.refused` | Any growth: payments fail for lack of provider slots |
| `payments.command` | Conflicts, failures, and time per command |

Alert rules are in `ops/alerts.yml`, with tests beside them. There is no alert for `payments.outbox.messages` and `payments.command`: what is too much depends on your traffic. Every role serves the metrics at `/actuator/prometheus`, with `/actuator/health/liveness` and `/actuator/health/readiness` for probes. Every request has an `X-Correlation-Id`, the caller's or a new one, which is also on the log lines, the domain events, and the stored provider messages.

## Outbox relay

`OutboxRelay` delivers outbox rows at least once. Rows are spread over 128 partitions, half of them for money, and an instance leases a partition before reading it and renews the lease while it works, so adding instances adds throughput. A slow delivery holds up its own partition and no other. If the whole ledger is slow, postings wait for each other, but they leave a quarter of the deliveries to terminals and read models, and the other way round. Terminals have a time limit and at most a quarter of the deliveries. They are not asked after the deadline, which is logged. A failed delivery holds up its own payment and no other. So does a message this release cannot read: it is logged by id and kept. Different payments are delivered in parallel, one payment in order, and money apart from read models. A failed message is retried with a growing delay and never dropped; only its own stream waits. The demo delivers inside the request so effects are visible at once; `deliverInBackground()` leaves delivery to the workers.

## Load test

`./gradlew loadTest` starts payments at a fixed rate and prints a report. Each step then checks the money: nothing sent twice, a sample of completed payments captured, and with Formance the balances add up.

| `-Pscenario=` | What it measures |
|---|---|
| `service` (default) | The service, on a database and ledger that have a delay but no limit of their own |
| `service-formance` | The same with a real Formance in Docker |
| `http` | The whole service behind its web server, with a health check asked ten times a second |
| `ledger` | Formance alone, with money spread over many accounts and all in one |
| `outage` | A provider confirms nothing for a while, then recovers: how long until all is settled, and what new payments notice |
| `everything` | Formance and the Spanner emulator. A money check, not a speed: the emulator runs one write at a time |

Options: `-Prates=100,400`, `-Pseconds`, `-Ppermits` (calls to one provider at once), `-Prelay` (deliveries at once), `-Paccounts`, `-PproviderMs`, `-PledgerMs`, `-PdbReadMs`, `-PdbCommitMs`.

Measured on an Apple M4 laptop with Java 25.0.5, one instance, 10-second steps, provider 300 ms, database 3 ms per read and 10 ms per commit, ledger 20 ms:

| Limit | Payments per second |
|---|---|
| Provider slots at the default 32 | about 104, then callers wait 2 s and the rest fail. Below it, 95% finish within 420 ms |
| Relay at the default 64 deliveries | about 720, then captures queue up behind completed payments |
| Relay at 1,024 deliveries, 2,000 permits | kept up with 2,900, the most tried, 95% within 416 ms |
| Formance in Docker, 500 accounts | about 420 holds with captures |
| Formance in Docker, paying out of one account | about 90 to 370, unsteady |
| Formance in Docker, receiving into 500 accounts or into one | about 600 either way |

After an outage that left 1,000 payments unconfirmed, with 50 new ones a second, all were settled 42 s after the provider came back, or 24 s with 128 slots. New payments were not slower.

Over HTTP (`http`), with the client in the same process, 95% finished within 380 ms at 90 payments a second, and within 374 ms at 600 with 1,024 slots and 512 deliveries. At 150 a second with the default 32 slots, callers waited up to 2.4 s and 131 of 1,200 failed, but the health check never took more than 3 ms: a request has a virtual thread of its own, so waiting ones do not use up the server.

These find limits in the service. They do not predict production: Cloud Spanner has not been measured, and Formance shared the laptop with the test.

## Role profiles

| Profile | What starts |
|---|---|
| `local` (default) | API controllers, callback controllers, workers relay, scheduler |
| `api` | Transfer, merchant decision, and customer-feed HTTP endpoints |
| `staff` | Decisions about credits, returns, and transfers that wait for a person, and stopping a provider |
| `callbacks` | Provider webhook HTTP endpoints |
| `workers` | Outbox relay |
| `scheduler` | Status queries, recovery, return retries, acceptance timeouts, drift repair, the comparison with the ledger, the counts of what waits for staff |
| `migrate` | Applies the missing migrations and exits |

```bash
./gradlew test
./gradlew run
./gradlew bootRun --args='--spring.profiles.active=api'
```

## Build

Java 25.0.3 or later is required: earlier ones fire timers seconds late under load, and the service logs an error when it starts on one. The Gradle wrapper is committed. Spring Boot 4.2.1 is the Boot line used here because it supports Java 25.

`./gradlew test` runs the JUnit 5 scenarios, the ArchUnit boundary tests, and the Spring MockMvc / profile tests. `./gradlew run` starts the local profile. Set `payments.demo.run=true` to print the demonstration after boot, which `bootRun` does by default.

The compiler runs Error Prone and treats every warning as an error. Dependency versions are locked: after changing one, run `./gradlew dependencies --write-locks`. `RandomPaymentsTest` plays 500 random histories with crashes, a failing ledger, and providers that are vague or report the opposite of what they did, and then checks that every payment really made is in the books once. A failure names its seed. `-Phistories=8000` plays 40,000.

`./gradlew pitest` plants bugs in the payment logic and reports which ones no test noticed (`build/reports/pitest`).

| Workflow | When | What |
|---|---|---|
| `build` | Every pull request and `main` | Tests, container tests, image in every role, alert rules, vulnerabilities |
| `nightly` | Every night | 40,000 histories, planted bugs |
| `release` | A tag `v1.2.3` | All tests, the previous release on the new schema, the image with its contents list and signed origin |

`scripts/require-checks.sh owner/name` makes the checks required on `main`. It needs admin rights and a GitHub plan with rulesets.
