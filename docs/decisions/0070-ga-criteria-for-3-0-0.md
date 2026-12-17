# ADR-0070: how spec §20 "definition of done" is judged for 3.0.0

Status: **accepted** on 2026-12-15 by the maintainer, with the waivers as written below (gate 2 unless a hand run on a JDK-free machine is recorded, gate 3 including `needs-jrs`, gate 5 for the changes since 2.x, gate 6 with the replacement rule). The spec stays "Draft 1.2". Date: 2026-12-13 · Spec: §20 · GA review #237 (X4-1.7), #431

## Context

Spec §20 defines "done" by six gates, written for v1.0. The spec is still "Draft 1.2 — build contract", and a 3.0.0 release declared without saying how each gate was judged would leave the gates neither met nor waived. This ADR judges each one against what is on `main` (9cc8db0, 2026-12-13) and proposes a disposition. It decides nothing about legal matters (ADR-0010 is closed as not needed) or about the open GA blockers on #431 (the key split #414, the licence-text set #415).

## The six gates

| # | Gate (§20) | What is true now | Proposed disposition |
|---|---|---|---|
| 1 | All Phase 0–8 acceptance scripts pass on Windows and Linux CI | Every CI run executes the full `verify` on `ubuntu-latest` and `windows-latest`, acceptance included; both legs passed on `main` today. Two caveats: acceptance classes tagged `needs-jrs` / `needs-docker` are excluded by design; and the root-build job fails now and then on a Maven Central 429 and passes on a re-run. | **Met, checked at the tag.** The tag's own CI run must be green on both legs. A job that failed only on a Central 429 and passed on a re-run does not fail the gate; any other failure does. |
| 2 | Portable-archive smoke tests pass on clean VMs with no JDK | CI runs the portable smoke with no `JAVA_HOME` and a minimal `PATH`, on a Namespace runner (Linux) and a GitHub-hosted runner (Windows). Those runners can have JDKs installed, so this is a scrubbed environment, not a clean VM. Phase 7 (9 tests on Windows) runs against the built image. | **Waiver for the clean VM**, unless the maintainer runs the archive once by hand on a machine with no JDK before the tag and records the result in `docs/BUILD_STATUS.md`. |
| 3 | Recorded adapter contract suite green on every matrix row, and the `needs-jrs` live suite green on every image that exists | The recorded suite runs on every build over the 12 recording directories. Only the 10.0.0 PRO recording was captured from a real install; the other rows are synthesised from their `serverInfo` fixtures. No `needs-jrs` image exists and none is planned (spec §19 Q6), so "every image that exists" is empty. | **Waiver: `needs-jrs` is not run**, recorded here as #431 asks. The README and `docs/compatibility.md` already state the verification level per row. |
| 4 | Zero findings from secret scan and dependency audit at High or above | CI gitleaks and OWASP dependency-check (fails at CVSS ≥ 7) pass on `main`; there are 0 open Dependabot alerts. The GA review also filed 10 security advisories, still in draft; they are not scanner findings and are not part of this gate. | **Met, checked at the tag** (both jobs green on the tag run). The maintainer confirms the state of the 10 draft advisories before the tag; this ADR does not. |
| 5 | Operator guide reviewed by support engineering | Met on 2026-09-26 for the guide of the 2.x line: a Jaspersoft support engineer ran three reviews against a real installation (`docs/BUILD_STATUS.md`, "Support engineering review"). The guide has changed since, in the commands added in 2.5 to 2.9 and in the corrections made for 3.0.0. | **Met for 2.x; waiver for the changes since**, unless the maintainer arranges a new review before the tag. |
| 6 | `docs/BUILD_STATUS.md` shows no stubbed components except those deferred by ADR | Not met as written. "Stubbed or deferred components" lists features that are implemented but verified only against fakes, recordings or fixtures (network-share buildomatic, upgrade `--export`/`--test`, `rollback --restore-database`, the Linux service paths, `repository load`, `passwords`, `jobs`, `customizations scan --target-vendor`, JUnit output, rollback of a newdb run with no `upgrade.json`), and none is deferred by an ADR. | **Waiver, with a replacement rule for 3.x:** a release may ship an item that is implemented but not verified live only if the release notes list it under "Known limitations" and `docs/BUILD_STATUS.md` names the verification level. The 3.0.0 notes (draft, #464) already carry that list. |

## Decision (proposed)

- 3.0.0 is judged by the table: gates 1 and 4 are checked on the tag's CI run, gates 2, 3, 5 and 6 are waived or met as stated, and each waiver is part of this ADR.
- The spec header stays "Draft 1.2" until the maintainer chooses a new label; this ADR does not edit it. If the maintainer accepts the table, the sensible change is to relabel the spec as the 3.0 contract and add one line to §20 pointing here.
- A later release restates or reuses this table in its own ADR; nothing here carries forward by itself.

## Consequences

The release can be declared without claiming the original gates were all met. What it does claim is written down and can be checked. It does not make the unverified paths verified: a customer's first live run of an upgrade, a Linux service path or `repository load` is still that path's first live run, which the notes and README say.
