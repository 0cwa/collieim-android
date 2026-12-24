# Historical rebase-grade validation (2026-12-24)

Rebase burden is an advisory structural grade. Grade confidence, the
probability of additional textual merge work, and the number of conflicts
already in the fork are different quantities.

## Frozen backtest

* History: `c6171965bb01480c0d33d11b2a1a1576fc1d37b0` (558 PRs).
* Mask/recovery implementation: `72cfbb03e046af12bdd52009ce08b34141b5721f`.
* Magnitude endpoint implementation: `28ed72c404359cf61a54ce42d756c2941a55dbca`.
* Observations SHA-256: `4a197ac9b70f86cadf777123c62483e57aa879df6f8fba99bf3269125da27bfd`.
* 169 baseline recovery/integration checks, 764 single-lineage masks
  (382 PRs), 674 paired merge-tree replays, eight actual integration-resolution
  receipts. All completed after invocation retries.
* For 167 formerly ungradeable ordinary PRs, 162 had two reachable release
  snapshots and five had only one. Recovered snapshots are not exact recorded
  integrations. None is promoted to an exact S or A+.

The exact-baseline subset provided 486 agreement observations and 485
measurable conflict-work observations. A positive conflict-work outcome means
a new conflicted path or a longer textual conflict body on an existing path.
Unchanged opaque conflicts do not count as added work; newly unreadable or
unmeasurable changes are not silently labelled negative.

## Calibration experiment

Mask an available recorded lineage, compute the observable grade, and compare
with the full-evidence grade. For conflict-work predictions, compare the
accepted PR against its original base with the same subsequent upstream
revision. Train only on completed upgrade windows reachable at the PR origin;
evaluate on later windows, not shuffled PRs. Equal-weight upgrade windows,
minimum two training and two validation windows, and 12 examples in each
partition avoid treating dozens of correlated PRs as independent upgrades.

The experiment only supported four grade/lineage strata under those minimums:

| Endpoint | Observed lineage/grade | Held-out PRs | Held-out upgrade windows | Result |
|---|---|---:|---:|---|
| Full-grade agreement | Molly B | 26 | 2 | All 26 exactly B; smoothed within-one-grade estimate 95% |
| Full-grade agreement | Molly S | 24 | 3 | All 24 exactly S; conservative provisional A floor is two grades away, so smoothed within-one-grade estimate only 10% |
| Added textual conflict work | Signal B | 24 | 2 | No observed positives; smoothed estimate 5% |
| Added textual conflict work | Signal S | 25 | 3 | No observed positives; smoothed estimate 5% |

These exploratory smoothed percentages are not forecasts suitable for the
production PR comment: only one Molly upgrade window was available for
Molly conflict-work / Signal-only agreement validation, and no recovered
historical PR matched the recorded-only agreement strata. A range of S–S
from the second experiment is not permission to award S on partial evidence.
Do not infer a 0% probability from zero observed events.

Consequently, publish historical **observed** percentages with the actual
denominator, grade-specific measured upgrade count, unknown count and a
single-window warning. Suppress the track record if its frozen history is not
reachable from the PR origin. Keep structural confidence separate; report
unavailable calibrated confidence for provisional estimates until additional
independent upgrade windows support their evidence class. Revisit this
experiment after further Signal and Molly integrations, retaining the
chronological split and provenance. No grading or merge-gate thresholds
change.
