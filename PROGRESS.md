# Progress

Branch `loop/payment-correctness-2026-12-26`, baseline `14a0da3`. Budget: 8 rounds. Scores are for the trend only.

## Before the loop

| Audit | Score |
|---|---|
| 1 | 6.3 |
| 2 | 7.0 |
| 3 | 7.4 |
| 4 | 7.7 |

Baseline: 383 unit and 93 container tests passed, none skipped. 10,000 random payment histories balanced.

## Round 1

Reviewer: independent, reviewed `14a0da3`. Score 7.6: Correctness 6.5, Failure handling 7.8, Data integrity 8.0,
Architecture 8.5, Domain modelling 7.8, Tests 8.3, Security 6.5, Observability 7.0, Performance 7.3, Code quality 8.0,
CI 8.2, Docs 8.0.

- Found 12: 2 High, 4 Medium, 6 Low. Proven 9 with a failing test; 2 are gaps in tests, 1 is text.
- Fixed 11, deferred 1 (R1-8), blocked 0. One part of R1-12 rejected.
- Tests after: 398 unit and 100 container tests passed, none skipped. 10,000 random histories balanced. The alert
  tests pass, the image works in every role, and the app refuses the attack of R1-1 over HTTP.
- CI has not run: nothing is pushed until the end.
- Slip: e5007fd holds part of R1-5, see FINDINGS.md.

## Round 2

Reviewer: independent, another model than the fixer, reviewed `a397f71`. Score 8.3: Correctness 8.5, Failure handling 8.3,
Data integrity 8.6, Architecture 8.5, Domain modelling 8.4, Tests 8.3, Security 8.0, Observability 7.7,
Performance 7.6, Code quality 8.0, CI 8.0, Docs 8.6.

- Found 6: no Critical, no High, 2 Medium, 4 Low. Both Mediums proven with failing tests.
- Fixed 5, one of them only in the documentation (R2-4). Deferred 1 (R2-3). Blocked 0.
- Tests after: 402 unit and 100 container tests passed, none skipped. 10,000 random histories balanced. The alert
  tests pass, and the image works in every role.

**Not done after all.** The loop was about to stop here, but the first CI run was red. It led to CI-1, a High defect that the
reviewer had missed, and to CI-2. Both are fixed and CI is green: 402 unit and 102 container tests, the image, the alert
rules, and the vulnerability scan. The fix of CI-1 is under every database query, so round 3 reviews it.

## Round 3

Reviewer: independent, another model than the fixer, reviewed `5f16b3c`. Score 8.0: Correctness 8.0, Failure handling 7.8,
Data integrity 8.0, Architecture 8.5, Domain modelling 8.5, Tests 8.5, Security 7.5, Observability 7.8,
Performance 6.5, Code quality 8.0, CI 8.0, Docs 8.0. The reviewer measured no load.

- Found 7: no Critical, no High, 3 Medium, 4 Low. Proven 6 with a failing test; 1 is text.
- Fixed 7. Deferred 0, blocked 0.
- The container tests caught a mistake in the first version of the fix of R3-4: a connection refused at once failed with
  a NullPointerException. It has a test now and was never committed.
- Tests after: 408 unit and 104 container tests passed, none skipped. 10,000 random histories balanced. The alert
  tests pass, and the image works in every role.
- Not done: Failure handling was below 8 and Performance below 7 on the reviewed version. Round 4 follows.

## Round 4

Reviewer: independent, another model than the fixer, reviewed `bf1a915`. Score 7.8: Correctness 8.2, Failure handling 7.2,
Data integrity 7.8, Architecture 8.5, Domain modelling 8.5, Tests 8.0, Security 8.0, Observability 6.5,
Performance 6.0, Code quality 8.0, CI 8.0, Docs 8.0. It measured load: 105 payments a second with the default limits and
1,460 with raised ones, none failed below those rates.

- Found 4: no Critical, 1 High, 1 Medium, 2 Low. Proven 3 with failing tests.
- Fixed 3. Deferred 1 (R4-3). Blocked 0.
- The owner merged PR #6 during this round, at `bf1a915`. The fixes are on a new branch, `loop/many-rows-2026-12-26`.
- The first build of `main` failed because a download from the Gradle plugin site failed. The rerun passed.
- Tests after: 410 unit and 108 container tests passed, none skipped. 10,000 random histories balanced. The alert
  tests pass, and the image works in every role.
- Not done: a new High finding, and four scores below the limits on the reviewed version. Round 5 follows.

## Round 5

