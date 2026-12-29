# Operations

## Deploy

One image serves every role. `PAYMENTS_ROLE` picks it: `api`, `callbacks`, `staff`, `workers`, `scheduler`, or `migrate`. The container does not start without one, because the default starts them all.

```bash
./gradlew bootJar && docker build -t payments .
scripts/smoke-test.sh payments # starts every role against an emulator, about 40 seconds
```

1. Run the image once with `PAYMENTS_ROLE=migrate`. It applies the missing migrations and exits with 0.
2. Replace the other roles in any order. They refuse to start if step 1 was skipped.
3. Watch `payments.outbox.oldest` and `payments.command` with `outcome=failure` for ten minutes.

Give an instance 40 seconds to stop. It finishes what it is doing for up to 30; a payment that is cut off is picked up by another instance after two minutes. A ledger comparison or drift repair that is cut off starts again after up to 30.

**Roll back** by starting the previous image. Migrations only add, so it runs on the newer schema. Do not undo the schema. One exception: a release that adds a new kind of event or state writes rows the previous one cannot read, so check the change log of `stored-json-format.txt` first.

**This release is such a case.** It adds the states `DISPUTED` and `FUNDING`, the events `OutcomeDisputed`, `DisputeResolved`, and `Unmatched`, and the outbox messages `write_off`, `reverse_write_off`, `refund`, `reverse_send_return`, and `return_payout_changed`, and the return state `CANCELLED`. Once one is stored, go forward instead of back. **From the next release on, do it in two:** first release code that can read the new kind, then the code that writes it. An outbox message that a release cannot read is kept, and holds up its own payment only.

## Probes

| Path | Meaning |
|---|---|
| `/actuator/health/liveness` | Restart the instance if this fails |
| `/actuator/health/readiness` | Take it out of traffic if this fails. Includes the database, not the ledger |

A ledger outage does not make an instance unready. A payment confirmed meanwhile answers with an error and stays `VALIDATED`; recovery completes it when the ledger is back, so the caller must repeat the same request and not make a new one. Callbacks are still recorded, and postings wait in the outbox.

Keep `/actuator` inside the network, like the staff paths.

## When an alert fires

The rules are in `ops/alerts.yml`. `NobodyIsCounting` means that the schedulers or workers are down, or that at least one of the counts fails on all of them, so the alert that depends on it says nothing. The logs name the count.

Every request, event, and stored provider message has a correlation id. To follow a payment:

```sql
SELECT type, occurred_at, principal_kind, principal_id, correlation_id
FROM domain_events WHERE aggregate_id = @id ORDER BY aggregate_version;
SELECT received_at, path, body FROM provider_messages WHERE correlation_id = @correlation_id;
```

