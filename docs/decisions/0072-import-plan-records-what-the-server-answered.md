# ADR-0072: An import plan records what the server answered

Status: accepted (maintainer, 2026-12-14)

## Context

GA review #65: `runs recover` rebuilds the plan of an interrupted import from its stored arguments, and `planImport` asks the server while it plans: its identity, its capabilities (which choose the REST or vendor strategy) and whether each snapshot folder and new root exists (which decide whether a pre-import snapshot step and a remove-new-content step exist). After a crash the server is usually down, so the rebuild failed or, worse, would have decided differently.

## Decision

1. While planning, every question to the server goes through one adapter. For a fresh plan it writes the three answers down (`ServerInputs`); `recordedServerInputs(plan)` returns them as JSON.
2. `jrsctl import` stores that JSON in the run's arguments as `serverInputs`.
3. For recovery, `PlanRegistry` hands the stored JSON to `planImportRecovering`, which plans through a replaying adapter that answers only from the recording and refuses, naming the question, any it never saw. The server is not contacted.
4. A run stored without `serverInputs` (earlier versions) plans against the live server as before.

## Consequences

- The recovered plan makes the decisions the confirmed plan made, by construction rather than by re-deriving them from a server that may have changed or be gone.
- The recording holds version facts and repository URIs, no credentials.
- Anything `planImport` later asks beyond identity, capabilities and `resourceExists` must be added to `ServerInputs`; the replaying adapter fails loudly (and the test names it) rather than guess.
- Steps still contact the server when they run; only planning is covered.
