# Findings

One row per defect. A reviewer reports only what is not here. FIXED rows are frozen unless a test fails.

Statuses: OPEN, UNPROVEN, REJECTED, DEFERRED, BLOCKED (each with a reason), FIXED (with a commit).
NEEDS-SIGN-OFF: "Sign-off" says yes where the fix touches money flows, ledger adapters, the schema, or security settings.

## Before the loop

Found by the audit before round 1 and fixed in the baseline commit `14a0da3`, before the loop had rules.
They are fixed and tested. Those marked yes are NEEDS-SIGN-OFF: a person has to approve them before a merge.

| Id | Severity | Defect | Test | Status | Sign-off |
|---|---|---|---|---|---|
| A1 | High | A disputed older payout hid the one on its way, so a payer was paid twice with no loss booked | ContradictoryAnswerTest.aDisputedOlderPayoutDoesNotHideTheOneOnItsWay | FIXED 14a0da3 | yes |
| A2 | High | A payout found paid before its credit heard that it failed left the return with no exit | ContradictoryAnswerTest.aPayoutFoundPaidBeforeItsCreditKnewOfItIsTheReturn | FIXED 14a0da3 | yes |
| A3 | Medium | "Failed" after a confirmed "paid" was dropped once the hold had been released | ContradictoryAnswerTest.aReturnFoundPaidAndThenNotIsOpenAgain, aLossIsTakenBackAsOftenAsItTurnsOutToBeNone | FIXED 14a0da3 | yes |
| A4 | Medium | A return the customer cannot fund could never be closed | ReturnRetryTest.staffCanGiveUpAReturnTheCustomerCannotFund | FIXED 14a0da3 | yes |
| A5 | Medium | One slow provider used up the web server's threads, the health check included | SlowProviderHttpTest.manyWaitingRequestsDoNotStopOthers | FIXED 14a0da3 | no |
| A6 | Medium | The ledger check did not look at payouts of returns | LedgerCheckTest.aReturnPaidTwiceNeedsALossAndAnEmptyAccount | FIXED 14a0da3 | yes |
| A7 | Low | No role could start while the ledger was down | DeploymentTest.itStartsWhileTheLedgerIsAway | FIXED 14a0da3 | yes |
| A8 | Low | An inbound reference reused for another payer counted as a repeat | IncomingCreditFlowTest.aReferenceUsedForAnotherPayerIsRefused | FIXED 14a0da3 | yes |
| A9 | Low | A callback from a provider never used was answered 200 and forgotten | WebEdgeTest.aCallbackFromAProviderThatWasNeverUsedWaitsForStaff | FIXED 14a0da3 | no |
| A10 | Low | A payment found unpaid days later was sent through another provider | StuckPaymentTest.anOldPaymentThatTurnsOutUnpaidIsGivenUpAndNotSentElsewhere | FIXED 14a0da3 | yes |
| A11 | Low | The annotation processor used a Guava version with a known vulnerability | none; the build workflow scans the lockfile | FIXED 14a0da3 | no |

## Round 1