| Alert | What it means | What to do |
|---|---|---|
| `payments.outbox.oldest` above 5 minutes | Postings do not reach the ledger. Customers may see money that is not there yet | Is the ledger up? Are `workers` running? Look for `OutboxRelay` warnings. Nothing is lost: delivery resumes by itself. If the ledger is up and one posting still fails, see `GET /staff/postings/failing`. Find out why and remove the cause: the relay then delivers it by itself within 5 minutes. See "Booking a posting by hand" below before you touch the ledger |
| `payments.outbox.others.oldest` above 30 minutes | What customers see of their payments is out of date. No money is wrong | See `GET /staff/postings/failing`, where these come after the postings. The drift repair corrects the view of recent payments |
| `payments.outside`, `terminals` fail | Merchants are not asked to accept. After the deadline the payer gets the money back | Is the terminal service up? Nothing has to be repaired afterwards |
| `payments.transfers.overdue`, `paid_after_failure` | The customer has their money back and the provider says it paid | Compare with the provider's statement, then resolve the attempt. If it was paid, the ledger books it to `losses:provider-disputes:{transfer}`; recover it from the provider or the recipient. The service does not take it from the customer |
| the same, `failed_after_paid` | The payment was completed and its provider now says it failed. The recipient may have nothing | Compare with the provider's statement, then resolve the attempt. If it was not paid, the customer gets the money back. If another attempt of the same transfer is disputed too, resolve that one first |
| the same, `no_answer` or `not_confirmed` | The hold stays until someone knows | Ask the provider, then resolve the attempt with its reference as evidence |
| the same, `money_left` | The provider says that it failed and that the money has left. The beneficiary may have it. The hold stays | Find out from the provider where the money is, then resolve the attempt. Say "not paid" only if it is back |
| `payments.credits.overdue`, `no_account` | Money for an account nobody has | If the account opens within the service's directory it is credited by itself. Otherwise give it back |
| either `overdue`, `stuck` | A step that needs no person has not finished for 30 minutes | See `payments.outside` for the system that fails. Payments continue by themselves once it is back |
| `payments.ledger.mismatches` above 0 | A payment and the ledger differ in a posting, an amount, a unit, an account, or a loss, or somebody undid a posting | `GET /staff/ledger/differences` names each and says what is wrong. If `payments.outbox.oldest` is high, wait for the relay. Otherwise it is a bug or a manual change: compare the two records before touching either. "Could not be compared" means that the ledger did not answer for this payment; it is tried again every 15 minutes. It closes by itself once they agree; if they never will, explain it with `/settle`. The payment is listed again if something else is wrong with it later |
| `payments.jobs.behind` above 2 hours, or missing for an hour because the job has never finished | The comparison with the ledger, or the repair of the customer view, keeps failing or never ends. Differences may go unseen | Look for "background work failed" and the payment it names. Is the ledger or the database slow? The job goes on from where it ended, so nothing is skipped |
| `payments.credits.overdue`, `in_review` or `blocked` | Screening stopped it | Release it or give it back |
| the same, `return_failed` | Five attempts to give the money back failed, or a payout that counted came back | Correct the cause, then retry the return. If the payer was paid another way, resolve the return as paid. If the customer has spent the money, give the return up with `/cancel-return` |
| the same, `return_unclear` | The money may have been sent back | Look it up at the scheme, then resolve the return. For Nigeria and Kenya resolve its transfer instead |
| `payments.callbacks.refused` above 0 | A provider message could not be used, and will not come again | `GET /staff/messages/refused`. Find the payment, resolve it by hand if it is about money, then mark the message handled. Do it within 90 days: every provider message is deleted then, a refused one too |
| `payments.provider.refused` grows | A provider is slower than its slots allow | Stop the provider if it is failing, or raise its limit |
| many `payments.command` conflicts | Two instances work on the same payments | Harmless in small numbers. Check that `recover-after` is not too short |

## Booking a posting by hand

Only if the relay can never deliver it. The ledger has refused exactly this posting, so first find out why.

1. Take `ledgerRequest` from `GET /staff/postings/failing`. It is what the service sends, with the accounts, the unit, and the reference.
2. Send it unchanged to the ledger: `POST /v2/{ledger}/transactions`. **Do not change an account to make it pass.** Another source charges somebody twice.
3. Set the message aside with `POST /staff/postings/{id}/set-aside`.
4. After about 15 minutes, look at `GET /staff/ledger/differences`. The check compares the amount, the unit, and both accounts of the postings that finish a payment. For a write-off, a return that was sent, and their reversals it compares only the balance of the loss or the return.

If a posting made by hand is wrong, undoing it is not enough: the ledger keeps its reference, so the right one cannot be booked under it. Book the correction under a reference of its own, then explain the difference with `/settle`.

## Every state has a way out

| State | What moves it on |
|---|---|
| Transfer `VALIDATED` | Recovery after 2 minutes. Refused after 24 hours without a hold |
| Transfer `FUNDS_RESERVED`, `FAILED` | Recovery after 2 minutes |
| Transfer `SUBMITTED`, `PENDING`, `UNKNOWN` | Callback, status query (5 seconds to 30 minutes apart), then staff |
| Attempt `DISPUTED` | Staff |
| Outbox message nobody can read | A release that can. It is tried every 5 minutes and logged as an error |
| Outbox message that always fails | Staff set it aside. It stays in `outbox_set_aside` with their name and reason |
| Transfer `RECEIVED` | Never stored by itself: receiving and validating are saved together |
| Credit `RECEIVED` | The account appears, or staff |
| Credit `SCREENING` | Recovery after 2 minutes, then staff after 24 hours |
| Credit `IN_REVIEW`, `BLOCKED` | Staff |
| Credit `AWAITING_ACCEPTANCE` | The merchant, or its deadline |
| Credit `RETURN_PENDING` | Recovery while it is not sent yet (`FUNDING`), then the retry schedule, the payout's own outcome, then staff. One the customer cannot fund: staff cancel it |
