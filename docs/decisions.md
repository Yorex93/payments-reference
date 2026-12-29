# Decisions

What was decided, why, and what it costs. *Italics* mark what somebody who runs this service has to confirm or knows better.

**The audits score the code that runs here.** Left out, as you asked: authentication, real Cloud Spanner, real providers, and branch protection. They still have to be settled before real money moves.

## Money

**A provider that contradicts itself never moves settled money by itself.** If "failed" is followed by "paid" while the money is still held, the payment completes. After the money was given back or the payment was completed, either contradiction makes the attempt `DISPUTED` and a person decides. Taking the money from the customer again without asking would be worse than the loss. *Cost:* someone has to look at the queue.

**Money for an unknown account goes to escrow at once.** Before, it was in the bank but not in the ledger. It is credited when the account appears.

**The same idempotency key with a different payment is refused** (409). It used to return the first payment, so the caller believed the second one was made.

**Kenya gives money back with a new payout, like Nigeria.** It had no way to return money, which only showed when someone tried. A market without a return strategy now stops the start.

**Reversals were removed.** They could be recorded but nothing ever carried them out, which is worse than not having them.

**A book transfer pays the account the directory names, or is refused before any money is held.** It used to credit whatever number the caller sent, in our own ledger, without asking whether that account was ours.

**A late worker does not send.** An attempt is stored before it is sent. If the worker then sleeps past the recovery time, another may have asked the provider, heard "no such payment", and paid through a second one. So the first gives up without sending.

**A provider that does not know a payment must answer "unknown", not "failed".** This is written into the provider contract. The code cannot check it for a real provider.

**A dispute that turns out to be paid is booked as our loss** (`losses:provider-disputes:{transfer}`). Each payment has a loss account of its own, so the ledger can say what was lost on it, however often that changed. The bank really paid, so leaving the ledger alone would make the two disagree for ever. *Your finance team may want another account name.*

**A transfer that could not start within a day is refused; a credit that could not be screened goes to staff.** Nobody expects yesterday's payment to leave, but money that has arrived must be decided.

**The ledger is compared with finished payments every 15 minutes.** Differences are counted and logged, not corrected, apart from a hold that no payment will use.

**A scheme return that was never sent continues by itself.** Before, a ledger error ahead of sending looked the same as "maybe sent" and needed a person.

**"Failed" after "paid" gives the customer the money back once staff confirm it.** It used to be dropped without a trace, and the recipient had nothing. One message is not enough to act on: a provider may only be late with old news.

**Every payout of a return is remembered.** A return used to know its latest payout only, so when an older one turned out to be paid, the payer was paid again. Now the first payment known is the return, any other is our loss, and a loss that proves to be none is reversed. *Cost:* the rules are in one class, `RecordPayoutChange`, and it takes some reading.

**A provider may change its answer any number of times.** The books used to follow only the first change: "failed" after a "paid" that staff had confirmed was dropped, and a loss could be reversed once. Now every correction has the version of its decision in its key, and a transfer works out itself how many payments nobody was charged for.

**Each payout of a return is open, failed, or paid, and only the latest can be open.** The model refuses anything else. Before, an old payout in dispute could take the place of one on its way, and a payer could be paid twice without a loss in the books.

**Staff can cancel a return the customer cannot fund.** It would otherwise wait for ever. The customer keeps the credit; *whoever asked for the money back has to be told, which this service does not do.*

**After a day a payment is not sent to another provider either.** If staff find out on day three that the first one failed, the customer gets the money back. They have probably paid another way by then.

**An inbound reference with another payer is refused** (409), like one with another amount. One of the two payments would have vanished.

**A callback from a provider that was never asked is refused** (404), so it waits for staff. It used to be answered with 200 and forgotten.

**When two providers contradict themselves about one payment, the order of the staff decisions is fixed.** The one that may have paid comes first. Otherwise the customer would be refunded for a payment that arrived.

**Staff can give back a credit that was already paid out**, and can record that a failed return was paid another way. Both paths existed in the code but nobody could reach them. *Giving back takes the money from the customer's account, so your process should say who may.*

**The ledger check keeps what it finds.** A difference used to vanish from the metric after three hours. Staff can close one with an explanation, which changes neither side.

## Providers

**Real providers are Spring beans, and one of them switches off every scripted part.** Egypt and South Africa then need a return scheme of their own, or the start is refused: the scripted ones say that they sent money and send nothing.

**An address is checked when we are asked to pay, not when money arrives.** Refusing a notification because of the payer's address would not send the money back. *The formats are the public ones (10 digits in Nigeria, `254…` in Kenya, the IBAN checksum in Egypt). Check paybill, till, and ShapID rules against your providers.*

**A call that takes longer than 30 seconds is "unknown".** It used to hang for as long as the provider liked. `recover-after` must be longer than that, or the start is refused: recovery would ask about a payment that is still being sent and be told it does not exist.

**Declines do not count against a provider's health.** Only silence does. A minute without traffic clears it, so a skipped provider is tried again.

**Staff wait 24 hours for an answer and 5 days for a confirmation.** The second covers a batch scheme over a long weekend. Both are settings, and both are my guesses: check them against your providers' contracts.

**Stopping a provider is stored in the database** and read every 5 seconds by every instance. If the database is away, the last known list stays in force.