| Id | Severity | Where | Failure scenario | Test | Status | Sign-off |
|---|---|---|---|---|---|---|
| R1-1 | High | `ConfirmCommand:28`, `FormanceCoreBanking:169` | A caller names a loss account as the source and pays out money that does not exist | LedgerMoneyTest.nobodyMaySpendFromTheAccountOfALoss, LedgerContract.aLossIsNoMoneyToPayWith | FIXED bed46d1 | yes |
| R1-2 | High | `LedgerCheck:73`, `PaymentsScheduler:190`, `ops/alerts.yml:49` | A few failed ledger reads stop the comparison for good, its gauge becomes NaN, and no alert fires | LedgerCheckTest.aPaymentThatCannotBeReadDoesNotHoldUpTheOthers, aLedgerThatDoesNotAnswerIsNoDifferenceInEveryPayment; CustomerPaymentDriftRepairTest.aRowThatFailsOnceIsTriedAgainInTheSameRun; `ops/alerts.test.yml` | FIXED e8375d4 | yes |
| R1-3 | Medium | `SpannerLedgerDifferences:30`, `InMemoryLedgerDifferences:22` | Explaining one difference hides every later one on that payment | LedgerCheckTest.anExplainedPaymentThatDiffersInAnotherWayIsListedAgain, SpannerStoresTest.anExplanationCoversOnlyWhatWasExplained | FIXED 535f290 | yes |
| R1-4 | Medium | `LedgerCheck:32`, `PaymentsScheduler:52` | A comparison longer than its 30-minute lease runs twice and loses its position; 8 at once was fixed | LedgerCheckTest.aComparisonThatTakesLongerThanItsLeaseKeepsIt | FIXED ed59cd9 | no |
| R1-5 | Medium | `TransferFlow:257` | A book transfer is completed days later, although the README says old payments are given up | StuckPaymentTest.anOldBookTransferIsGivenUp | FIXED b8cd528 | yes |
| R1-6 | Medium | `ReturnRetryTest` | The test for "money set aside, so not cancelled" passes without the guard | ReturnRetryTest.aReturnWhoseMoneyWasTakenBackFromTheCustomerCannotBeGivenUp | FIXED e0b1eb9 | no |
| R1-7 | Low | `RefusedMessageResponse:10` | The list of refused messages shows payment addresses in full | WebEdgeTest.anAddressInARefusedCallbackIsMasked | FIXED e5007fd | yes |
| R1-8 | Low | `IncomingCreditFlow:151` | An unmatched credit asks the account directory every 5 seconds without end | none | DEFERRED: the time of the last question would have to be stored with the credit, a schema change for a Low finding. It costs lookups and no money | no |
| R1-9 | Low | `application-local.properties` | The default local start prints the demo and exits | DeploymentTest.aLocalStartKeepsRunning | FIXED 5ba4908 | no |
| R1-10 | Low | `schema/spanner/README.md:85` | It says nothing sets a row expiry, but quotes have one | none; text only | FIXED c03f04c | no |
| R1-11 | Low | `AcceptCredit:32` | A merchant can accept hours after the deadline when the scheduler is late | ScheduledWorkTest.aMerchantCannotAcceptAfterTheDeadline | FIXED 9949e55 | yes |
| R1-12 | Low | `LedgerCheck:73`, `PaymentsScheduler.fromLastTime`, `FormanceCoreBanking.requireSame` | Three planted bugs go unnoticed | LedgerCheckTest.aChangeThatAppearsALittleLateIsStillCompared, LedgerContract.aKeyUsedForAnotherAmountIsRefused | FIXED 94553f3. The part about `requireSame` is REJECTED: Formance refuses such a key itself, so removing the check changes nothing a test can see | no |

Line numbers are those of the reviewed version, `14a0da3`. Commit e5007fd (R1-7) also holds an unfinished part
of R1-5 by mistake, so one test fails at that commit and the two after it. b8cd528 completes it.

### Proof: each test before its fix

```text
R1-1  LedgerMoneyTest: CUSTOMER ==> Expected IllegalArgumentException to be thrown, but nothing was thrown.
      InMemoryLedgerContractTest, FormanceLedgerTest: Expected FundsRefusedException to be thrown, but nothing was thrown.
R1-2  LedgerCheckTest: IllegalStateException: 1 payments could not be compared with the ledger
      CustomerPaymentDriftRepairTest: expected: <RepairReport[missing=0, behind=0, failed=0]> but was: <RepairReport[missing=0, behind=0, failed=1]>
      promtool: alertname: NobodyIsCounting, time: 50m, exp:[NobodyIsCounting], got:[]
R1-3  LedgerCheckTest: expected: <1> but was: <0>
R1-4  LedgerCheckTest: the first one is still at it ==> expected: <0> but was: <3>
R1-5  StuckPaymentTest: expected: <FUNDS_RELEASED> but was: <COMPLETED>
R1-7  WebEdgeTest: Response content Expected: a string containing "***@instapay.example"
R1-9  DeploymentTest: expected: <false> but was: <true>
R1-11 ScheduledWorkTest: Unexpected type, expected: <DecisionResult.Unchanged> but was: <DecisionResult.Applied>
```

