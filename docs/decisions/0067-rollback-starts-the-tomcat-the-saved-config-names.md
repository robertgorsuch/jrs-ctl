# ADR-0067: a side-by-side rollback starts the Tomcat the saved `config.yaml` names

Status: accepted · Date: 2026-12-12 · Spec: §10.2 · GA review blocker 7 · Follows ADR-0049, ADR-0062, ADR-0063

## Context

ADR-0063 makes `point-config-at-target` move `server.installDir` to the new Tomcat on a WAR install. The next jrsctl process therefore binds its service runtime (`rt`) to the new Tomcat. `upgrade rollback` planned in that process stopped the new Tomcat correctly (ADR-0062) but then started and waited on `rt`, which is the same new Tomcat. The rollback reported success against the wrong server and the old one stayed down. The existing rollback test planned with the pre-run services, so it never saw this.

## Decision

- The start and wait-for-server steps of a rollback use a runtime bound to the `server.installDir` of the `config.yaml` saved before the upgrade (the file `restore-jrsctl-config` puts back), when the current configuration names the run's new Tomcat.
- When that Tomcat cannot be found (no saved config, unreadable, or the same directory), planning the rollback is refused with a precheck failure that names the new Tomcat and the manual steps. Nothing is changed. Starting the new server and reporting success is the worse outcome.
- Bundled installs, in-place runs and runs whose configuration still names the old Tomcat are unchanged.

## Consequences

Side-by-side rollback is automated for WAR installs again. The stop-service compensation still restarts the upgraded Tomcat, which is the state before the rollback. Only fakes test this; no live side-by-side rollback has been run.