**Screening, the directory, and terminals have 5 seconds to answer.** They used to have no limit. Terminals are told by the relay, which also delivers money, so they get at most a quarter of its deliveries at once.

**After one status question waited in vain for a slot, the others are refused at once for 10 seconds.** Recovery asks many providers with the same workers, and one that hangs would use them up. The regular status checks wait and ask again instead: each provider has workers of its own, as many as it takes questions at once. Before, a provider that answered in a second or more had most of its payments passed over, and always the same ones.

**Requests run on virtual threads.** With Tomcat's 200 threads, one slow provider made the health check wait 5 seconds, enough for an orchestrator to restart healthy instances. The scheduled jobs keep their own threads: Spring would run them all on one.

**Demo providers beside a real database must be asked for** (`payments.demo.adapters`). Everything would look healthy while payments went to a script. Screening, the directory, and the terminals can each be replaced by a Spring bean. Providers and routes are still demo ones, because there is no real provider to write them for.

**Java 25.0.3 or later.** Before that, a cancelled timeout can disturb Java's timer queue, and other timers then fire seconds late ([JDK-8370887](https://bugs.openjdk.org/browse/JDK-8370887)). Every provider call cancels one. At 100 payments a second the slowest 5% took over 4.7 s on 25.0.1 and 0.42 s on 25.0.5. The image has a repaired version. On an older one the service logs an error and starts, because no payment goes wrong.

**A transfer cannot be finished while a provider may still pay it, and a credit is returned exactly when its return is complete.** The models refuse this themselves now. Before, only the commands around them did.

## Data

**A refused callback (4xx) waits in a list for staff.** The provider will not repeat it. The list masks long numbers; the table keeps them, because evidence that has been changed is worth little. It is protected by access to the table and Spanner's own encryption.

**The migration runner looks at what exists, not only at what it noted.** A database whose creation was cut off used to count as complete.

**Migrations are numbered files and a small runner of our own.** Liquibase and Flyway both support Spanner, but they add a JDBC driver and much more than the hundred lines needed. *Cost:* those lines are ours to maintain. They may only add, so the previous release keeps working.

**Provider messages are stored before they are read,** and kept 90 days. If storing fails, the provider gets an error and sends it again. They contain account numbers: restrict who can read that table.

**Text has the length of its column, checked where it enters.** What a provider writes about something that already happened is cut instead, because refusing it would lose the outcome. An inbound reference is refused and not cut: it tells a repeat from a new payment.

**Error messages of provider calls are not stored or logged.** They may quote account numbers. Only the kind of error is.

**Unexpected errors are logged with their kind and place, without their message.** The message may quote a customer. *Cost:* some errors take longer to understand.

**A posting that can never be delivered can be set aside by staff,** and is kept with their name and reason. The ledger check still reports the payment if its books do not agree.

**The Formance ledger is created by its first use.** Creating it at the start meant that no instance could start while the ledger was away.

**Database calls have a deadline of 10 seconds.** The client's own run up to an hour. Without one, a database that stopped answering held every request, and the health check with them. A query has it for each piece of its answer and not for the whole, because the scans of the scheduler last as long as the work they feed. The client ignores its own setting for that, so `EachPieceInTime` does it.

**A message this release cannot read waits, and holds up its own payment only.** It used to stop every payment in its partition.

**Two migrations at once wait for each other,** through a lock in the database. A database whose tables lack columns is refused: a table of the same name is not proof that it is the same table.

## Interface

**A number is taken as it is written or refused.** `1000.9` used to be read as 1000, and `"1000"` as a number.

**There is no rate limit in the service.** Instances share nothing in memory, so each would count for itself, and a gateway in front has to exist for authentication anyway. Bodies are limited to 64 KB here.

**4xx means nothing was done; 5xx means send the same request again.** Only refusals the code makes on purpose become 4xx. An unexpected error during a payment must not tell the caller that it did not happen.

**The ledger is not part of readiness.** Its outage would take every instance out of traffic, although callbacks can still be recorded.

**One definition per posting.** `LedgerPosting` says what each movement is. The ledger books it, staff read it when they have to book by hand, and the ledger check compares with it, so the three cannot drift apart.

**Money and other messages do not share partitions.** Each kind also leaves a quarter of the deliveries to the other. Messages that an older release wrote are still delivered from where they are.

## Removed

Deleting models, checking unsaved ones for changes, and preparing quotes in batches: only tests or the demo used them. The archive cutoff, cancelling a quote, and their tests: nothing could reach them. The shards for busy accounts stayed and got a setting. The package `adapters` is now `providers`, because `adapter` stood beside it.

## Build

**Tests run what the documents say:** the SQL in the runbook, the names of metrics and settings in the README, and the series in the alert rules.

**Three workflows:** what takes minutes runs on every change, what takes longer every night, and a tag makes a release. None has run yet, because nothing is pushed. They were checked with actionlint, and their commands were run here.

**Branch protection is a script, not a setting I could make.** GitHub refuses it for this repository on its present plan.

**Error Prone instead of a separate analyser,** with warnings as errors in production code. It runs inside the compiler, so nobody can skip it. Three style checks are off.

**Test containers and CI actions are pinned** to exact versions, so a build does not change by itself.