R1-6 and R1-12 are gaps in tests, so their tests pass on the reviewed code. Each was run against the planted bug and
failed there. For the reused key, InMemoryLedgerContractTest failed on the reviewed code: the demo ledger took it.

## Round 2

| Id | Severity | Where | Failure scenario | Test | Status | Sign-off |
|---|---|---|---|---|---|---|
| R2-1 | Medium | `LedgerCheck:135`, `LedgerCheck:155` | Only the first thing wrong with a payment was recorded, so an explanation of it hid an unbooked loss or a missing settlement behind it. R1-3 was incomplete | LedgerCheckTest.anExplanationDoesNotHideALossThatIsNotBooked, anExplainedEscrowDoesNotHideAMissingSettlement, aLongListOfWrongThingsFitsItsColumn | FIXED ef7f5b5 | yes |
| R2-2 | Medium | `ops/alerts.yml:48`, `PaymentsScheduler:214` | No alert when the count of waiting credits or refused callbacks fails, or when a job has never finished | `ops/alerts.test.yml`, the last two cases | FIXED 78b42b5 | no |
| R2-3 | Low | `LedgerCheck:107`, `SpannerLedgerDifferences:55` | The comparison runs one small write transaction for every payment that agrees | none | DEFERRED: it costs load and no money, and nobody has measured that it matters | no |
| R2-4 | Low | `CustomerPaymentQuery:62` | Taking an account off `payments.hot-accounts` hides part of its feed | none; text only | FIXED 3ba2b42 by documentation. The code still allows it | no |
| R2-5 | Low | `docs/operations.md` | It said that no other alert can go silent without `NobodyIsCounting` | none; text only | FIXED 78b42b5 | no |
| R2-6 | Low | `PaymentsScheduler:208`, `PaymentsScheduler:248` | A lost lease, a failed repair, and a wrong repair position have no test | LedgerCheckTest.aComparisonThatLostItsLeaseStops, CustomerPaymentDriftRepairTest.aRowThatFailsOnceIsTriedAgainInTheSameRun | FIXED 83277b1 | no |

Line numbers are those of the reviewed version, `a397f71`.

### Proof: each test before its fix

```text
R2-1  anExplanationDoesNotHideALossThatIsNotBooked: expected: <1> but was: <0>
      anExplainedEscrowDoesNotHideAMissingSettlement: expected: <1> but was: <0>
R2-2  promtool: NobodyIsCounting, time: 3h, got:[]; JobHasNeverFinished, time: 3h, got:[]; NobodyIsCounting, time: 50m, got:[]
```

R2-6 is a gap in tests: they pass on the reviewed code, and each of the three planted bugs makes one fail.

## Found by CI

The first run on GitHub, after round 2, failed on a smaller machine than the one the loop ran on.

| Id | Severity | Where | Failure scenario | Test | Status | Sign-off |
|---|---|---|---|---|---|---|
| CI-1 | High | `SpannerConnection:32` | Every query was cut off after 10 seconds in all, and not after 10 seconds without an answer as its comment said. A ledger comparison, a drift repair, or a recovery after a long outage that reads for longer would fail on every run | SpannerOutageTest.aScanThatArrivesSlowlyIsNotCutOff, aScanThatStopsHalfwayFails | FIXED 51a6203 | no |
| CI-2 | Low | `scripts/smoke-test.sh` | Five roles starting at once on a small machine did not become ready within 30 seconds each | the script itself | FIXED fcc9bc6; the limit is unchanged | no |

`SpannerOutageTest.aLongScanIsNotCutOff` failed once on GitHub because of CI-1. It can still fail if the emulator needs more
than a second for its first piece, which happened here with the emulator held to 0.3 of a CPU. The test was not changed.

