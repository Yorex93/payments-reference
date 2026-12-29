# Architecture

How this service moves money, and what keeps it correct when something fails. First written against commit `07ff3b2`. Where this text and the code differ, the code is right.

Other documents go deeper: [principles](principles.md) explains the ideas behind the design, [decisions](decisions.md) says why things are as they are, [operations](operations.md) says how to deploy and what to do when an alert fires, [the schema notes](../schema/spanner/README.md) explain the tables, and [DECISIONS.md](../DECISIONS.md) lists business assumptions nobody has confirmed. The [README](../README.md) has every setting and metric.

**Contents:** [1 Scope](#1-scope) · [2 The design in brief](#2-the-design-in-brief) · [3 System context](#3-system-context) · [4 Runtime and deployment](#4-runtime-and-deployment) · [5 Modules](#5-modules) · [6 Domain model](#6-domain-model) · [7 Outbound flows](#7-outbound-flows) · [8 Inbound flows](#8-inbound-flows) · [9 Returns](#9-returns) · [10 The ledger](#10-the-ledger) · [11 Data model](#11-data-model) · [12 Consistency](#12-consistency) · [13 Cross-cutting concerns](#13-cross-cutting-concerns) · [14 Performance](#14-performance) · [15 Failure modes](#15-failure-modes) · [16 Testing](#16-testing) · [17 Extending it](#17-extending-it) · [18 Known limits](#18-known-limits)

## 1 Scope

The service sends and receives payments in four markets: Nigeria (`NG`), Kenya (`KE`), Egypt (`EG`), and South Africa (`ZA`). It decides, routes, records, and recovers. The ledger holds the balances, and the providers move the money between institutions.

**It is not ready for real money.** These parts do not exist or have not been tried:

- **Nothing checks who is calling.** Requests name their own caller or staff member, and callbacks carry no signature check.
- **All providers, routes, screening, the account directory, and the terminals are scripted demo parts.**
- **Cloud Spanner has never been used,** only its emulator. Formance has run only in a local container.

## 2 The design in brief

Six ideas explain most of the code.

1. **Decide first, then commit once.** A *command* reads and decides with no transaction open, then stores state, events, and outgoing messages in one short transaction.
2. **Outside calls happen between commands, never inside one.** A command can therefore be repeated after a conflict without paying twice. While a command runs, `Commands.requireNoneRunning` refuses ledger postings, sends and questions to providers, returns, screening, the directory, and terminals. Ledger reads and looking up what became of a return are allowed, because they move no money. The check is in the wrappers around these systems, so a new kind of outside call needs it too.
3. **"We may have sent it" is stored before sending.** An attempt is saved as `SENDING` before the provider is called. While an attempt is open, no other can start.
4. **Not knowing is a state, not a failure.** A timeout becomes `UNKNOWN`. The money stays held until the provider or a person says what happened.
5. **Every ledger posting has a fixed key.** A repeated posting changes nothing, so messages can be delivered more than once.
6. **Every state has a way out:** a callback, a status query, a timer, or a staff decision.

## 3 System context

```mermaid
flowchart TB
  caller["Client application"]
  merchant["Merchant app or terminal"]
  staff["Staff tools"]
  subgraph svc["Payments service"]
    core["Outbound, inbound,<br/>routing, projection"]
  end
  prov["Payment providers<br/>(scripted)"]
  ledger[("Ledger<br/>Formance v2")]
  db[("Spanner")]
  screen["Screening<br/>(scripted)"]
  dir["Account directory<br/>(scripted)"]
  pos["Terminal service<br/>(scripted)"]
  prom["Prometheus"]

  caller -->|"prepare, confirm, payment feed"| core
  merchant -->|"accept, reject"| core
  staff -->|"resolve, release, give back, stop provider"| core
  core -->|"submit, status query"| prov
  prov -->|"callbacks, incoming payments"| core
  core -->|"holds and postings"| ledger
  core -->|"state, events, outbox"| db
  core -->|"may this payment go on?"| screen
  core -->|"whose account is this?"| dir
  core -->|"ask merchant to accept"| pos
  prom -->|"scrape metrics"| core
```

| System | Port in the code | Without configuration |
|---|---|---|
| Provider, outgoing | `OutboundProviderPort` | Scripted providers |
| Provider, incoming | `InboundProviderPort` | Demo message mapping |
| Ledger | `CoreBankingPort` | `InMemoryCoreBanking`, or Formance if `payments.formance.url` is set |
| Database | Repositories, `OutboxPort`, `CommandLog`, and others, grouped in `PaymentStores` | In memory, or Spanner if `payments.spanner.database` is set |
| Screening | `ScreeningPort` | Scripted |
| Account directory | `VirtualAccountDirectoryPort` | In memory |
| Terminals | `PosTerminalPort` | In memory |

A real database beside demo parts stops the start, unless `payments.demo.adapters=true` allows it.

## 4 Runtime and deployment

One code base and one container image. `PAYMENTS_ROLE` decides what an instance does.

```mermaid
flowchart LR
  subgraph edge["Serve requests"]
    api["api"]
    callbacks["callbacks"]
    staffrole["staff"]
  end
  subgraph back["Work in the background"]
    workers["workers<br/>outbox relay"]
    scheduler["scheduler<br/>status checks, recovery,<br/>timeouts, comparisons"]
  end
  migrate["migrate<br/>runs once per release"]
  db[("Spanner")]
  ledger[("Formance")]
  prov["Providers"]

  api --> db
  callbacks --> db
  staffrole --> db
  workers --> db
  scheduler --> db
  migrate -->|"schema changes"| db
  api -->|"hold"| ledger
  workers -->|"all other postings"| ledger
  scheduler -->|"compare, recover"| ledger
  staffrole -->|"fund a return"| ledger
  api -->|"submit"| prov
  scheduler -->|"ask, submit"| prov
  callbacks -->|"next provider after a failure"| prov
  staffrole -->|"next provider, or a return"| prov
```

The arrows show the main paths. `callbacks` also reaches the ledger, for example to put a terminal payment in escrow.

| Role | Does | HTTP paths |
|---|---|---|
| `api` | Quotes, payments, merchant decisions, payment feed | `/api/**` |
| `callbacks` | Stores each provider message, then applies it | `/callbacks/outbound`, `/callbacks/inbound` |
| `staff` | Decisions that need a person | `/staff/**` |
| `workers` | Delivers the outbox | Health and metrics only |
| `scheduler` | Everything on a timer | Health and metrics only |
| `migrate` | Applies missing migrations and exits | None |
| `local` | All of them except `migrate`; the default for development | All |

- **Instances share nothing in memory.** Any role can run several times. Work that must not be shared is leased in the database: outbox partitions, two of the periodic jobs, and the migration lock.
- **Kept per instance:** provider health and provider slots. Total slots therefore grow with the number of instances.
- **The container refuses to start without a role,** because the default would put staff paths beside the public API.
- **With Spanner, delivery is left to `workers`.** In memory, messages are delivered inside the request so that a demo shows the result at once.

### HTTP interface

| Method and path | Purpose |
|---|---|
| `POST /api/transfers/prepare` | Make a quote. Moves no money and calls no provider |
| `POST /api/transfers/confirm` | Pay a quote, with an idempotency key |
| `POST /api/credits/{id}/accept`, `/reject` | Merchant's decision |
| `GET /api/customers/{account}/payments` | Payment feed, at most 100 per page |
| `POST /callbacks/outbound`, `/inbound` | Provider answers, and money that arrived |
| `GET /staff/transfers/attention`, `GET /staff/credits/attention` | What waits for a person |
| `POST /staff/transfers/{id}/attempts/{attemptId}/resolve` | Say whether an attempt was paid |
| `POST /staff/credits/{id}/release`, `/give-back`, `/retry-return`, `/cancel-return`, `/resolve-return` | Decide about a credit |
| `GET /staff/ledger/differences`, `POST …/{id}/settle` | Payments that differ from the ledger |
| `GET /staff/postings/failing`, `POST /staff/postings/{id}/set-aside` | Messages that cannot be delivered |
| `GET /staff/messages/refused`, `POST /staff/messages/{id}/handled` | Provider messages nobody could use |
| `GET /staff/providers/stopped`, `POST /staff/providers/{code}/stop`, `/start` | Take a provider out of routing |

## 5 Modules

A modular monolith with ports and adapters. Arrows mean "depends on". Almost every module also uses `shared`, and the outer ones use `ports`; those arrows are left out.

```mermaid
flowchart TB
  boot["bootstrap<br/>Spring wiring, settings, schedules"]
  web["adapter.web"]
  store["adapter.spanner<br/>adapter.formance"]
  roles["roles<br/>composition, scheduler jobs,<br/>delivery, ledger check"]
  mk["providers.ng, ke, eg, za"]
  sup["providers.support"]
  out["outbound<br/>domain, app, store"]
  inb["inbound<br/>domain, app, store"]
  route["routing"]
  proj["projection"]
  run["runtime<br/>commands, relay, limits"]
  spi["providers.spi"]
  ports["ports"]
  shared["shared"]

  boot --> roles
  boot --> web
  boot --> store
  web --> out
  web --> inb
  web --> proj
  store --> out
  store --> inb
  store --> proj
  store --> run
  store --> ports
  roles --> out
  roles --> inb
  roles --> proj
  roles --> run
  roles --> route
  roles --> mk
  roles -->|"PaymentStores.spanner"| store
  mk --> spi
  mk --> sup
  sup --> spi
  sup -->|"a return is a new transfer"| out
  out --> route
  out --> run
  out --> spi
  inb --> run
  inb --> spi
  out --> ports
  inb --> ports
  run --> ports
  run --> spi
  proj --> ports
  ports --> shared
```

| Module | Holds |
|---|---|
| `shared` | `Money`, `Market`, `Destination`, `ProviderOutcome`, `Principal`, `Change`, `DomainEvent` |
| `ports` | Interfaces to the outside, ledger postings and keys, outbox messages; in-memory versions in `ports.memory` |
| `routing` | Which provider to try, provider health, stopped providers |
| `outbound` | Money we send: `PaymentIntent`, `Transfer`, `Attempt`, `TransferFlow` |
| `inbound` | Money we receive: `IncomingCredit`, `CreditReturn`, `InternalCredit`, `IncomingCreditFlow`, `ReturnFlow` |
| `projection` | What customers see, and its repair |
| `runtime` | Running commands, delivering the outbox, time limits, provider slots |
| `providers` | Contracts for providers, and one package per market |
| `roles` | What each role can do, built without Spring |
| `bootstrap` | The only place where Spring puts things together |

`ArchitectureBoundariesTest` enforces the important boundaries, so breaking one fails the build:

- `shared` depends on no other module, and the domain knows no Spring, JSON library, or adapter.
- **`outbound` and `inbound` never depend on each other.** They meet through ports, outbox messages, and the return strategy.
- `routing` knows no market adapter, and `projection` knows no aggregate.
- `runtime` knows no aggregate, role, or market.
- The four markets do not depend on each other.
- Web controllers call use-case interfaces, never stores or services.

## 6 Domain model

```mermaid
classDiagram
  direction LR
  class PaymentIntent {
    +state
    +amount
    +destination
    +expiresAt
  }
  class Transfer {
    +version
    +state
    +profile
    +idempotencyKey
    +providerReference
    +nextStatusCheckAt
  }
  class Attempt {
    +sequence
    +providerCode
    +state
    +outcome
  }
  class IncomingCredit {
    +version
    +state
    +provider
    +providerRef
    +escrowRef
    +acceptanceDeadline
  }
  class CreditReturn {
    +state
    +attempts
    +retryAt
  }
  class ReturnPayouts {
    +payouts
  }
  class InternalCredit {
    +sourceTransferId
    +amount
  }
  PaymentIntent "1" --> "0..1" Transfer : confirmed as
  Transfer "1" *-- "0..*" Attempt : at most one open
  IncomingCredit "1" *-- "0..1" CreditReturn
  CreditReturn "1" *-- "1" ReturnPayouts
  ReturnPayouts ..> Transfer : NG and KE, by id
  Transfer "1" ..> "0..1" InternalCredit : book transfer, by id
```

Aggregates are immutable records. Each transition returns a `Change`: the next state and the event that explains it. A repository accepts only a `Change`, so no state can be stored without its event. The constructors refuse impossible combinations, for example two open attempts, or a finished transfer that a provider may still pay.

`TransferProfile` says why a transfer exists: `CUSTOMER` (payout), `INTERNAL` (between our own accounts, no provider), `RETURN` (gives a credit back), or `TREASURY` (reserved).

A provider can give only four answers:

| Answer | Meaning | Effect |
|---|---|---|
| `Succeeded` | Paid | The transfer completes and the hold is captured |
| `Accepted` | Taken, not yet paid | Wait for a callback, and ask from time to time |
| `Failed(moneyMoved = false)` | Certainly not paid | The next provider may be tried |
| `Failed(moneyMoved = true)` or `Unknown` | Perhaps paid | The hold stays, and nobody else is tried |

### Transfer states

```mermaid
stateDiagram-v2
  [*] --> VALIDATED : confirm
  VALIDATED --> FUNDS_RESERVED : hold placed
  VALIDATED --> REJECTED : refused before any money is held
  FUNDS_RESERVED --> SUBMITTED : attempt stored
  FUNDS_RESERVED --> COMPLETED : book transfer
  FUNDS_RESERVED --> FAILED : no route, or too old
  SUBMITTED --> COMPLETED : Succeeded
  SUBMITTED --> PENDING : Accepted
  SUBMITTED --> UNKNOWN : Unknown
  SUBMITTED --> SUBMITTED : Failed, next provider
  SUBMITTED --> FAILED : Failed, none left
  PENDING --> COMPLETED : Succeeded
  PENDING --> UNKNOWN : Unknown
  PENDING --> SUBMITTED : Failed, next provider
  PENDING --> FAILED : Failed, none left
  UNKNOWN --> COMPLETED : Succeeded
  UNKNOWN --> PENDING : Accepted
  UNKNOWN --> SUBMITTED : Failed, next provider
  UNKNOWN --> FAILED : Failed, none left
  FAILED --> FUNDS_RELEASED : ledger has released the hold
  COMPLETED --> FUNDS_RELEASED : staff confirm it was not paid
  REJECTED --> [*]
  FUNDS_RELEASED --> [*]
  COMPLETED --> [*]
```

`RECEIVED` also exists, but receiving and validating are saved together, so it is never stored on its own.

### Attempt states

```mermaid
stateDiagram-v2
  [*] --> SENDING : stored before the call
  SENDING --> SUCCEEDED
  SENDING --> ACCEPTED
  SENDING --> FAILED
  SENDING --> UNKNOWN
  ACCEPTED --> SUCCEEDED
  ACCEPTED --> FAILED
  ACCEPTED --> UNKNOWN
  UNKNOWN --> ACCEPTED
  UNKNOWN --> SUCCEEDED
  UNKNOWN --> FAILED
  FAILED --> SUCCEEDED : paid after all, money still held
  FAILED --> UNKNOWN : money may have left after all
  FAILED --> DISPUTED : may be paid after all, too late
  SUCCEEDED --> DISPUTED : failed after all
  DISPUTED --> SUCCEEDED : staff
  DISPUTED --> FAILED : staff
```

`SENDING`, `ACCEPTED`, and `UNKNOWN` are *open*: they block any other attempt.

### Incoming credit states

```mermaid
stateDiagram-v2
  [*] --> SCREENING : account known
  [*] --> RECEIVED : account unknown, money in escrow
  RECEIVED --> SCREENING : account found
  RECEIVED --> RETURN_PENDING : staff give back
  SCREENING --> CREDITED : allowed
  SCREENING --> AWAITING_ACCEPTANCE : allowed, merchant decides
  SCREENING --> IN_REVIEW : challenged, or a day without screening
  SCREENING --> BLOCKED : blocked
  IN_REVIEW --> CREDITED : staff release
  IN_REVIEW --> AWAITING_ACCEPTANCE : staff release, merchant decides
  IN_REVIEW --> RETURN_PENDING : staff give back
  BLOCKED --> CREDITED : staff release
  BLOCKED --> AWAITING_ACCEPTANCE : staff release, merchant decides
  BLOCKED --> RETURN_PENDING : staff give back
  AWAITING_ACCEPTANCE --> CREDITED : accept
  AWAITING_ACCEPTANCE --> RETURN_PENDING : reject or deadline
  CREDITED --> RETURN_PENDING : staff give back
  RETURN_PENDING --> RETURNED : payer has the money
  RETURN_PENDING --> CREDITED : staff cancel
  RETURNED --> RETURN_PENDING : payout did not arrive
  CREDITED --> [*]
  RETURNED --> [*]
```

### Return states

```mermaid
stateDiagram-v2
  [*] --> FUNDING : return decided
  FUNDING --> REQUESTED : money set aside, about to send
  FUNDING --> FAILED : customer has spent the money
  REQUESTED --> SUBMITTED : Accepted
  REQUESTED --> COMPLETED : Succeeded
  REQUESTED --> FAILED : Failed
  REQUESTED --> UNKNOWN : Unknown
  SUBMITTED --> COMPLETED
  SUBMITTED --> FAILED
  SUBMITTED --> UNKNOWN
  UNKNOWN --> SUBMITTED
  UNKNOWN --> COMPLETED
  UNKNOWN --> FAILED
  FAILED --> FUNDING : retry
  FAILED --> COMPLETED : paid after all
  FAILED --> CANCELLED : staff
  CANCELLED --> FUNDING : asked for again
  COMPLETED --> FAILED : payout did not arrive
  COMPLETED --> [*]
```

## 7 Outbound flows

`TransferFlow` orders the commands. In the diagrams, **commit** means one database transaction.

### Quote and pay, provider answers at once

```mermaid
sequenceDiagram
  autonumber
  participant C as Client
  participant A as api
  participant DB as Spanner
  participant S as Screening
  participant L as Ledger
  participant P as Provider
  participant W as workers

  C->>A: prepare
  A->>A: check address and route
  A->>DB: commit PREPARED
  A-->>C: quote, valid 15 minutes
  C->>A: confirm, with idempotency key
  A->>DB: commit VALIDATED, quote CONFIRMED
  A->>S: screen
  S-->>A: ALLOW
  A->>L: hold:{id}, customer to hold account
  L-->>A: held
  A->>DB: commit FUNDS_RESERVED
  A->>DB: commit SUBMITTED, attempt SENDING
  A->>P: submit
  P-->>A: Succeeded
  A->>DB: commit COMPLETED and outbox CaptureHold
  A-->>C: COMPLETED
  W->>DB: lease partition, read message
  W->>L: post:{id}, hold account to outside
  W->>DB: delete message
```

- **The capture comes after the answer to the client.** The money was already on hold, so the customer cannot spend it twice.
- **Repeating `confirm` with the same key returns the same transfer.** The same key with another payment gets a 409.
- **Before the hold**, a transfer is refused if screening stops it, no route exists, or the recipient of a book transfer is not ours. If the ledger refuses the hold, for example for lack of money, it is refused too.

### Provider answers later

```mermaid
sequenceDiagram
  autonumber
  participant A as api
  participant P as Provider
  participant CB as callbacks
  participant SCH as scheduler
  participant DB as Spanner

  A->>P: submit
  P-->>A: Accepted, or no answer within 30 s
  A->>DB: commit PENDING or UNKNOWN, next check in 5 s
  par whichever comes first
    P->>CB: callback
    CB->>DB: store the message word for word
    CB->>DB: commit outcome
  and
    SCH->>DB: what is due?
    SCH->>P: status query
    P-->>SCH: Succeeded
    SCH->>DB: commit outcome
  end
  Note over CB,SCH: Both read the version first. The loser finds the attempt closed and changes nothing.
```

The time between questions is half the age of the attempt, at least 5 seconds and at most 30 minutes. Without any answer staff see the transfer after 24 hours, and after 5 days if it was accepted but never confirmed.

### The next provider

```mermaid
flowchart TD
  ans["Answer for the open attempt"] --> q1{"Failed, and surely<br/>no money moved?"}
  q1 -->|"no"| keep["Keep the hold.<br/>Complete, wait, or ask again"]
  q1 -->|"yes"| q2{"Older than<br/>24 hours?"}
  q2 -->|"yes"| fail["FAILED, release the hold"]
  q2 -->|"no"| q3{"May this market try another,<br/>and is one eligible?"}
  q3 -->|"no"| fail
  q3 -->|"yes"| next["Store a new attempt,<br/>then call the next provider"]
```

A payment that found no free provider slot never left, so it also counts as "surely no money moved".

**Routing.** `RoutingEngine` first removes providers that:

- have been tried, or are stopped by staff
- do not reach the institution, or do not take the amount
- are below the liquidity floor, or are `DOWN`

Rules then apply at one level only: institution, else group, else default. The rest are ordered by priority, lowest cost, or health.

**Health** uses the last 20 answers of the past minute, and needs at least 10. Below 50% success a provider is `DOWN`. Only missing answers count against it, not declines: a few wrong account numbers must not close a route for everybody. Because samples expire after a minute, a provider that is down is tried again.

### Book transfers

A transfer with the profile `INTERNAL` has no provider. The directory names the recipient before any money is held. The hold is then captured straight into the recipient's account, and the outbox tells `inbound` to record an `InternalCredit` for their side.

### A provider that contradicts itself

```mermaid
flowchart TD
  a["A second answer contradicts the first"] --> b{"Is the money<br/>still held?"}
  b -->|"yes, first failed, now paid,<br/>and nobody else could have paid"| c["Believe it, and complete<br/>the payment"]
  b -->|"no, or another provider<br/>may have paid"| d["DISPUTED. No money moves,<br/>staff are alerted"]
  d --> e{"Staff: was it paid?"}
  e -->|"paid after we gave<br/>the money back"| f["Book our loss"]
  e -->|"not paid after we<br/>completed it"| g["Refund the customer"]
  e -->|"the first answer was right"| h["Close it, nothing to book"]
```

A provider can change its answer again. Each correction carries the version of its decision in its key, so it can be reversed and repeated.

### After a crash

The scheduler continues any payment that has not changed for 2 minutes. What it does depends only on the stored state.

| Stored state | What is certain | What recovery does |
|---|---|---|
| `VALIDATED` | The hold may exist | Look for `hold:{id}`. If missing, run the checks again and place it |
| `FUNDS_RESERVED` | Nothing was sent | Send, or complete a book transfer |
| `SUBMITTED`, attempt open | It may have been sent | **Ask the provider, never send again** |
| `SUBMITTED`, attempt closed | It failed | Try the next provider, or give up |
| `FAILED` | The release may be on its way | Mark `FUNDS_RELEASED` once the ledger has it |

A worker that was only asleep must not send late, because recovery may already have used another provider. So a worker gives up an attempt that is older than `recover-after` minus the longest provider call: 88 seconds by default.

## 8 Inbound flows

### Money arrives

```mermaid
sequenceDiagram
  autonumber
  participant P as Provider
  participant CB as callbacks
  participant D as Directory
  participant S as Screening
  participant DB as Spanner
  participant W as workers
  participant L as Ledger

  P->>CB: payment received
  CB->>DB: store the message word for word
  CB->>D: whose account?
  alt account known
    CB->>DB: commit SCREENING
    CB->>S: screen
    alt allowed
      CB->>DB: commit CREDITED and outbox PostCredit
      W->>L: credit:{id}, outside to customer
    else challenged or blocked
      CB->>DB: commit IN_REVIEW or BLOCKED and outbox Escrow
      W->>L: escrow:{id}, outside to escrow
    end
  else account unknown
    CB->>DB: commit RECEIVED and outbox Escrow
    W->>L: escrow:{id}, outside to escrow
  end
  CB-->>P: 200
```

- **A repeated notification finds the credit already stored.** Provider and provider reference are unique together. The same reference with another amount, account, or payer is refused with 409 and waits for staff.
- **Customers cannot tell that screening stopped a payment.** `IN_REVIEW` and `BLOCKED` both show as "processing", because saying more could warn somebody.
- **Escrowed money is never released by a timer** if screening stopped it.

### A payment at a terminal

```mermaid
sequenceDiagram
  autonumber
  participant CB as callbacks
  participant L as Ledger
  participant DB as Spanner
  participant W as workers
  participant T as Terminal
  participant M as Merchant
  participant A as api
  participant SCH as scheduler

  CB->>L: escrow:{id}, outside to escrow
  CB->>DB: commit AWAITING_ACCEPTANCE, deadline in 15 minutes
  W->>T: please accept
  alt accepted in time
    M->>A: accept, with the version they saw
    A->>DB: commit CREDITED and outbox Settle
    W->>L: settle:{id}, escrow to merchant
  else rejected
    M->>A: reject
    A->>DB: commit RETURN_PENDING
  else deadline passes
    SCH->>DB: commit RETURN_PENDING
  end
```

Accept, reject, and the deadline race on the credit's version, and only one wins. The money is in escrow before anybody is asked, so a merchant cannot spend what they may still reject. An acceptance after the deadline is refused, even if the return has not started.

## 9 Returns

`ReturnFlow` gives a credit back once. How the money travels depends on the market:

| Market | How | Can it be repeated safely? | Can its outcome be looked up? |
|---|---|---|---|
| `NG`, `KE` | A new `Transfer` with the profile `RETURN` | Yes, the idempotency key names the credit and the attempt | Yes, from the transfer |
| `EG`, `ZA` | A return message of the scheme | No | No, staff have to find out |

```mermaid
sequenceDiagram
  autonumber
  participant X as Staff, merchant, or deadline
  participant F as ReturnFlow
  participant DB as Spanner
  participant L as Ledger
  participant R as Return strategy

  X->>F: give back
  F->>DB: commit RETURN_PENDING, return FUNDING
  F->>L: return:{id}, escrow or customer to return account
  alt customer has spent the money
    L-->>F: refused
    F->>DB: commit FAILED, no retry, staff decide
  else set aside
    F->>DB: commit REQUESTED
    F->>R: send
    R-->>F: outcome
    alt paid
      F->>DB: commit RETURNED
    else surely not paid
      F->>DB: commit FAILED, retry in 15 min, then 1, 4, 18 h
    else unclear
      F->>DB: commit SUBMITTED or UNKNOWN
    end
  end
```

- **The money is set aside first,** in an account of its own, so nobody can spend it while the return is on its way.
- **Until `REQUESTED` is stored, nothing can have been sent.** A crash before that needs no person.
- **Every payout is remembered.** If an older one turns out to be paid, it counts as the return. A second one that was also paid is our loss.
- **After five failed attempts** the return waits for staff with its money in the return account.

## 10 The ledger

The ledger is the authority on balances. The service never computes one itself.

```mermaid
flowchart LR
  outside(["Outside<br/>clearing:NGN"])
  cust["Customer or merchant<br/>customers:{ref}"]
  hold["Hold<br/>transfers:{id}:hold"]
  escrow["Escrow<br/>credits:{id}:escrow"]
  ret["Return<br/>returns:{id}"]
  loss["Loss<br/>losses:provider-disputes:{id}"]

  cust -->|"hold"| hold
  hold -->|"post"| outside
  hold -->|"post, book transfer"| cust
  hold -->|"release"| cust
  outside -->|"credit"| cust
  outside -->|"refund"| cust
  outside -->|"escrow"| escrow
  escrow -->|"settle"| cust
  escrow -->|"return"| ret
  cust -->|"return"| ret
  ret -->|"return-sent"| outside
  outside -->|"return-sent-reversed"| ret
  loss -->|"write-off"| outside
  outside -->|"write-off-reversed"| loss
```

For a return by transfer, the return account is the paying account, so the money leaves through that transfer's own hold.

| Key | When | Booked by |
|---|---|---|
| `hold:{transfer}` | Before sending | The flow, directly |
| `post:{transfer}` | Completed | Relay |
| `release:{transfer}` | Failed, or rejected with a hold | Relay |
| `refund:{transfer}` | Completed, then found not to be paid | Relay |
| `credit:{credit}` | Credited without escrow | Relay |
| `escrow:{credit}` | Before a merchant decides, held by screening, or account unknown | The flow for a merchant decision, else the relay |
| `settle:{credit}` | Accepted or released from escrow | Relay |
| `return:{credit}` | Before a return is sent | The flow, directly |
| `return-sent:{credit}:{version}` and its reversal | A return left without a hold of its own | Relay |
| `write-off:{payment}:{version}` and its reversal | A payment nobody was charged for | Relay |

- **Each payment has accounts of its own.** Money can leave a hold or an escrow account once, because the ledger does not let the account go below zero. Capture and release can therefore not both succeed.
- **Only money from outside and a booked loss may overdraw their source.** No payment can be made from a loss account.
- **A return may book its credit's missing posting itself.** It uses the relay's key, so whichever comes second changes nothing.
- **`LedgerPosting` defines each movement once.** The adapter books it, staff read it when booking by hand, and the comparison checks against it.

### Comparison with the ledger

Every 15 minutes one scheduler compares payments finished since the last run with the ledger, leaving out the last 15 minutes because the relay may still be busy. It checks amounts, units, accounts, losses, and what is left in return accounts. A difference is stored and raises an alert until both sides agree or staff explain it. **It corrects nothing,** except a leftover hold of a rejected transfer. For write-offs, sent returns, and their reversals it compares balances, not both accounts.

## 11 Data model

Money is stored in minor units as `INT64` with a currency. Primary keys of payments are random UUIDs, because increasing keys would send every new row to the same Spanner split.

### Payments

Solid lines are enforced by the database: the child rows live inside the parent (`INTERLEAVE IN PARENT`). **Dotted lines are ids that only the code keeps correct; there are no foreign keys.**

```mermaid
erDiagram
  payment_intents |o..o| transfers : "becomes"
  transfers ||--o{ transfer_attempts : "contains"
  incoming_credits ||--o| credit_returns : "contains"
  credit_returns |o..o{ transfers : "paid by, NG and KE"
  transfers |o..o| internal_credits : "book transfer"
  transfers |o..o{ customer_payments : "shown as"
  incoming_credits |o..o{ customer_payments : "shown as"

  payment_intents {
    string intent_id PK
    int version
    string state
    string caller_id
    int amount_minor
    string currency
    json destination_details
    bool route_available
    string transfer_id "logical"
    timestamp expires_at
  }
  transfers {
    string transfer_id PK
    int version "optimistic lock"
    string state
    string caller_id UK "with idempotency_key"
    string idempotency_key UK "with caller_id"
    string payment_intent_id UK
    string provider_reference UK
    string profile
    int amount_minor
    string currency
    json destination_details
    string source_account_id
    timestamp next_status_check_at
    string open_state "generated, null when finished"
    int update_shard "generated, 0 to 15"
  }
  transfer_attempts {
    string transfer_id PK, FK
    string attempt_id PK
    int sequence
    string provider_code
    string state
    string provider_ref
    json outcome_body
    bool disputed "generated"
  }
  incoming_credits {
    string credit_id PK
    int version "optimistic lock"
    string state
    string provider UK "with provider_ref"
    string provider_ref UK "with provider"
    int amount_minor
    string currency
    json payer_details
    string destination_account_ref
    string beneficiary_account_id
    json destination_policy
    string escrow_ref
    timestamp acceptance_deadline
    string accepted_by
  }
  credit_returns {
    string credit_id PK, FK
    string return_id PK
    string state
    string mechanism
    string return_transfer_id "logical"
    json payouts "every transfer that tried"
    int attempts
    timestamp retry_at
  }
  internal_credits {
    string credit_id PK
    string source_transfer_id UK
    string destination_account_ref
    int amount_minor
    timestamp credited_at
  }
  customer_payments {
    string payment_id PK
    string leg PK "DEBIT or CREDIT"
    string customer_account_id
    string source
    string status
    int amount_minor
    int source_version
    int shard_id
    timestamp created_at
  }
```

The diagram leaves out some columns. `transfer_reversals` also exists in the schema, but nothing writes to it any more.

### Events, messages, and jobs

```mermaid
erDiagram
  command_log |o..o{ domain_events : "command_id"
  command_log |o..o{ outbox : "command_id"
  outbox_partitions |o..o{ outbox : "partition_id"
  outbox |o..o| outbox_set_aside : "moved by staff"

  domain_events {
    string aggregate_id PK
    int aggregate_version PK
    string type
    json body
    string command_id
    string principal_kind
    string principal_id
    string correlation_id
    string causation_id
  }
  command_log {
    string command_id PK
    string command_name
    string correlation_id
    timestamp committed_at "kept 90 days"
  }
  outbox {
    int partition_id PK
    timestamp committed_at PK
    string message_id PK
    int sequence
    string stream "ordered within"
    json intent
    int attempts
    timestamp retry_at
  }
  outbox_partitions {
    int partition_id PK
    string owner
    timestamp leased_until
  }
  outbox_set_aside {
    string message_id PK
    string stream
    json intent
    string set_aside_by
    string note
  }
  provider_messages {
    string message_id PK
    string path
    string body "kept 90 days"
    string correlation_id
    int refused_status
    string handled_by
  }
  provider_switches {
    string provider_code PK
    timestamp changed_at PK
    bool stopped
    string actor
    string reason
  }
  ledger_differences {
    string payment_id PK
    string kind
    string what
    timestamp open_since
    string settled_by
  }
  scheduled_jobs {
    string job PK
    string owner
    timestamp leased_until
    timestamp position
  }
  payment_activity {
    string activity_id PK
    string direction
    string state
    int version
  }
```

`schema_migrations` and `schema_migrations_lock` belong to the migration runner.

### Indexes that matter

| Index | Serves |
|---|---|
| Unique: caller and idempotency key; quote; provider reference; provider and its reference; source transfer | Doing each thing once |
| `idx_transfers_open`, `idx_incoming_credits_open` | Recovery and staff queues. Finished payments are not in them, so they stay small |
| `idx_transfer_attempts_disputed` | The dispute queue, only disputed attempts |
| `idx_*_updated`, starting with a shard of 0 to 15 | "What changed since", without sending all writes to one place |
| `idx_customer_payments_feed` | One page of the feed from the index alone |

### How long data is kept

| Data | Kept |
|---|---|
| Domain events | For ever |
| Payments | For ever. A deletion policy exists, but nothing sets its date until there is an archive |
| Quotes | 90 days after they expire |
| Command log, provider messages | 90 days |
| Outbox messages | Until delivered or set aside |
| Change streams | 7 days |

Migrations only add. A numbered file that has been applied is never edited: its checksum is stored, and every role except `migrate` refuses to start on a database that lacks a migration.

## 12 Consistency

### What one command does

```mermaid
sequenceDiagram
  autonumber
  participant F as Flow
  participant C as Commands
  participant K as Command
  participant DB as Spanner

  F->>C: run
  loop up to 3 attempts, starting within 2 s
    C->>K: decide, no transaction open
    K->>DB: read current state
    K-->>C: changes and messages
    C->>DB: one transaction
    Note over DB: check version, write state,<br/>events, outbox, command_log
    alt committed
      C-->>F: result
    else version or unique key taken
      C->>C: short random wait, decide again
    else no answer from the database
      C->>DB: is this command in command_log?
      DB-->>C: yes: return its result, no: decide again
    end
  end
```

### Guarantees, and what provides them

| Guarantee | Provided by |
|---|---|
| One transfer per client request | Unique caller and idempotency key |
| One transfer per quote | Unique `payment_intent_id`, and the quote's version |
| At most one provider may be paying | One open attempt, checked by the aggregate and its version |
| An incoming payment is credited once | Unique provider and provider reference |
| A posting is booked once | Its key, as the ledger's `Idempotency-Key` and unique reference |
| A hold is captured or released, never both | A hold account that cannot go below zero |
| State, history, and messages agree | One transaction for all |
| A posting is never forgotten | The outbox, then the comparison with the ledger |
| The customer view does not go backwards | Updates apply only with a newer `source_version` |

**What is only eventual:** ledger postings after a payment completes, the customer view, and the notice to a terminal. The outbox and `payments.outbox.oldest` show how far behind they are.

**What the service cannot guarantee alone:** that a provider pays one reference only once, and that it says "failed" only when it is sure. Both are written into the contract for providers in the README, and no code can check them.

### Outbox delivery

```mermaid
flowchart LR
  cmd["Command commits<br/>state and messages"] --> split{"About money?"}
  split -->|"yes"| m["Partitions 0 to 63"]
  split -->|"no"| o["Partitions 64 to 127"]
  m --> r["Relay leases a partition<br/>for 30 s, and renews it"]
  o --> r
  r --> d{"Delivered?"}
  d -->|"yes"| del["Delete"]
  d -->|"no"| w["Wait 1 s, 2 s, 4 s ...<br/>up to 5 minutes"]
  w --> r
  w -->|"8 failures: listed for staff"| s["Staff may set it aside"]
```

- **Order holds within a stream.** All money messages of one payment form one stream, so a failure delays that payment only.
- **Money and everything else each leave a quarter of the deliveries to the other.** A slow ledger cannot stop merchants from being asked, and terminals cannot hold up money.
- **Nothing is dropped,** except a request to a terminal whose deadline has passed. That is logged.
- **A message this release cannot read is kept** and tried again, for a release that can.

## 13 Cross-cutting concerns

### Concurrency

Requests, provider calls, and deliveries run on virtual threads. What limits them is counted slots, not a thread pool. Scheduled jobs keep a thread each, so a slow job delays no other. The current command and the correlation id travel in `ScopedValue`s and are carried over explicitly when work moves to another thread.

### Time limits and isolation

| Call | Limit | When it is reached |
|---|---|---|
| Wait for a provider slot | 2 s | Not sent; try the next provider |
| Provider call | 30 s | `Unknown`; the hold stays |
| Screening, directory, terminal | 5 s | The step fails; recovery or the relay repeats it |
| Ledger call | 5 s | The step fails; recovery or the relay repeats it |
| Database call | 10 s; for a query, for each piece of the answer | A commit counts as unclear and is looked up |

- **Each provider has its own slots,** 32 per instance by default. Status queries have a quarter as many in addition, so a backlog of questions cannot stop new payments.
- **Each provider has its own status workers.** A slow one is still asked about every payment, only later.
- **Recovery is one job per state,** because each state waits for a different system.
- **Startup is refused** if recovery could begin while a provider call may still be running.

### Retries

| What | How often |
|---|---|
| Command conflict | 3 attempts, no new one after 2 s |
| Status query | After 5 s, then less often, up to every 30 minutes |
| Outbox message | Without end, up to 5 minutes apart |
| Interrupted step | After 2 minutes, then every 5 s or so |
| Failed return | After 15 minutes, 1, 4, and 18 hours, then staff |

### Errors

**4xx means nothing was done, so change the request. 5xx means it may be under way, so send the same request again.** Only refusals made on purpose become 4xx.

| Status | When |
|---|---|
| 400 | Invalid request |
| 404 | Unknown payment, or a callback from a provider that was never asked |
| 409 | Idempotency key reused, quote used or expired, conflicting notification, or staff read something out of date |
| 413 | Body longer than 64 KB |
| 503 | Too many conflicts; send it again |
| 500 | Anything else; send it again to learn the outcome |

### Tracing and audit

```mermaid
flowchart LR
  req["Request<br/>X-Correlation-Id"] --> log["Log lines"]
  req --> msg["provider_messages"]
  req --> cmd["command_log"]
  cmd --> ev["domain_events<br/>who, when, command, cause"]
  cmd --> ob["outbox"]
  ob -->|"same correlation id,<br/>command as cause"| ev2["Later events"]
```

Every event names the command, who asked, the correlation id, and the command that caused it. **Who asked is what the request claims, because nothing proves it yet.**

### Logs, metrics, and alerts

- **Logs** are JSON in the container. They give the kind and place of an error, but not its message, which may quote a customer.
- **Metrics** use Micrometer and are served at `/actuator/prometheus`. The most important are `payments.outbox.oldest`, `payments.ledger.mismatches`, `payments.transfers.overdue`, and `payments.credits.overdue`. A count that fails becomes a gap, not an old number.
- **Alerts** are in `ops/alerts.yml`, with tests. One fires when nobody is counting, so that silence is not mistaken for health.
- **Health:** readiness includes the database but not the ledger. A ledger outage must not take away the instances that still record callbacks.

### Configuration

Settings are typed in `PaymentsProperties` and checked at the start. Unknown provider codes, unsafe times, missing return strategies, and demo parts beside a real database stop it. A stopped provider is stored in the database and read by every instance every 5 seconds.

### Security

| In place | Missing |
|---|---|
| Strict JSON, length limits, address checks | **Authentication and authorisation on every path** |
| 64 KB body limit | **Signature check on callbacks** |
| Bound parameters in SQL | Rate limits; a gateway is expected to have them |
| Long numbers and names masked in the list of refused messages; error texts kept out of logs | Encryption of stored account numbers beyond Spanner's own |
| Container without root, pinned images, locked dependencies, vulnerability scan | Credentials for the ledger: the Formance client sends none |

Until the gaps on the right are closed, keep every role on a trusted network. `provider_messages` holds full account numbers, so restrict who can read it.

### Deployment and rollback

Run `migrate` once, then replace the roles in any order. An older release can run on a newer schema, but not read a new kind of state or event once one is stored. Such a change therefore takes two releases: first code that can read it, then code that writes it. An instance needs up to 40 seconds to stop.

## 14 Performance

### Measurements

One instance on an Apple M4 laptop, Java 25.0.5, 10-second steps. Unless noted, delays are simulated: provider 300 ms, database 3 ms per read and 10 ms per commit, ledger 20 ms.

| What | Result |
|---|---|
| Default settings, 32 slots per provider | About 104 payments a second for each provider. Below that, 95% finish within 420 ms |
| 64 deliveries (default) | About 720 payments a second, then postings queue up |
| 2,000 slots and 1,024 deliveries | Kept up with 2,900 a second, the most tried; 95% within 416 ms |
| Over HTTP, 90 a second, default settings | p50 379 ms, p95 382 ms, p99 383 ms, none failed |
| Over HTTP, 600 a second, raised limits | p50 372 ms, p95 375 ms, p99 378 ms, none failed |
| Over HTTP, 150 a second, default settings (overload) | 131 of 1,200 failed for lack of slots; the health check stayed below 3 ms |
| 1,000 unconfirmed payments after a provider outage | Settled in 42 s, or 24 s with 128 slots; new payments were not slower |
| Formance in Docker, 500 accounts | About 420 holds with captures a second |
| Formance in Docker, all from one account | About 90 to 370 a second, unsteady |

**These numbers find limits inside the service. They do not predict production.** Cloud Spanner has not been measured, Formance shared the laptop with the test, and no run lasted longer than minutes.

### Where the time goes

A payment with an immediate answer takes five commits: one for the quote, then four for `confirm`. `confirm` also makes one screening call, two ledger calls, and one provider call. With a provider that takes 300 ms, the service, its database, and the ledger add about 80 ms. The capture is not part of it.

### What limits throughput

| Limit | Raise it with |
|---|---|
| Provider slots | `payments.provider.at-once` or `.limits.{code}`, or more instances |
| Deliveries | `payments.relay.at-once`, or more `workers`; at most 128 partitions can be shared out |
| One busy paying account | Nothing here. Payments from one account slow each other down in the ledger |
| Comparison with the ledger | `payments.ledger-check-at-once` |

Slots needed on each instance = payments a second × provider seconds ÷ instances. For example, 300 a second at 0.3 s on one instance needs 90.

### How it stays fast as data grows

- **Work queues read only open payments,** through indexes that finished ones are not in.
- **Jobs stream their rows** and run a fixed number at once, so a backlog costs time, not memory.
- **The feed pages by key, not by offset.** A late page costs about as much as the first.
- **Busy accounts** named in `payments.hot-accounts` spread their feed over 16 shards. The price is 16 small reads per page.
- **Counts for metrics run on a timer,** not on every scrape.

## 15 Failure modes

| What fails | What happens | Customer sees | Ends by |
|---|---|---|---|
| Instance dies | Another continues after 2 minutes | "Processing" | Itself |
| Provider hangs | `UNKNOWN`, hold stays. If more than half of at least 10 recent answers are missing, it is skipped for a while | "Processing" | Status query, then staff after 24 h |
| Provider refuses | The next one is tried, or the hold is released | Paid, or failed | Itself |
| Provider contradicts itself | `DISPUTED`, no money moves | No change | Staff |
| Ledger away | New payments get an error and wait before the hold. Callbacks are still recorded, and postings wait | "Pending", or an error | Itself; repeat the same request |
| Database away | Requests fail, and instances leave traffic | An error | Itself; repeat the same request |
| Database does not confirm a commit | The command log is asked | Nothing | Itself |
| Screening or directory away | Payments wait. After 24 h a transfer is refused and a credit goes to staff | "Pending" | Itself, or staff |
| Terminals away | The merchant is not asked, and the payer gets the money back after the deadline | "Processing", then returned | Itself |
| `workers` down | Postings and views wait | Old status | Starting them |
| `scheduler` down | No recovery, no status queries, no deadlines | "Processing" for longer | Starting it; an alert fires |
| Unusable callback | Stored and listed | No change | Staff |
| Posting that can never succeed | It blocks its own payment's later postings only | No change | Staff, see [operations](operations.md#booking-a-posting-by-hand) |

## 16 Testing

| Kind | What it shows |
|---|---|
| Unit and scenario tests | Rules, races, and crashes between any two steps, with a clock the test controls |
| `ArchitectureBoundariesTest` | Modules keep their boundaries |
| Contract tests | The in-memory and real versions of the ledger and the outbox behave alike |
| `RandomPaymentsTest` | 500 random histories (40,000 nightly) with crashes and lying providers; afterwards every real payment must be in the books once |
| Container tests | Spanner emulator and Formance, with several instances and crashes |
| `pitest` | Plants bugs in the payment logic; at least 80% must be noticed |
| Alert tests | `promtool` checks when each rule fires |
| Smoke test | The image starts in every role |
| Documentation tests | Metric and setting names in the README exist |

At commit `07ff3b2` there were 437 unit and 118 container tests, all passing. The nightly and release workflows are described in the README.

## 17 Extending it

**A provider in an existing market**

1. Implement `OutboundProviderPort` in the market's package, following the provider contract in the README. An unknown reference must be `Unknown`, never `Failed`.
2. Add it to the market's `RoutingPolicy` as a `ProviderCandidate`.
3. Provide both as Spring beans. The first real provider switches off every scripted one, so bring all you need.
4. Set its slots if 32 is not right.

**A market**

1. Add it to `Market`, with its currency, and its address types to `Destination`. `Destination` is sealed, so the compiler shows the places that have to handle a new address type.
2. Add a package under `providers`, a `RoutingPolicy`, and a `ReturnStrategy`. Without a return strategy the service does not start.
3. Extend the boundary rules, and the test that lists the markets.

**A movement of money**

1. Define it in `LedgerPosting`, with a key in `LedgerKeys`.
2. Add an `OutboxIntent` and its case in `IntentDelivery`. The compiler insists on it.
3. Teach `LedgerCheck` to expect it.
4. Release the reading side before the writing side.

## 18 Known limits

- **Missing before real money:** authentication, callback signatures, ledger credentials, real providers, and a trial on Cloud Spanner.
- **Business choices nobody has confirmed** are in [DECISIONS.md](../DECISIONS.md), for example the 24-hour limit and the loss account.
- **Cancelling a return tells nobody.** Whoever asked for the money back has to be told another way.
- **Payments are never archived,** so their tables only grow.
- **Provider health is separate in each instance,** so each one discovers an outage by itself.
- **The ledger comparison does not check both accounts** of write-offs, sent returns, and their reversals.
- **Nobody independent has reviewed the last two fixes,** separate delivery of money and the exact ledger request. See [FINDINGS.md](../FINDINGS.md).
