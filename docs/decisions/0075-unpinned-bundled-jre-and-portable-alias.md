# ADR-0075: the bundled JRE stays unpinned; `--portable` stays a documented alias

Status: accepted · Date: 2026-12-16 · Spec: §13, §9.1 · GA review #431 (group 248, group 293)

## Context

Two items of the 3.0.0 release checklist asked for a decision. The first is whether to pin the Temurin 21 runtime that `dist` bundles (a version plus a SHA-256, and a JRE component in the SBOM). The second is whether `--portable` on `export`, an older name for `--legacy-key`, is kept for 3.0.0.

## Decision

1. **The bundled JRE is not pinned.** CI takes the newest Temurin 21 patch at build time (`check-latest`, #248), and the image's `runtime/release` file records the exact version that shipped. The maintainer decided on 2026-12-16 against a pin: jrsctl has no maintenance or support commitment (#416), so a pin would leave the runtime on a fixed patch with nobody to bump it. The SBOM has no JRE component; the version is read from `runtime/release`.
2. **`--portable` stays**, documented as the older name of `--legacy-key` in `export --help` and in the 3.0.0 notes. The two cannot be combined with `--key-alias`, as before.
3. The refusal of a 1.x `console:` block says jrsctl no longer reads it (removed in 2.1, ADR-0038), not that "jrsctl 2.1" does.

## Consequences

- Two builds of one tag could differ in JRE patch level. The shipped version is recorded in each image, not in the source tree.
- A JRE security fix needs only a rebuild, not an edit.
- A later release that wants a reproducible runtime pins it in `dist/pom.xml` and `scripts/build-dist.sh` and adds the SBOM component; this ADR is then superseded.
