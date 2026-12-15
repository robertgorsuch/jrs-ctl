# ADR-0073: release and hotfix signing keys are separate

Status: accepted (code and documents); the hotfix key itself is supplied by the maintainer · Date: 2026-12-14 · Spec: §11.1, §19 Q4 · GA review group 31 (#414) · Completes the proposal in ADR-0068

## Context

One Ed25519 key, `jaspersoft-publisher`, signed release archives in CI and was also the built-in trusted signer of hotfix bundles. A hotfix bundle replaces jars under `WEB-INF/lib` with the service stopped, so whoever can sign one can run code inside every JasperReports Server that trusts the key. The private half also existed on a workstation, and any workflow on a tag could read the repository secret.

## Decision

- Two keys, two jobs.
  - **Release key** (`jaspersoft-publisher`, fingerprint `245731f29b662027`): signs release archives, checksums and the SBOM. Its private half is the `JRSCTL_SIGNING_KEY` secret of the protected GitHub environment `release` (a reviewer is required, deployment limited to `v*` tags). `KeyRing` no longer trusts it for anything: a hotfix bundle signed with it is refused. The public key stays in the jar so the fingerprint and past releases stay checkable.
  - **Hotfix key** (`jaspersoft-hotfix`, resource `keys/jaspersoft-hotfix.pub`): the only bundled signer of hotfix bundles. Its private half is held offline by the named hotfix signer and is never in CI or a repository.
- Both names are reserved: `keys add` and `keys remove` refuse them, and a file by either name under `keys/trusted/` is ignored. `keys remove jaspersoft-hotfix --revoke` and `--restore` work as ADR-0068 describes, for the hotfix key; `--revoke` on any other name is a usage error. An installation that already revoked `jaspersoft-publisher` loses nothing: the marker is now unused.
- The maintainer generated the hotfix pair on 2026-12-14 (fingerprint `3aa2cbc21df2fb2d`); the resource carries its public half. Were the resource a placeholder comment, `KeyRing` would trust no bundled key, so no bundle would verify as Jaspersoft's (fails safe), and the release job refuses a tag in that state.
- Rotation and revocation are written in `docs/security.md`: a leak of the release key does not touch bundle verification and is handled by a new release and a published withdrawal; a leak of the hotfix key is handled by `--revoke` per installation and a new key in the next release.

## Consequences

- A leaked release key no longer yields code execution on installations. The hotfix key now carries that risk alone and is kept out of CI.
- Bundles built before this change with the release key (demo bundles) no longer verify as Jaspersoft's; they verify only if their signer is added with `keys add`.
- Revocation is still local to an installation and is not distributed.
- Open for the maintainer: generate the hotfix key pair offline (`jrsctl keys generate`), commit only the public half, create the `release` environment with a reviewer and a tag rule, and move the secret into it.