```text
CI-1  aScanThatArrivesSlowlyIsNotCutOff: DEADLINE_EXCEEDED: CallOptions deadline exceeded after 0.999906250s
CI-2  FAILED: http://localhost:32769/actuator/health/readiness did not answer
```

## Round 3

| Id | Severity | Where | Failure scenario | Test | Status | Sign-off |
|---|---|---|---|---|---|---|
| R3-1 | Medium | `SpannerLedgerDifferences:73` | An explanation covered what the row said at that moment and not what staff had read, so it could hide a loss that nobody had seen | LedgerCheckTest.staffExplainOnlyWhatTheyHaveRead, SpannerStoresTest.anExplanationCoversOnlyWhatWasExplained, WebEdgeTest.staffExplainADifferenceWithTheLedger | FIXED 7a5c7fd | yes |
| R3-2 | Medium | `LedgerCheck:105` | An explained payment that changed while the ledger did not answer was never compared again | LedgerCheckTest.anExplainedPaymentThatCannotBeReadIsComparedLater | FIXED d3f665a | yes |
| R3-3 | Medium | `SpannerOutbox:60` | The search for partitions with work took a time that grew with the square of a blocked backlog. At 24,000 messages it hit the limit, and nothing at all was delivered | SpannerOutboxTest.aLongBlockedBacklogDoesNotHideWhatIsReady | FIXED dd8dae9 | no |
| R3-4 | Low | `EachPieceInTime:82` | Every finished query stayed in memory until its limit | EachPieceInTimeTest.aFinishedCallLeavesNoTimerBehind, aCallThatIsRefusedAtOnceLeavesNoTimerBehind | FIXED 1b262ba | no |
| R3-5 | Low | `EachPieceInTime:75` | A query could be cancelled as unanswered when it was our side that had paused | EachPieceInTimeTest.aSlowReaderIsNotTakenForASilentDatabase | FIXED e2cbe63 | no |
| R3-6 | Low | `docs/operations.md:16` | It promised two minutes for all interrupted work. An interrupted job waits up to 30 | none; text only | FIXED 67e1165 | no |
| R3-7 | Low | `LedgerCheck:63` | One payment that this release cannot read ended the comparison and the drift repair for all others | SpannerStoresTest.aPaymentThatCannotBeReadDoesNotHideTheOthers | FIXED 17fd296. The run still fails at its end, so it is repeated and the alert stays | no |

Line numbers are those of the reviewed version, `5f16b3c`.

R3-1 made the text that staff read a required part of the call. The existing tests that explain a difference now
pass it; what they assert is unchanged.

### Proof: each test before its fix

```text
R3-1  staffExplainOnlyWhatTheyHaveRead: nobody has read about the loss ==> expected: <1> but was: <0>
R3-2  anExplainedPaymentThatCannotBeReadIsComparedLater: expected: <1> but was: <0>
R3-3  aLongBlockedBacklogDoesNotHideWhatIsReady: execution exceeded timeout of 4000 ms by 1834 ms
R3-4  aFinishedCallLeavesNoTimerBehind: it keeps the whole call in memory until the limit ==> expected: <0> but was: <1>
R3-5  aSlowReaderIsNotTakenForASilentDatabase: expected: <false> but was: <true>
R3-7  aPaymentThatCannotBeReadDoesNotHideTheOthers: IllegalArgumentException before the last payment was seen
```

## Sign-off

On 2026-12-26 the owner accepted all changes up to `bf1a915` ("I'm fine with all the changes"). That covers every row
above that says "yes" under Sign-off. Later rows need their own. It is not a request to merge.

## Round 4

