# ADR-0068: the bundled publisher key can be revoked per installation; release and hotfix keys should be separate

Status: accepted for the revocation; the key split is accepted in ADR-0073, which renames the revocable key to `jaspersoft-hotfix` · Date: 2026-12-13 · Spec: §19 Q4 · GA review group 31 (#414)

## Context

The release signing key is the bundled `jaspersoft-publisher` key. It signs release archives and is also the built-in trusted signer of hotfix bundles, and `KeyRing` refused to remove it. If the private key leaks, an attacker can sign a hotfix that every installation verifies without `--allow-unsigned`, and an operator had no way to stop trusting it. Custody, rotation and revocation of the private key are not written down (spec §19 Q4 is open).

## Decision

- An installation can stop trusting the bundled key: `jrsctl keys remove jaspersoft-publisher --revoke` writes the marker `keys/trusted/jaspersoft-publisher.revoked`; `KeyRing` then leaves the bundled key out of `list()` and `verify`. `--restore` deletes the marker. Both are audited. `keys remove jaspersoft-publisher` without a flag is still refused, and `keys add` still refuses the name.
- `docs/security.md` documents rotation and revocation: how an operator revokes, and that a rotated release key reaches installations only in a new jrsctl release, so an installation that revoked the old key must add the new public key with `keys add`.
- Proposed, not implemented: a separate hotfix signing key from the release key, with the private halves held in protected CI environments. This needs new key material and CI secrets, which the maintainer generates; until then the two roles share one key.

## Consequences

An operator who learns of a leak can cut trust on their own, without waiting for a release. The risk before that is unchanged: a leaked key still signs bundles that unrevoked installations accept. Revocation is local to the installation and is not distributed.