Reviewer: independent, another model than the fixer, reviewed `79da77c`. Score 7.7: Correctness 8.0, Failure handling 6.5,
Data integrity 8.0, Architecture 8.5, Domain modelling 8.5, Tests 8.0, Security 8.0, Observability 8.0,
Performance 5.5, Code quality 8.0, CI 8.0, Docs 8.0. It measured load: 5,400 payments over HTTP at 90 a second, 95% within
377 ms, none failed.

- Found 8: no Critical, 1 High, 2 Medium, 5 Low. Proven 4 with failing tests; 1 is text.
- Fixed 5. Deferred 3 (R5-5, R5-6, R5-8). Blocked 0.
- R5-1 was the third query that compared every row with every other. No `IN (SELECT` or `NOT IN` is left in the
  Spanner adapter. One `EXISTS` is, and it looks up the attempts of one transfer by key.
- Tests after: 413 unit and 109 container tests passed, none skipped. 10,000 random histories balanced. The alert
  tests pass, and the image works in every role.
- Not done: a new High finding, and Failure handling and Performance below the limits on the reviewed version. Round 6 follows.

## Round 6

Reviewer: independent, another model than the fixer, reviewed `048ef6e`. Score 7.3: Correctness 7.0, Failure handling 6.0,
Data integrity 8.0, Architecture 8.0, Domain modelling 8.0, Tests 8.0, Security 7.0, Observability 7.5,
Performance 6.0, Code quality 7.5, CI 8.0, Docs 7.0. It measured load: at 100 payments a second 95% finished within 420 ms and
none failed; at 400 a second, far above the default limits, 7,120 of 10,000 failed.

- Found 4: no Critical, 1 High, 1 Medium, 2 Low. Proven 4 with failing tests.
- Fixed 4. Deferred 0. Blocked 0.
- 500 payments left open by an outage of a provider that takes a second to answer were settled in 68 s. The reviewer
  measured 135 s before the fix, on the same machine.
- Tests after: 419 unit and 110 container tests passed, none skipped. 10,000 random histories balanced. The alert
  tests pass, and the image works in every role.
- Not done: a new High finding, and Correctness, Failure handling and Performance below the limits on the reviewed version.
  Round 7 follows.

## Round 7

Reviewer: independent, another model than the fixer, reviewed `8afd1f0`. Score 8.0: Correctness 8.0, Failure handling 7.0,
Data integrity 8.5, Architecture 8.5, Domain modelling 8.5, Tests 8.5, Security 8.0, Observability 7.5,
Performance 7.5, Code quality 8.0, CI 7.5, Docs 7.5. It measured load: at 100 payments a second 95% finished within 415 ms and
none failed.

- Found 5: no Critical, 1 High, 1 Medium, 3 Low. The fixer found one more High (R7-6) by looking for R7-1 elsewhere.
  Proven 6 with failing tests.
- Fixed 6. Deferred 0. Blocked 0.
- Tests after: 425 unit and 110 container tests passed, none skipped. 10,000 random histories balanced. The alert
  tests pass, and the image works in every role.
- Not done: new High findings, and Failure handling below 8 on the reviewed version. Round 8 follows, the last of the budget.

## Round 8

Reviewer: independent, another model than the fixer, reviewed `e6d7a76`. Score 8.2: Correctness 8.5, Failure handling 7.9,
Data integrity 8.6, Architecture 8.4, Domain modelling 8.5, Tests 8.7, Security 8.2, Observability 7.0,
Performance 7.6, Code quality 8.2, CI 8.2, Docs 8.1. It measured load: at 90 payments a second 95% finished within 382 ms and
none failed; at 150, above the default limits, 655 of 3,000 were not paid.

- Found 4: no Critical, 1 High, 1 Medium, 2 Low. It found no new way to lose, create, or pay money twice.
- Fixed 4: three proven with a test that failed first, and R8-4 with a test written with the fix. Deferred 0. Blocked 0.
- Tests after: 430 unit and 113 container tests passed, none skipped. 10,000 random histories balanced. The alert
  tests pass, and the image works in every role.

## Why the loop stopped

BUDGET: 8 of 8 rounds are used. The rules for DONE were not met: round 8 still found a High, and Failure handling was 7.9 on
the reviewed version, below 8. The fixes of round 8 have no independent review.

## After the loop

An independent review of `093844d` scored 7.5 and found two Mediums, X-1 and X-2. Both are fixed.

- Tests after: 437 unit and 118 container tests passed, none skipped. The alert tests pass.
- While X-1 was being fixed, `LedgerContract.aLossIsNoMoneyToPayWith` caught a slip that would have reopened R1-1. It was never committed.
- Nobody independent has reviewed these two fixes.