| Id | Severity | Where | Failure scenario | Test | Status | Sign-off |
|---|---|---|---|---|---|---|
| R4-1 | High | `SpannerTransferRepository:77`, `:83`, `:89`, `SpannerIncomingCreditRepository:64` | The staff queues and overdue counts compared every payment ever made with every one that waits. With 20,000 finished and 200 open they hit the time limit on every run, and four alerts could not fire. Measured on the emulator; Cloud Spanner may plan the old query better | SpannerManyRowsTest, all three | FIXED 15a0165 | no |
| R4-2 | Medium | `LedgerCheck:79`, `PaymentsScheduler:171` | One unreadable transfer ended the comparison and the repair before they reached the credits. R3-7 was incomplete | SpannerStoresTest.aTransferThatCannotBeReadDoesNotKeepTheCreditsFromTheJobs | FIXED 42c58ff | yes |
| R4-3 | Low | `SpannerTransferRepository:76`, `SpannerIncomingCreditRepository:62` | One unreadable open payment fails the whole staff queue and its count | none | DEFERRED: it needs a way to show staff a payment that cannot be read. `NobodyIsCounting` fires, and it takes a roll-back that `docs/operations.md` warns against | no |
| R4-4 | Low | `PaymentsScheduler:128` | While screening or the account directory hung, payments that need neither waited behind those that do | SlowDependencyTest, both | FIXED 6526c52 | no |

Line numbers are those of the reviewed version, `bf1a915`.

### Proof: each test before its fix

```text
R4-1  theTransfersThatWaitAreFoundAmongManyFinishedOnes: timed out after 60 seconds
      theCreditsThatWaitAreFoundAmongManyFinishedOnes: timed out after 60 seconds
      theDisputedTransfersAreFoundAmongManyFinishedOnes: execution exceeded timeout of 4000 ms by 564 ms
R4-2  aTransferThatCannotBeReadDoesNotKeepTheCreditsFromTheJobs: not compared ==> expected: <true> but was: <false>
R4-4  both: it waits behind payments that have nothing to do with it ==> expected: <true> but was: <false>
```

The store in the R4-4 tests has no order, so on the old code about one run in twenty passes by luck. On the fixed code
the order does not matter.

## Round 5

| Id | Severity | Where | Failure scenario | Test | Status | Sign-off |
|---|---|---|---|---|---|---|
| R5-1 | High | `SpannerOutbox.rows` | Reading a partition compared each of its messages with all of them. With 4,000 waiting it hit the time limit on every run, so nothing was delivered from that partition any more. R3-3 had fixed only the query that finds the partitions | SpannerOutboxTest.aLongBacklogInOnePartitionIsStillRead | FIXED 4f16144 | no |
| R5-2 | Medium | `ResolveAttempt` | Staff look into a payment without an answer. Meanwhile its provider says failed, then paid. Their decision closed that contradiction, which nobody had seen, and with it the only sign of a loss | StaffTransferTest.whatStaffFoundOutEarlierDoesNotCloseADisputeTheyHaveNotSeen | FIXED 3b865d6 | yes |
| R5-3 | Medium | `PaymentsScheduler.eachStateByItself` | A payment that got stuck after a recovery pass began waited until the slowest state of that pass had finished. R4-4 was incomplete | SlowDependencyTest.aTransferThatGetsStuckDuringASlowPassIsRecovered | FIXED 99f5549 | no |
| R5-4 | Low | `RejectIncomingCreditCommand` | A reject with an actor of 500 characters was answered with 500 and not 400 | SpringApiMockMvcTest.aRejectWithAnActorThatIsTooLongIsRefused | FIXED efd1c27 | no |
| R5-5 | Low | `V0003__provider_messages.sql:12` | A refused provider message that nobody handles is deleted after 90 days | none | DEFERRED: how long to keep them is for the owner, see D13. `docs/operations.md` states the limit since 727d0cb | no |
| R5-6 | Low | `StaffTransferController`, `StaffCreditController` | The staff lists end after 100 or 200 rows and cannot be paged or filtered | none | DEFERRED: a new feature. The oldest come first and the counts are complete | no |
| R5-7 | Low | `README.md:154` | "At most 32 at once" was no longer true since R4-4 | none, text | FIXED 99f5549 | no |
| R5-8 | Low | `ReturnFlow.cancelReturn`, `ReturnFlow.resolveReturn` | If staff cancel a return at the moment others record it as paid, its money can be set aside for a cancelled return | none | DEFERRED: traced and not reproduced. The ledger comparison reports it, and giving the credit back again uses the same money | no |

