# Assumptions

Business, product, or compliance choices that nobody has confirmed. Each takes the careful side: money
stays in a named account, and nothing is paid twice. Technical decisions are in `docs/decisions.md`.

| Id | ASSUMPTION | Setting | Why | Alternative |
|---|---|---|---|---|
| D1 | A payment older than 24 hours is not sent any more, neither through a provider nor to another of our own accounts. Its money goes back to the customer | `payments.give-up-sending-after` | The customer has probably paid another way by then | Let staff choose for each payment |
| D2 | A transfer without any answer waits 24 hours before staff see it, and one that was accepted but not confirmed waits 5 days | `payments.review-within`, `payments.confirm-within` | Five days covers a batch scheme over a long weekend | The times in the providers' contracts |
| D3 | A failed return is sent again after 15 minutes, 1, 4, and 18 hours, then waits for staff with its money in the return account | `payments.returns.retry-after` | Most outages are over within a day | More attempts, or staff at once |
| D4 | Money that screening stopped stays in escrow until staff decide. It is never released or returned by a timer | none, on purpose | Releasing it may be unlawful, and returning it may warn somebody | A deadline set by compliance |
| D5 | A payment made twice by providers is our loss, booked to `losses:provider-disputes:{transfer}`. The customer is not charged again | none | Taking money without asking is worse than the loss | Recover it from the customer after asking |
| D6 | A provider that contradicts itself about settled money moves nothing until staff confirm | none, on purpose | One message may be old news | Believe the last message |
| D7 | Staff may cancel a return the customer cannot fund. The customer keeps the credit, and nobody tells whoever asked for the money back | none | It could never be closed otherwise | Return it at our own loss |
| D8 | A merchant has 15 minutes to accept a payment, then it is returned | `payments.acceptance-window` | A guess for a payment at a till | The merchant's contract |
| D9 | An inbound reference that comes again with another amount, account, or payer is refused and waits for staff | none | One of two payments would vanish otherwise | Treat the reference together with the payer as the identity |
| D10 | A merchant who accepts after the deadline is refused, even if the scheduler has not returned the money yet | `payments.acceptance-window` | The payer was told that the money comes back | Accept as long as the money is still there |
| D11 | A payment whose ledger posting cannot be read is listed as a difference and tried again. That ends an earlier explanation, because the payment has changed since. More than 1,000 in one run count as an outage: nothing is listed and the run is repeated | none; a constant in `LedgerCheck` | One unreadable payment must not hide the others, and an outage must not fill the list | Another threshold |
| D12 | An explanation by staff covers only what they had read when they gave it | none | Another difference on the same payment may be real money | Let staff close a payment for good |
| D13 | Every provider message is deleted 90 days after it arrived, also a refused one that nobody has handled. `docs/operations.md` tells staff to handle it before then | none; the row deletion policy in `V0003__provider_messages.sql` | The messages quote account numbers, so they are not kept for ever. The alert on refused messages fires long before | Keep unhandled ones until somebody has dealt with them |

## How the loop was set up

- Branch topic: `payment-correctness`. Budget: 8 rounds; no time or token limit was given.
- Rubric: the owner's first audit prompt, without what the owner excluded later: authentication, real Cloud
  Spanner, real providers, branch protection, and workflows that have not run.
- Sensitive areas: money flows, ledger adapters, schema and migrations, security.
- Round 1's review is an audit that had started before these rules, by an agent that knew no earlier score.
  It has not seen `FINDINGS.md`, so what it repeats is matched by hand. Later rounds use another model.
