# ADR-0071: Rollback is journalled before it runs

Status: accepted (maintainer, 2026-12-14)

## Context

The GA review (#418 items #35, #36, #38) found three ways a run's journal misdescribed its state.

- Nothing was journalled when a compensation started. A crash or a shutdown halt inside the first compensation left a journal that read as a forward failure, so `runs recover --resume` could continue forward over a half-undone step.
- `SKIPPED` is written only while rolling back, yet the resume index counted it as a completed step.
- A mutating irreversible step that failed part-way was skipped during rollback and the run ended exit 3 ("rolled back"), though the partial work stood.

## Decision

1. A new step state `COMPENSATING` is appended to `step_transitions` before a non-irreversible compensation runs. The column is free text, so no migration is needed.
2. `Recovery.resume` refuses when any step is `ROLLED_BACK`, `ROLLBACK_FAILED`, `COMPENSATING` or `SKIPPED`, and points to `runs recover --rollback`.
3. A rollback treats a step last seen `COMPENSATING` like one last seen `ROLLBACK_FAILED`: it compensates it again. Compensations are idempotent (spec §6.1).
4. When the failing step is itself mutating and irreversible, the run ends exit 4 with that step named, after compensating the others. Irreversible steps that had already succeeded and are skipped later keep the existing behaviour (exit 3 with a `StepSkipped` event): their documented effect is meant to stand.

## Consequences

- Journals written by earlier versions contain no `COMPENSATING`; they behave as before.
- A run interrupted while compensating can no longer be resumed forward. Rolling back is the only way on, which is the safer one.
- Scripts that read exit 3 for a failed irreversible step now see 4.
- `runs abandon` lists a `COMPENSATING` step as interrupted.