Line numbers are those of the reviewed version, `79da77c`.

R5-2 made the reason that staff read a required part of the call. The existing tests that resolve an attempt now
pass it; what they assert is unchanged.

### Proof: each test before its fix

```text
R5-1  aLongBacklogInOnePartitionIsStillRead: execution exceeded timeout of 4000 ms by 14968 ms
R5-2  whatStaffFoundOutEarlierDoesNotCloseADisputeTheyHaveNotSeen: expected: <Unchanged> but was: <Applied>
R5-3  aTransferThatGetsStuckDuringASlowPassIsRecovered: it waits behind payments that have nothing to do with it ==> expected: <true> but was: <false>
R5-4  aRejectWithAnActorThatIsTooLongIsRefused: Status expected:<400> but was:<500>
```

## Round 6

| Id | Severity | Where | Failure scenario | Test | Status | Sign-off |
|---|---|---|---|---|---|---|
| R6-1 | High | `ProviderBulkhead.query`, `PaymentsScheduler.runStatusChecks` | A provider that takes about a second to answer had most of its pending payments passed over on every run, and always the same ones: 89 of 600 were ever asked about. Their money stayed held until staff came after a day or more | ScheduledWorkTest.aSlowProviderIsAskedAboutEveryPayment, ScheduledWorkTest.aProviderThatHangsDoesNotDelayTheQuestionsToAnother, SpannerStoresTest.whatIsLongestDueIsAskedFirstAndEachProviderIsKnown | FIXED 483da49 | no |
| R6-2 | Medium | `ResolveAttempt.obstacle` | Staff read that a provider gave no answer. It then accepts the payment, and staff record "not paid". The money was released or sent again while the first provider could still pay. R5-2 was incomplete | StaffTransferTest.whatStaffFoundOutEarlierDoesNotOverrideAProviderThatHasAcceptedSince | FIXED 3cad656 | yes |
| R6-3 | Low | `LedgerCheck.compare` | Behind 1,000 older differences, one that had been put right was never compared again and stayed open | LedgerCheckTest.aDifferenceThatIsGoneIsClosedHoweverManyOlderOnesThereAre | FIXED c3a6d1b | no |
| R6-4 | Low | `ProviderMessageFilter` | A provider got its 4xx before the message was marked for staff. If marking failed, nobody would have seen it | ProviderMessageFilterTest.aRefusalIsNotSentBeforeStaffCanSeeIt | FIXED 84e262d | no |

Line numbers are left out; the reviewed version is `048ef6e`.

### Proof: each test before its fix

```text
R6-1  aSlowProviderIsAskedAboutEveryPayment: expected: <30> but was: <4>
      aProviderThatHangsDoesNotDelayTheQuestionsToAnother: it waits for a provider that has nothing to do with it ==> expected: <true> but was: <false>
      whatIsLongestDueIsAskedFirstAndEachProviderIsKnown: written with the fix; it fails when the order is taken out
R6-2  whatStaffFoundOutEarlierDoesNotOverrideAProviderThatHasAcceptedSince: expected: <Unchanged> but was: <Applied>
R6-3  aDifferenceThatIsGoneIsClosedHoweverManyOlderOnesThereAre: expected: <1000> but was: <1001>
R6-4  aRefusalIsNotSentBeforeStaffCanSeeIt: the provider has its 4xx, and nobody will look at the message ==> expected: <false> but was: <true>
```

## Round 7

