# ADR-0069: after a failed compensation only the service restart still runs

Status: accepted · Date: 2026-12-13 · Spec: §6.4 · GA review #391, #396 · Follows ADR-0009

## Context

ADR-0009 ends a rollback at the first compensation that fails. A cascade hotfix rollback on Windows (and any run whose later-undone step failed to restore) therefore left the server stopped: the restart is the compensation of the stop step, which comes earlier in the plan and so is compensated last.

## Decision

- `Step.compensationSafeAfterFailure()` (default false) marks a step whose compensation does not depend on an earlier compensation having succeeded.
- When a compensation fails, the runner goes on through the remaining steps in reverse order, runs only the steps with that mark, and logs a WARN for each one it skips. The compensation of a stop-service step (the restart) is the only one marked.
- The run still ends with exit 4. The reported cause is that of the first failure; a later failure is appended ("; then <step>: <cause>").

## Consequences

A rollback that stops half way no longer leaves the server down when the restart can succeed. The server may be started on files that a skipped compensation did not restore; the exit 4 message and the WARN lines name what was left, and the operator restores it by hand. A step is marked only after checking that its compensation reads nothing an earlier compensation restores.
