# ADR-0074: the webapp backup always leaves locked files out

Status: accepted · Date: 2026-12-16 · Spec: §10.2 step 6, §10.4 · Supersedes the opt-out in ADR-0045 · GA review #431 (guided upgrade without `--no-skip-locked-files`)

## Context

ADR-0045 made skipping locked files the default and kept `--no-skip-locked-files` for an in-place upgrade, where the backup is the only copy of the old webapp. The operator guide told in-place upgrades to pass it, and the guided menu never asked, so a menu upgrade could not choose it. The files that trigger this are the Bitronix transaction journals (`transactionBtm1.tlog`, `transactionBtm2.tlog`) that the running server locks for as long as it is up; they are runtime state, and failing a backup of twelve minutes for them stops every upgrade of a server that has used a Virtual Data Source.

## Decision

The maintainer decided on 2026-12-16 that an upgrade always skips locked files. `jrsctl upgrade` passes `skipLockedFiles = true` whatever its flags. `--skip-locked-files` stays accepted and changes nothing. `--no-skip-locked-files` stays accepted, is ignored and prints a warning on standard error, so command lines written for 2.5.0 to 3.0.0 do not break; giving both is no longer a usage error. The plan always carries the warning; each skipped file is still named in the step output and in `<archive>.skipped`.

The operations layer keeps its `skipLockedFiles` option, and `PlanRegistry` still reads a stored run without the key as "do not skip", so `runs recover` of a run planned before this change rebuilds the plan it fingerprinted.

## Consequences

- An in-place upgrade can finish with a backup that lacks files nobody asked to leave out. They are listed, and a point-B restore does not recreate them.
- The guided menu needs no question about it (#431, group 299).
- This covers the webapp and buildomatic archive only. Other tree copies (the side-by-side copy, a point-B restore) are unchanged and still fail on a file they cannot read.