| Id | Severity | Where | Failure scenario | Test | Status | Sign-off |
|---|---|---|---|---|---|---|
| R7-1 | High | `IntentDelivery:62`, `OutboxRelay` | The relay tells terminals about credits and also delivers money. A terminal that never answers held its partition for ever, and enough of them stopped every posting to the ledger and the shutdown | SlowDependencyTest.aTerminalThatHangsDoesNotKeepPostingsFromTheLedger | FIXED babbaac | no |
| R7-2 | Medium | `TransferController`, `MerchantCreditController`, `ProviderCallbackController` | A client that asked for another format than JSON got 406 after its payment had been made. If it then paid with a new key, it paid twice | WebEdgeTest.aClientThatWantsAnotherFormatIsNotToldThatItsPaymentFailed | FIXED 44c27a8 | no |
| R7-3 | Low | `ResolveAttempt:84`, `TransferAttention.Reason` | "Failed, and the money has left" looked like no answer. Staff did not see it, and an older decision gave the money back. R6-2 was incomplete | StaffTransferTest.whatStaffFoundOutEarlierDoesNotOverrideAProviderThatSaysTheMoneyLeft | FIXED bead8dc | yes |
| R7-4 | Low | `StatusChecks`, `ProviderBulkhead.query` | While recovery had the status slots of a provider, a run of status checks went through its whole list and asked about none. Each counted as a refused payment and paged somebody | ScheduledWorkTest.statusChecksWaitForASlotThatIsTakenAndSkipNoPayment | FIXED 7b13d0b | no |
| R7-5 | Low | `README.md:243` | It promised an alert for every metric, and two have none | DocumentedNamesTest.everyMetricInTheReadmeHasAnAlertOrIsNamedAsOneWithout | FIXED b4d2f3d | no |
| R7-6 | High | `FormanceCoreBanking.exchange` | Found by the fixer while looking for R7-1 elsewhere. On Java 25 the time limit of a ledger call ended with the first bytes of the answer. A ledger that stopped in the middle of one held the call for ever, with the same result as R7-1 | LedgerAnswerTest.anAnswerThatNeverEndsIsGivenUp | FIXED a044bb8 | yes |

Line numbers are those of the reviewed version, `8afd1f0`.

### Proof: each test before its fix

```text
R7-1  aTerminalThatHangsDoesNotKeepPostingsFromTheLedger: it waits behind payments that have nothing to do with it ==> expected: <true> but was: <false>
R7-2  aClientThatWantsAnotherFormatIsNotToldThatItsPaymentFailed: Status expected:<200> but was:<406>
R7-3  whatStaffFoundOutEarlierDoesNotOverrideAProviderThatSaysTheMoneyLeft: expected: <Unchanged> but was: <Applied>
R7-4  statusChecksWaitForASlotThatIsTakenAndSkipNoPayment: expected: <10> but was: <0>
R7-5  everyMetricInTheReadmeHasAnAlertOrIsNamedAsOneWithout: expected: <[]> but was: <[payments.command, payments.outbox.messages]>
R7-6  anAnswerThatNeverEndsIsGivenUp: execution timed out after 3000 ms
```

## Round 8

| Id | Severity | Where | Failure scenario | Test | Status | Sign-off |
|---|---|---|---|---|---|---|
| R8-1 | High | `SpannerOutbox.backlog`, `SpannerOutbox.failing`, `ops/alerts.yml` | One terminal that is switched off paged "postings have not reached the ledger" and kept it firing, so a posting that was really stuck raised no new alert. A hundred of them pushed it off the staff list | OutboxContract.onlyMoneyCountsAsMoneyThatIsLate, OutboxContract.aFailingPostingIsListedBeforeOlderMessagesOfOtherKinds, both on both stores, and "a terminal is switched off" in `ops/alerts.test.yml` | FIXED bc171fa | no |
| R8-2 | Medium | `IntentDelivery`, `AcceptanceRequested` | A terminal was asked for ever, also after the money had gone back to the payer | SlowDependencyTest.aTerminalIsNotAskedAfterTheDeadline | FIXED fa6e1f5 | no |
| R8-3 | Low | `BoundedTerminals.notifyAcceptanceRequested` | A terminal call that ignores its time limit gave its room back while it still ran, so the limit on such calls did not hold. R7-1 was incomplete | SlowDependencyTest.aTerminalCallKeepsItsRoomUntilItHasReallyEnded | FIXED b8e6358 | no |
| R8-4 | Low | `docs/operations.md`, `FailingPostingResponse` | The runbook did not say that a posting made by hand needs the key as its reference. Without it the payment never finishes | OutboxContract.aFailingPostingSaysWhatToBookByHand | FIXED bc171fa | no |

Line numbers are left out; the reviewed version is `e6d7a76`. R8-1 and R8-4 share a commit because they change the same list.
Nobody independent has reviewed these four fixes: the budget is spent.

### Proof: each test before its fix

```text
R8-1  onlyMoneyCountsAsMoneyThatIsLate: no money waits ==> expected: <true> but was: <false>. Its assertions were then changed to
      zero or not zero, because Spanner stamps rows with real time; in that form it fails on Spanner with the old query put back
      aFailingPostingIsListedBeforeOlderMessagesOfOtherKinds: expected: <[money:...]> but was: <[terminal:...]>
R8-2  aTerminalIsNotAskedAfterTheDeadline: expected: <1> but was: <2>
R8-3  aTerminalCallKeepsItsRoomUntilItHasReallyEnded: expected: <BulkheadRejectedException> but was: <ProviderTimeoutException>
R8-4  written with the fix: before it, the list had no such field
```

## Sign-off of rounds 4 to 8

On 2026-12-27 the owner asked for PR #16 to be merged as described. That is taken as the sign-off of R4-2, R5-2, R6-2, R7-3, and R7-6.

## After the loop

An independent review of `093844d` found no Critical and no High, and these two. The owner asked for both to be fixed and merged.

| Id | Severity | Where | Failure scenario | Test | Status | Sign-off |
|---|---|---|---|---|---|---|
| X-1 | Medium | `docs/operations.md`, `FailingPostingResponse`, `LedgerCheck`, `FormanceCoreBanking.receipt` | The guide did not say which accounts a posting made by hand needs. A wrong guess charged the customer twice, and the ledger check compared neither account. A wrong unit made it fail without saying why. R8-4 was incomplete | HandPostingTest (5), LedgerCheckTest.aPostingBetweenOtherAccountsIsADifference, LedgerRequestTest (4) | FIXED 52a507b | given in advance |
| X-2 | Medium | `OutboxRelay`, `OutboxPort.partitionOf` | A slow ledger took every delivery and every partition, so merchants were not asked in time. R7-1 was fixed in one direction only | OutboxRelayTest.aSlowLedgerDoesNotKeepOtherMessagesWaiting, OutboxRelayTest.aSlowTerminalOrViewDoesNotKeepMoneyWaiting | FIXED 36d21aa | no |
| X-3 | Low | `BoundedTerminals`, `MapReturnStrategies` | Nothing refused a terminal call or a return of Egypt or South Africa inside a command. A later change that made one there could have paid a return twice after a conflict. No command did | CommandRunnerTest.askingATerminalInsideACommandIsRefused, CommandRunnerTest.sendingAReturnInsideACommandIsRefused (2) | FIXED, this commit | given in advance |

X-3 was not in that review. It was found when the owner asked where the architecture document's claim is enforced.

Found by the fixer on the way and fixed with X-1: a posting that somebody undid in the ledger still counted as booked, and a hand-made
release of a rejected transfer was not compared at all.

Known limit: for write-offs, returns that were sent, and their reversals the check compares balances and not both accounts, because
their keys carry a version that the payment does not keep.

### Proof: each test before its fix

```text
X-1  HandPostingTest: 4 of 4 failed (another source, another destination, another unit, undone). whatStaffAreShownIsWhatThePaymentNeeds,
     LedgerRequestTest, and the test in LedgerCheckTest were written with the fix
X-2  both: it waits behind messages that have nothing to do with it ==> expected: <true> but was: <false>
X-3  3 of 3 failed: nothing was refused
```
