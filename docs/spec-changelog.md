# jrsctl spec changelog

## Draft 1.2 amendment — 2026-12-17 (`jrsctl home harden`; the writable-home remediation; #531)

- §5.1: `jrsctl home harden [--json]` makes an existing home and its `keys/trusted` folder private to the folder's owner, as a new home is made (`OwnerOnlyFiles.restrictDirectoryToOwner`). It reads the result back with the refusal's own test and exits 2 when a folder is still writable by others. It does not open the home through the refusal, so it can repair a home made by jrsctl 2.x.
- The refusal of a writable home names `jrsctl home harden`. Its manual Windows command now grants the folder's owner (the account the check accepts) with SYSTEM and Administrators, removes Users, Authenticated Users and Everyone, and quotes every argument so cmd and PowerShell run it alike. The 3.0.0 text granted `%USERNAME%`, which PowerShell does not expand and the check does not accept unless that account owns the folder, and it dropped SYSTEM and Administrators.

## Draft 1.2 amendment — 2026-12-17 (disclaimer; no company name or copyright)

- Header: the spec's owner is the jrsctl maintainer, not Jaspersoft Product Management.
- `--version` prints `jrsctl <version>` and `--help`'s header `jrsctl - JasperReports Server lifecycle tool`, with no vendor line; `Version.vendor()` and the `vendor` property are removed. README, `SECURITY.md`, the operator guide and the image `README.txt` carry the maintainer's "AS IS" disclaimer (no warranty; not an Actian or HCLSoftware product; no Actian support or maintenance agreement; no maintenance, updates, or support). The copyright line names the jrsctl contributors, not Actian Corporation; conduct reports go through GitHub's private reporting. `Phase0SkeletonTest` keeps the disclaimer and the absence of a company copyright notice.

## Draft 1.2 amendment — 2026-12-16 (review plugin pinned at its own source; GHSA-mp7v group 249, correction)

- The previous entry pinned `anthropics/claude-code`'s marketplace, but its `code-review` entry points at `anthropics/claude-plugins-official` on `main`, so the plugin code was not pinned; and Claude Code refused the local copy because `claude-code-plugins` is a reserved marketplace name, which failed every review run. The workflow now fetches `claude-plugins-official` at a fixed commit and loads `code-review` from a local marketplace named `jrsctl-review`.

## Draft 1.2 amendment — 2026-12-16 (recursive delete, path matching and vendor arguments; GHSA-qm83 groups 47, 48, 107)

- Recursive deletes (staging, snapshots, bundles, archives, the Tomcat cache clear, rendered configuration copies) remove an NTFS junction as a link and never empty the folder it points at.
- A Tomcat directory is found in a command line or a service definition only at path boundaries: `/opt/tomcat` no longer claims `/opt/tomcat9`'s JVM or service in stop checks and `init`.
- A vendor wrapper is not launched when an argument holds a character it cannot pass on intact (Linux: a blank or `* ? [`, also in the path of `js-import.sh`/`js-export.sh`; Windows: `"` or `%`); the step fails as not started, naming the option but not the value.
## Draft 1.2 amendment — 2026-12-16 (files keep their owner and access rules; GHSA-vgrp groups 50, 61, 67, 83, 126, 141)

- §6 file operations: a replaced file is published with the replaced file's rules already applied (before the rename as well as after it), a snapshot restore publishes each file with its captured rules, and on Linux a file new to a directory takes the owner, group and mode of a file already there instead of jrsctl's user and umask.
- `import --source-keystore` rollback puts the server keystore files back with their own mode and owner (the backup keeps them).
- The staged `default_master.properties` keeps the original's access rules (owner-only when there was none), and its temporary copy is removed when staging fails.
- An upgrade rollback gives the restored webapp folder the owner, group and mode of the folder it replaces (owner only on Windows).
## Draft 1.2 amendment — 2026-12-16 (passwords left in the target buildomatic; GHSA-vg6x groups 154, 165, 169)

- `upgrade`: with `--key-password-ref`, a new step `scrub-key-password` (vendor-upgrade phase, after `run-vendor-upgrade` and `import-events`) removes the key password jrsctl wrote into the target's `default_master.properties`. The database password stays, as the vendor buildomatic needs it; the plan warning names it.
- `write-master-properties` never takes a file that already carries jrsctl's override header as the vendor's original (a resumed run, or a package an interrupted run staged): only the part above the header is kept, and none when that part is blank.
- `upgrade --test` and a vendor-phase rollback remove the `build_conf` (or `build_conf/default`) folder the vendor rendered from the staged file when it did not exist before the run, and warn naming it when it did.
## Draft 1.2 amendment — 2026-12-16 (hotfix bundle and key ring parsing; GHSA-7g9m groups 137, 268, 269)

- `keys list` and every signature check skip a trusted key file that does not decode, with a warning naming it, instead of failing as a whole.
- Hotfix manifests: `sql[].file`, `sql[].rollbackFile` and `checks[].file` obey the same path rules as `files[].path` (no `..`, no absolute path, no drive letter).
- A bundle `SIGNATURE` over 4 KiB is not read; it counts as present but invalid (exit 7).
## Draft 1.2 amendment — 2026-12-16 (redaction gaps; GHSA-p493 groups 53, 100, 136, 231)

- §15 redaction: XML-held passwords are masked (a Spring `<property name="...password..." value="..."/>`, an element whose name holds a secret word, Tomcat's `keystorePass`/`truststorePass`), as are the password in a `scheme://user:password@host` URL and Oracle's `jdbc:oracle:thin:user/password@` form.
- `server.baseUrl` holding `user:password@` is refused at load (exit 2), pointing to `server.auth`; the URI error no longer quotes the value.
- A malformed secret reference is reported without echoing any part of it.
- A secret prompt without a console says that the answer will show and reads it as characters, not as a `String`.
## Draft 1.2 amendment — 2026-12-16 (home and owner-only hardening; GHSA-prvv groups 52, 129, 291)

- Every command refuses (exit 2, nothing changed) an existing jrsctl home, or its `keys/trusted` folder, that accounts other than the owner, SYSTEM and Administrators may write to (group or other write on Linux).
- Making a home or a secret file owner-only fails with an error when `icacls` fails or the result is not owner-only, instead of logging at DEBUG.
- Owner-only checks on Windows recognise SYSTEM and Administrators by their SIDs, so a localized Windows no longer refuses restricted secret files.
## Draft 1.2 amendment — 2026-12-16 (release and CI supply chain; GHSA-mp7v groups 246, 249)

- §11.1 release: before publishing, the release job verifies every `.sig` against the committed `jaspersoft-publisher.pub` (`scripts/VerifyArtifacts.java`) and fails on a missing or non-verifying signature.
- The Claude review workflow loads its plugin marketplace from a pinned commit of `anthropics/claude-code` instead of the moving default branch.

## Draft 1.2 amendment — 2026-12-16 (a failed passwords dry run is a refusal; GA review group 118)

- `passwords migrate`: `migrate-passwords-dry-run` runs the vendor dry run as its precheck, so a failure (database unreachable, wrong password in `default_master.properties`) ends the run as a precheck refusal, exit 2, nothing changed, instead of exit 3 reported as rolled back.

## Draft 1.2 amendment — 2026-12-16 (hotfix rollback refuses changed files and a missing database.type; GA review #85, #86)

- §8.4: `hotfix rollback` planning refuses (exit 2) when an owned file no longer holds the hash the newest hotfix of the chain left there, and when the hotfix has SQL rollback scripts but `database.type` is not set. Before, the first silently undid later changes and the second skipped the SQL rollback and reported success.
## Draft 1.2 amendment — 2026-12-16 (smoke --mutating goes through the plan executor; GA review #44)

- §12.2: `smoke --mutating` is a stored plan (`smoke.mutating`) run through the shared executor after the read-only checks pass: pending-run gate, confirmation, `--plan`, run lock, `runs recover`, and the run's exit codes. Before, it ran its own `Runner`, so an interrupted smoke blocked every mutating command without being recoverable, and it exited only 0 or 2. The folder is `/temp/jrsctl-smoke-<key>`.

## Draft 1.2 amendment — 2026-12-16 (the customization registry follows --tomcat-dir; GA review #87)

- §10.2 step 15: after `PointConfigAtTarget`, a run with `--tomcat-dir` re-keys the customization registry from the old Tomcat to the new one (`move-customization-registry`), and `upgrade rollback` moves it back. A row's snapshot is found through its stored reference, not a hash of its current path.

## Draft 1.2 amendment — 2026-12-16 (repository load re-checks its inputs on resume; GA review #88)

- §10.5: `render-config` pins the SHA-256 of `default_master.properties` in the run directory; every vendor step's precheck compares the file with the pin (or, before it, with the plan's reading), and `import-export`'s precheck hashes the export again. A resume after either changed refuses instead of running the vendor targets against the new inputs.

## Draft 1.2 amendment — 2026-12-16 (the schema marker records its server; GA review #89)

- §10.5: `schema.created` also holds the SHA-256 of the admin URL the schema was created through; a compensation whose configured admin URL hashes differently, or whose marker has no hash, refuses (exit 4) instead of dropping a schema of the same name on another server.
## Draft 1.2 amendment — 2026-12-16 (the bundled database service must belong to this installation; GA review #70)

- §12 `database-service` and the shared start/stop steps: a service is the bundled PostgreSQL only when its name mentions jasper and postgres **and** its binary (`sc qc` `BINARY_PATH_NAME`, systemd `ExecStart` path) lies under `server.installDir`, else the parent of `server.tomcatDir`; with neither set there is no companion. A leftover or foreign service no longer blocks every stop and start.

## Draft 1.2 amendment — 2026-12-16 (a vendor script that cannot start is NotStarted; GA review #69)

- §11: when the OS refuses to start a vendor script (not executable, missing interpreter), the run reports `NotStarted` with the OS's reason instead of an unhandled exception; `run-vendor-upgrade` then removes its attempt marker and, when this attempt wrote it, the snapshot set's `vendor-upgrade.started` record, so neither a resume nor a database rollback treats the database as touched.

## Draft 1.2 amendment — 2026-12-16 (stage-keystore-init follows the server's keystore; GA review #68)

- §9 step 8a: `StageKeystoreInit` writes `ks`/`ksp` from the keystore the server itself uses (`KeystoreInfo`, the server's `WEB-INF/classes/keystore.init.properties` first) and no longer copies the installed buildomatic's file verbatim, which could name another keystore; the precheck's remediation names the server's file.

## Draft 1.2 amendment — 2026-12-16 (vendor.timeoutMinutes; GA review #66)

- §5.1: `vendor.timeoutMinutes` bounds one vendor-tool run (js-export, js-import, js-ant, the upgrade scripts); absent means 120 minutes as before, 0 means no limit. A large repository's export or a samedb migration no longer has to finish within a fixed two hours.
## Draft 1.2 amendment — 2026-12-16 (organisation-relative URIs resolve under the organisation; GA review #60)

- §9.1: with `--organization`, an import's snapshot, listing and new-content rollback use the sidecar's URIs under `/organizations/<id>`, and an export's missing-URI check looks there too; before, they were read as root paths and covered the wrong subtree. `import verify` is unchanged (it has no organisation option).

## Draft 1.2 amendment — 2026-12-16 (each import plan has its own pre-import snapshot; GA review #63)

- §9.4: the pre-import snapshot is `pre-import-<archive>-<hash>-<tag>.zip`, the tag chosen when the plan is made and recorded with its server inputs, so a second import of the same archive no longer overwrites the first one's only backup and `runs recover` names the same file; a run recorded without a tag keeps the old name.

## Draft 1.2 amendment — 2026-12-16 (the snapshot re-import no longer waits on the deletions; GA review #62)

- §9.4: the snapshot anchor's compensation is safe after a failed compensation, so a new folder that cannot be deleted no longer leaves the repository partly imported; the run still ends exit 4. It refuses on its own while `ExportImportStrategy.importMayStillRun` (REST: started and no `import-settled.txt` from `import.start`'s compensation).

## Draft 1.2 amendment — 2026-12-16 (snapshot rollback: skipped when nothing was imported, undone when it fails; GA review #59, #64)

- §9.4: `ExportImportStrategy.importMayHaveStarted` says whether this run's import may have reached the repository (REST: `import-started.txt` or a task handle; vendor: `js-import-started.txt`, written before `js-import` is launched). The snapshot anchor's compensation is a logged no-op when it is false, so a refused start no longer costs a re-import (and, for the vendor strategy, a second outage).
- §9.4: when the nested re-import of the snapshot fails or is cancelled, the nested steps that ran are compensated newest first, so a nested service stop is undone and the server is running when the run ends with exit 4.

## Draft 1.2 amendment — 2026-12-16 (vendor import rollback waits for the server before REST deletions; GA review #58)

- §9.2: the vendor import's stop step, when compensated, starts the service and then waits for `serverInfo` to answer as `wait-for-server` does, so the new-content and additions rollback that follows does not fail against a Tomcat still deploying the webapp.

## Draft 1.2 amendment — 2026-12-16 (vendor import checks its inputs before the stop; GA review #57)

- §9.2: the vendor import plan gains `import.validate-inputs`, a read-only step that runs the prechecks of the steps after the service stop (archive, source keystore and tools) and resolves the source keystore password reference; it is hoisted into the precheck phase, so a bad input ends the run with exit 2 before the pre-import snapshot and the stop instead of an outage and a rollback.

## Draft 1.2 amendment — 2026-12-16 (an import rollback waits for the server task to end; GA review #55)

- §7.3, §9.4: `import.start`'s compensation, which runs before the phase's deletion and snapshot re-import, cancels a server import task still in progress or pending and waits (up to 10 minutes) for the server to report it finished or drop it; if it cannot confirm that, the compensation fails and the rollback stops before touching the repository (exit 4).

## Draft 1.2 amendment — 2026-12-16 (the import poll rides out transient failures; GA review #54)

- §7.3: the REST import poll no longer turns five transient answers in a row into a recoverable failure, whose rollback re-imported the snapshot on top of a task that could still be running; it polls through them until its timeout, which is fatal. Export and other polls keep the five-in-a-row limit.
## Draft 1.2 amendment — 2026-12-16 (customization reapply works across drives; GA review #84)

- §10 reconcile: the snapshot `plan-customization-reapply` takes before it overwrites files is based on the configured base when every file lies under it, else on the deepest directory the re-applied files share. It was widened to include the configured base, which with `--tomcat-dir` on another Windows drive shares no root with the new Tomcat, so the reapply failed.

## Draft 1.2 amendment — 2026-12-16 (point-B artefacts are forced to disk; GA review #82)

- §6.5, §10.2: the point-B full export, the webapp and buildomatic archives, their `.sha256` files and the adopted-export record are forced to stable storage before they are published (`Durability.sync`, then the rename through `Durability.move` and `syncDirectory`). A power cut after newdb dropped the database could otherwise leave no usable backup.

## Draft 1.2 amendment — 2026-12-16 (backup-keystore takes ks and ksp from different directories; GA review #81)

- §10.2 point B: `backup-keystore` bases its snapshot on the deepest common directory of `.jrsks` and `.jrsksp` instead of the keystore's own directory, so a layout where `keystore.init.properties` puts them apart is backed up and restored; files on different roots are refused with a message naming both.

## Draft 1.2 amendment — 2026-12-16 (the database restore uses the adopted export's key; GA review #79)

- §10: `adopt-full-export` records the `--key-alias` and the `--key-password-ref` reference with the export (never the password), and `reimport-full-export` passes them to `js-import` as `--keyalias` and `--keypass`; the database steps' precheck resolves the reference before the database is dropped. Without them an export encrypted with its own key failed to import on restore. A record written by an earlier version has neither and is read as before.

## Draft 1.2 amendment — 2026-12-16 (a failed database rebuild is fatal; GA review #80)

- §10: `rebuild-database` and `reimport-full-export` return a fatal failure once a buildomatic command has run. They returned a recoverable one, so the Runner compensated the restore, restarted the upgraded server over a dropped or half-built database and exited 3; now the server stays stopped and the run exits 4 naming the point-B export.

## Draft 1.2 amendment — 2026-12-16 (copy-webapp-to-tomcat refuses a running target; GA review #75)

- §10 step 9b: `copy-webapp-to-tomcat` fails its precheck while the `--tomcat-dir` Tomcat is running, starting or stopping, instead of copying into a live server that would deploy half-written files.

## Draft 1.2 amendment — 2026-12-16 (a side-by-side database restore stops the old Tomcat; GA review #74)

- §10: `upgrade rollback --restore-database` of a run into a new Tomcat stops only the new Tomcat, so an old installation started again kept running while `init-js-db` dropped its database. The plan now adds `stop-restored-service` for the Tomcat it restores.

## Draft 1.2 amendment — 2026-12-16 (hotfix preflight judges the files at run time; GA review #73)

- §5.3 step 3: `Preflight` refuses an `add` only when the path existed at plan time and still exists when the step runs, and a `replace` also when the path has gone by then. `upgrade --reapply-hotfixes` plans each apply against the old webapp, where the hotfix's added files exist, and runs it after the vendor upgrade has removed them, so the plan-time state refused every hotfix that adds a file.

## Draft 1.2 amendment — 2026-12-16 (--reapply-hotfixes is refused with --tomcat-dir; GA review #72)

- §10: `upgrade --reapply-hotfixes --tomcat-dir` exits 6 at plan time. The embedded hotfix plans write to the configured installation, so the new Tomcat lacked the hotfixes recorded as re-applied and the old installation kept as fallback was changed.

## Draft 1.2 amendment — 2026-12-16 (the adopted-export record outlives a rollback; GA review #71)

- §10: `adopt-full-export`'s compensation keeps the record of the operator's export once `vendor-upgrade.started` exists, so `rollback --restore-database` still finds the export it must rebuild from; before the launch it removes the record as before.

## Draft 1.2 amendment — 2026-12-16 (the vendor upgrade needs Ant's BUILD SUCCESSFUL; GA review #76)

- §7.4, §10: `run-vendor-upgrade` counts as finished only when the script printed Ant's `BUILD SUCCESSFUL`; the wrappers exit 0 whatever Ant did, so an exit 0 without the banner is a failure that rolls back to point B.

## Draft 1.2 amendment — 2026-12-16 (events import and password migration are best effort; GA review #78)

- §10: `import-events` and `migrate-passwords` run after the vendor script has changed the database; a failure is now a warning naming what to run by hand, and the upgrade is kept, instead of a rollback that put the old files back over the upgraded database.

## Draft 1.2 amendment — 2026-12-16 (clear-tomcat-caches is best effort; GA review #77)

- §10: `clear-tomcat-caches` runs after the vendor upgrade has finished; a file it cannot delete is now a warning naming the folder to empty by hand, and its postcheck warns instead of failing, so a cache-clean error no longer rolls back a completed upgrade.

## Draft 1.2 amendment — 2026-12-16 (Jackson datatype modules in the approved list; GA review #292)

- §13.3: `jackson-datatype-jdk8` and `jackson-datatype-jsr310` are listed with `jackson-databind`; the code has used them since the first phases, and they come from the same Jackson release and BOM, so no ADR is needed.

## Draft 1.2 amendment — 2026-12-16 (the webapp backup always leaves locked files out; ADR-0074)

- §10.2 step 6, §10.4: locked files are always left out of the webapp backup and listed in `<archive>.skipped`; `--skip-locked-files` and `--no-skip-locked-files` are accepted and ignored (the latter with a warning), so the synopsis no longer lists them.
## Draft 1.2 amendment — 2026-12-15 (spec brought in line with the code; GA review #92, #300, #431)

- §12.3: `selfcheck` checks the runtime version, the bundled version and config-schema resources, the platform and the native-library directory. It does not hash the image's jars against a manifest, check the key ring or open `state.db`; the earlier text promised that and the 3.0.0 build never did it.
- §10.7: `repository load` has no `--pause-jobs`; only `import --pause-jobs` pauses jobs itself (ADR-0050).
- §20: judged for 3.0.0 by ADR-0070, accepted 2026-12-15, with waivers; the spec stays Draft 1.2.

## Draft 1.2 amendment — 2026-12-14 (release and hotfix signing keys are separate; ADR-0073, GA review #414)

- §11.1: two bundled keys. `jaspersoft-hotfix` is the only built-in signer of hotfix bundles and can be revoked per installation (`keys remove jaspersoft-hotfix --revoke`). `jaspersoft-publisher` signs release archives only and is not in the trusted key ring. Customer keys may not use either name.
- §19 Q4 answered: custody, rotation and revocation are in `docs/security.md`.

## Draft 1.2 amendment — 2026-12-14 (an interrupted import is recovered without the server; ADR-0072, GA review #65)

- §6.6: `import` stores in the run's arguments what the server answered while the plan was made (`serverInputs`: identity, capabilities, which URIs exist). `runs recover` plans the import from that recording and does not contact the server, which is usually down after the crash. Runs stored without it plan against the live server as before.

## Draft 1.2 amendment — 2026-12-14 (an interrupted cascade rollback rebuilds from its stored chain; GA review #41)

- §8.3: `hotfix rollback` stores the resolved chain (`chain`, newest first) in the run's arguments, and `runs recover` rebuilds the plan from it. Before, the chain was recomputed from the ledger, where the hotfixes the interrupted run had already rolled back no longer counted as installed, so the rebuilt plan differed and recovery refused. Runs stored without a chain recompute it as before.

## Draft 1.2 amendment — 2026-12-14 (recovery rebuilds the run that was confirmed; GA review #39, #43)

- §6.6: the stored arguments of a run now carry `rollbackAll` (when `--rollback-all` was given), which `runs recover --resume` applies again, and the SHA-256 of the hotfix bundle (`bundleSha256`) or import archive (`archiveSha256`). Recovery refuses to rebuild the plan when that file was replaced or can no longer be read; the message names both hashes and the way out (`runs abandon`). Arguments stored by earlier versions carry neither and are not checked.

## Draft 1.2 amendment — 2026-12-14 (a journal-write failure after a change leaves the run pending; GA review #37)

- §18: when the journal cannot be written after a step changed state, the run is left pending and exits 8 (it was ended FAILED with exit 4, which made the advised `runs recover` refuse it). Before any change it still ends exit 2 with "nothing was changed".

## Draft 1.2 amendment — 2026-12-14 (recovery replays the confirmed plan; GA review #40)

- §6.6: `runs recover` compares the rebuilt plan with the stored one before it resumes or rolls back: the ordered step list (id, phase, irreversibility) and every request-derived fingerprint input. A difference exits 2 and names the first one. Inputs that describe state a run changes itself (server, configuration, file and manifest hashes, the upgrade package listing) are not compared.

## Draft 1.2 amendment — 2026-12-14 (rollback is journalled; ADR-0071, GA review #35, #36, #38)

- §6.4: `StepState` gains `COMPENSATING`, journalled before each compensation. A journal with `COMPENSATING` or `SKIPPED` refuses a forward resume; a rollback retries the interrupted compensation. A failing irreversible step ends the run with exit 4 (was 3), naming the step.

## Draft 1.2 amendment — 2026-12-13 (the restart compensation survives a failed one; ADR-0069, GA review #391, #396)

- §6.4: after a compensation fails, the compensation of a stop-service step (the restart) still runs; the other remaining compensations are skipped and logged. The run still ends with exit 4.

## Draft 1.2 amendment — 2026-12-13 (JSON redaction is by tree; issue #369, GA review #239)

- §5.8: the redaction of `--json` output, event payloads, support-bundle JSON and JSON log lines is done on the parsed tree (`Redactor.redact(JsonNode)`), not by text rules over the serialised form, which is what 2.9.1 shipped. A change that goes back to serialise-then-redact reopens the 2.9.1 leak.

## Draft 1.2 amendment — 2026-11-19 (global options before the command name; issue #354)

- §5.1: a global option given before the command name now reaches the command (it was parsed and silently dropped: `jrsctl --home <dir> runs list` used the default home while the log went to `<dir>`). Given in both places, the one after the command name wins; `--set` entries are merged. The log file follows the last `--home`.

## Draft 1.2 amendment — 2026-11-19 (an unusable home is a refusal; issue #351)

- §5.5: a run lock that cannot be created or locked is exit 2 with a remedy, not 4: nothing has run when the lock is taken. Every command refuses a home that exists and is not a folder (a file, a dangling link) with exit 2 before opening anything under it.
- §6.5: `syncDirectory` is not attempted on a Windows host, where a directory cannot be opened as a channel and NTFS journals the rename; the skip is logged once per process.

## Draft 1.2 amendment — 2026-11-19 (`runs abandon`; ADR-0066, issue #350)

- §6.6: new `jrsctl runs abandon <runId> [--yes]` closes a pending run as it stands. It ends the run as `FAILED` (exit 4) with a `runs.abandon` audit row, in one transaction under the run lock; no step executes or compensates and nothing else changes. The exit-8 message and the guided menu name it.
- §5.5: no new terminal state or schema version; an abandoned run is told apart by its audit row. `run.schema.json` gains `abandoned`; new `runs-abandon.schema.json`.

## Draft 1.2 amendment — 2026-11-19 (`vendor.sourceJavaHome` follow-ups; ADR-0065 amendment, issue #348)

- §5.1: `doctor`'s `vendor-java` is a WARN, not a PASS, when only `vendor.sourceJavaHome` fits the detected version (vendor export/import and passwords still use `vendor.javaHome`), and judges a set `vendor.sourceJavaHome` even when `vendor.javaHome` fits or is unset.
- §10.1: a `--test` rehearsal does not judge the source JDK; the refusal offers `--export` only in newdb mode; `upgrade rollback --restore-database` refuses, when planned and again before the drop, a JDK the version the upgrade started from does not support (that version from the manifest, or from a `from` line in the vendor-started marker).

## Draft 1.2 amendment — 2026-11-18 (`vendor.sourceJavaHome` for the version an upgrade starts from; ADR-0065, issue #338)

- §5.1: new optional key `vendor.sourceJavaHome`, the JDK for the tools of the version an upgrade starts from; unset, nothing changes. `doctor`'s `vendor-java` passes when either key fits the detected version.
- §10.1: the point-B `full-export` and `upgrade rollback --restore-database`'s `rebuild-database` and `reimport-full-export` run on it when set; `verify-target-package` refuses, before anything is stopped, a source JDK the installed version does not support, unless `--export` supplies the export.

## Draft 1.2 amendment — 2026-11-18 (upgrade stages the repository database password; ADR-0064, issue #339)

- §7.4: a second exception to "jrsctl never adds a key whose name contains `pass`": `write-master-properties` writes `dbPassword` from `database.passwordRef` (resolved at execute time, redacted) when the operator's file in the target buildomatic names none; with neither it refuses before the service stops. Passwords in the installed file are still never copied.

## Draft 1.2 amendment — 2026-11-18 (point-config-at-target moves `server.installDir` on a WAR install; ADR-0063, issue #343)

- §10.1: with `--tomcat-dir`, `point-config-at-target` also sets `server.installDir` to the new Tomcat when the installation is the old Tomcat directory itself; an installation that holds its Tomcat keeps the key, and the plan warns with the command to set it. `upgrade rollback` restores it with the rest of `config.yaml`.

## Draft 1.2 amendment — 2026-11-18 (upgrade field-test minor findings; issue #341)

- §10.1: the upgrade plan fingerprint also covers `--tomcat-dir`, `--export`, `--key-alias`, `--key-password-ref` (as its reference) and `--migrate-passwords`, each only when set, so an unchanged plan keeps its earlier fingerprint. With `--export`, the vendor-upgrade rollback point names the adopted export instead of saying the export is taken here.
- §10.1: the Windows service re-registration steps in the plan run `service.bat install` through `cmd /c` with `JAVA_HOME` and `CATALINA_HOME` set, check the service exists, and say the service reads no `setenv.bat`.
- §12: `runs show` (text) lists an upgrade run's webapp and buildomatic archives and its full export, own or adopted, under Backups.

## Draft 1.2 amendment — 2026-11-18 (side-by-side service steps watch the new Tomcat; ADR-0062, issue #340)

- §10.1: with `--tomcat-dir`, `start-service` and `wait-for-server` after the vendor run, and the reconcile phase's service steps, act on the Tomcat in `--tomcat-dir`; `stop-service` before the vendor run, and its compensation, act on the configured one. A rollback of such a run stops the new Tomcat and starts the old one. The `manual` start instruction names the `bin` directory to run `startup.bat`/`startup.sh` from.

## Draft 1.2 amendment — 2026-11-15 (`customizations readiness`; ADR-0061, issue #306)

- §10.3: `customizations readiness --target <version>` reports the site's classes, jars and descriptor files that name renamed `javax.*` classes, Java EE namespaces, library classes the target's webapp lacks (`--target-vendor`) or a Java above 17. Report only; no class-file library; no hand-written list of removed APIs.
## Draft 1.2 amendment — 2026-11-15 (job states in the export sidecar; ADR-0059, issue #309)

- §9.3: sidecar version 2 adds the `jobs` block (recorded states, or the reason there are none); `export` fills it, `export record` only with `--jobs`.
- §10.7: `jobs resume --from` and `jobs pause --from` take an export archive or its sidecar.
## Draft 1.2 amendment — 2026-11-15 (`import verify --content`; ADR-0060, issue #307)

- §9.4: `import verify --content [--uri-prefix <folder>]` compares every file by SHA-256 and the label and description of every other resource (a report unit's data source and input controls too) with the server's copies; versions, times, permissions and passwords are excluded. New `content` item and JSON field.
## Draft 1.2 amendment — 2026-11-15 (CI gating: `--fail-on`, `--junit`; ADR-0058, issue #308)

- §12.1: `doctor`, `smoke` and `import verify` take `--fail-on warn|fail` (default `fail`; with `warn` a WARN exits 2, a non-zero exit is never lowered) and `--junit <file>` (JUnit XML, one testcase per item). Default behaviour unchanged.

## Draft 1.2 amendment — 2026-11-15 (`customizations scan --target-vendor`; ADR-0057, issue #305)

- §10.3: `customizations scan --vendor <source> --target-vendor <target> [--out <dir>]` classifies every site file against the target version (`CARRY`, `MERGE`, `OBSOLETE`, `OWN`, `CLASH`, `INSTALLER`, `OVERLAY`, `REMOVED`) and, with `--out`, writes `.mine`/`.base`/`.theirs` merge inputs for the `MERGE` files. `CLASH` is added to the issue's classes so a site file at a path the target now ships is not reported as safe to copy. Report only; never registers.

## Draft 1.2 amendment — 2026-11-15 (`jobs record`, `jobs pause`, `jobs resume`; ADR-0056, issue #304)

- §10.7 (new): report job states across a migration. `jobs record` writes every job's id, label, report, owner and state to a `jrsctl-jobs/1` file, read-only; `jobs pause (--all | --from <record>)` and `jobs resume --from <record>` are one-step journaled plans whose compensation changes back exactly the ids they changed. `resume` resumes only jobs recorded as active and paused now; jobs recorded as paused stay paused, error states are left to the operator. A recorded job is matched by id with the same label, report and owner, else by that key when exactly one job has it; otherwise it is reported unmatched. §7.2: the adapter's `listJobs()` returns `JobSummary` with the state; `listJobIds()` derives from it.

## Draft 1.2 amendment — 2026-11-09 (`repository load` renders the configuration first; issue #279 item 6)

- §10.5: preflight ends with `render-config`, `js-ant clean-config` then `gen-config`, the first step that touches disk and only the buildomatic's own `build_conf/default`. The rendered `metadata.jdbc.url` must name `--schema` on the database server the plan was made for, else the step fails, `clean-config` undoes it and the run ends with exit 3 and nothing created. The rendered `*.properties` are kept, passwords masked, under `snapshots/<runId>/rendered-config`, and `record-load` writes their hashes. The rendered files are not in the fingerprint; their source `default_master.properties` is.
## Draft 1.2 amendment — 2026-11-09 (`passwords status` and `passwords migrate`; ADR-0053)

- §10.6 (new): the vendor's password migration (installation guide 10.1 pp.194-199) as a command group. `passwords status` reports the webapp's `password.strategy` and the counts `js-ant detect-password-strategy` prints, read-only; `passwords migrate --db-backup-confirmed [--cleanup]` runs the dry run, the migration (irreversible), the verification and, on request, the tracking-table cleanup as one journaled plan. Needs the installation on this machine (the utility reads the deployed webapp's settings file) and a server of 10.1 or later. `upgrade --migrate-passwords` is unchanged.

## Draft 1.2 amendment — 2026-11-09 (`repository load` implemented; tools-only configuration; ADR-0052, issue #279)

- §10.5: no longer a design. `jrsctl repository load --schema <name> --from <export> [--include-events] [--key-alias <alias>]` runs the vendor's new-schema route as one journaled plan from a tools-only configuration (`init --tools-only --remote <url> --buildomatic-dir <dir>`; `Config.Server.namesToolsOnly()`). Refusals while planning (not tools-only, no catalogue rule for the database type, a schema that is the configured server's own database: exit 6) and before anything is created (`js.dbName`, `appServerType`, the schema already exists). The compensation drops the schema only when `schema.created` and `default_master.properties` both name it, by name over JDBC; PostgreSQL and MySQL are supported. `--key-password-ref` of the design is dropped. `doctor` in a tools-only configuration skips the installation items and asks the database server's catalogue whether the schema exists; `export` and `import` treat the configuration as REST-only.

## Draft 1.2 amendment — 2026-11-09 (design: loading a new repository schema from an export; ADR-0052, issue #269)

- §10.5 (new): the design of `jrsctl repository load`, the vendor's manual new-schema route as one journaled plan with a tools-only configuration, four refusals that keep the live database out of reach (the schema must be the one `default_master.properties` names, must not exist, must not be the source server's database, and the buildomatic must skip the app-server check) and a compensation that drops only the schema the run itself created, by name over JDBC. It answers ADR-0047's option B with a separate command rather than a mode of `upgrade`, and it lives in this repository's `ops`; implementation follows under its own issue.

## Draft 1.2 amendment — 2026-11-09 (`import verify`; issue #262)

- §9.4, §9.5: `jrsctl import verify <archive>` reports, read-only, whether every organisation, user, role, folder and resource the archive holds is on the server, from the archive's own layout and the server's REST directory and repository listings; one `doctor`-style item per kind, exit 2 when anything is missing or the server could not be asked. §7.2: the adapter gains the read-only `listUserIds`, `listRoleNames` and `organizationExists`.
## Draft 1.2 amendment — 2026-11-09 (`customizations scan` diffs for installer-written files; issue #267)

- §10.3: a scan entry classified `INSTALLER` whose file the vendor copy also has carries the unified diff from the vendor copy to the installed file (`diff` in `--json`, printed under the table in text; a one-line notice for a binary or very large file), read from the unpacked copy or straight out of the war. `customizations register` accepts such a file with a warning that an upgrade will most likely report a `CONFLICT` for it. `--register` still skips `INSTALLER` files.
## Draft 1.2 amendment — 2026-11-09 (`export --full-server` over REST from another machine; ADR-0051, issue #265)

- §9.2: from a machine whose configuration names no installation, `export --full-server` is no longer refused: with no `js-export` to run it is the server's REST export with the `everything` parameter when the `EXPORT_ASYNC` probe passes (the REST API reference, 8.2 to 10.1, lists repository resources, permissions, report jobs, users, roles and server settings for it and does not mention calendars; the plan says so). On the server host a full-server export is `js-export --everything` as before. `--stop-service` on a REST export is noted as having no effect.
## Draft 1.2 amendment — 2026-11-09 (`import --pause-jobs`; ADR-0050, issue #264)

- §9.4, §9.5: `import --pause-jobs` lists the server's report jobs before the import (`backup.jobs-listing`) and, in a `jobs` phase of its own after it, pauses the ids the import added (`jobs.pause-imported`), so a repository imported beside a running source does not fire every job twice. Best effort: a refused listing or pause is a warning naming the ids and the call to make by hand, never a rollback of the finished import. Compensation resumes exactly the recorded ids. `pauseJobs` joins the stored import arguments (absent means false) and the fingerprint only when set.
- §7.2: the adapter gains `listJobIds`, `pauseJobs` and `resumeJobs` (`GET /rest_v2/jobs`, `POST /rest_v2/jobs/pause|resume` with a job-id list).
## Draft 1.2 amendment — 2026-11-09 (`export record`: a sidecar for an archive made by hand; issue #263)

- §9.3, §9.5: `jrsctl export record <archive>` writes the `.jrsctl.json` sidecar for an archive `js-export` made outside jrsctl, from the archive's SHA-256 and its `index.xml` (folders, modules, full-server judgement, `jsVersion`), plus `--source-version`, `--source-keystore` (fingerprint only) and `--key-alias` when given; the Legacy alias is read from the index. The sidecar gains an `origin` field (`export` or `record`; absent means `export`). `import` then verifies the hash, scopes its snapshot, adopts the alias and applies the themes rule as for an exported archive.
## Draft 1.2 amendment — 2026-11-09 (`customizations scan --installed <dir>`; issue #266)

- §10.3: `customizations scan` takes `--installed <dir>` to compare an explicit tree (a webapp directory, or a Tomcat tree holding `webapps/jasperserver[-pro]`) instead of the configured installation. It needs no `config.yaml`, lists the explicit tree's Tomcat-side files with `--tomcat`, and registers nothing (`--register` with it is a usage error, exit 1). It is the inventory for a webapp extracted from a container image, which jrsctl otherwise cannot reach (ADR-0043).
## Draft 1.2 amendment — 2026-11-09 (the analytics JNDI resources on 10.x; issue #268)

- §10.2 step 13a: `check-analytics-jndi` runs for every target from 9.0 on, not for 9.0.x only. The 10.1 upgrade guide (p.93) keeps `jdbc/jasperserverSystemAnalytics` and `jdbc/jasperserverAuditAnalytics` mandatory in 10.x even with the feature off, so a 10.x target whose `context.xml` was carried over from 8.x now gets the warning.
- §12.1: new `doctor` item `analytics-jndi`, the same check against the deployed webapp outside an upgrade run; probe-dependent (needs the server's version), SKIP below 9.0 and in remote mode. The judgement moved to `ops.AnalyticsJndi`, shared by both.

## Draft 1.2 amendment — 2026-10-29 (`upgrade rollback` of a side-by-side run without its stored plan; ADR-0049 amended)

- §10.1: when the run's stored plan is missing or unreadable, `upgrade rollback --to-point B|C` reads the webapp path from the point-B manifest; one that differs from the webapp the configuration now gives marks a side-by-side run, which leaves out `restore-webapp` and `restore-buildomatic` as with a stored `tomcatDir`. Before this, the fallback restored point B under the retargeted `server.tomcatDir`, over the new Tomcat's webapp.

## Draft 1.2 amendment — 2026-10-29 (the edition a database rollback rebuilds; the newdb export check)

- §10.1: `upgrade rollback --restore-database` takes the edition for `init-js-db-<ce|pro>` from the new `edition` field of `upgrade.json`, else the server identity, else the webapp name. It used the webapp name alone, so a Pro server deployed as `jasperserver` was rebuilt with the CE schema before the Pro export was imported.
- §10.1: before `js-upgrade-newdb`, `run-vendor-upgrade`'s precheck verifies the run's own point-B export against its `.sha256`, as `rebuild-database` does; only an adopted export was re-hashed before.

## Draft 1.2 amendment — 2026-10-28 (`upgrade rollback` after a side-by-side upgrade; ADR-0049)

- §10.1: `upgrade rollback --to-point B|C` of a run made with `--tomcat-dir` no longer restores the old webapp and the installed buildomatic. It reads `tomcatDir` from the arguments stored with the run's plan, restores the configuration, keystore and `config.yaml` as before, and warns which Tomcat to start. Before this, the rollback renamed the trees the old server holds open (refused on Windows in both 2026-10-27 field runs). After a finished run it extracted the old webapp into the new Tomcat, because `config.yaml` already named it. This closes the question ADR-0048 left open.

## Draft 1.2 amendment — 2026-10-28 (field test, point B after a side-by-side vendor failure; ADR-0048)

- §10.1: with `--tomcat-dir`, the compensation of a failed `RunVendorUpgrade` no longer restores the old webapp and the installed buildomatic, which the vendor script did not touch; it restores the configuration and keystore as before. Both field runs on 2026-10-27 ended "rollback incomplete" (exit 4) only because those renames were refused. In-place upgrades and `upgrade rollback --to-point B` are unchanged.
- §10.1: a point-B tree restore that fails names the exception type (a refused Windows rename said only `<source> -> <target>`).

## Draft 1.2 amendment — 2026-10-28 (field test, the vendor's consent question, the failure excerpt and the newdb database gate; ADR-0046, ADR-0047)

- §10.4: `upgrade --mode newdb --tomcat-dir` exits 2 before planning unless `--db-rebuild-confirmed` is given: the vendor script still drops and rebuilds the database the installed `default_master.properties` names, so the old server keeps its Tomcat but loses its repository. Every newdb plan names that database (`js.dbName`, `dbHost`, `dbPort`) in a warning. The guided menu asks before passing the flag (ADR-0047).
- §10.2 step 8: `WriteMasterProperties` stages `SKIP_UPGRADE_CONSENT=true`, so the 10.0 buildomatic does not ask on stdin to confirm a Compact installation (it did in every upgrade but `test`, and jrsctl gives it no stdin).
- §7.4: once a vendor run reports a failed build, the lines a failure message quotes start at `BUILD FAILED` and leave out stack frames, instead of being the last 20 lines (which were stack frames in both field failures).

## Draft 1.2 amendment — 2026-10-27 (field test, locked files by default and buildomatic beside the installation; ADR-0045)

- §10.2 step 6: `BackupWebapp` leaves a file it can open but not read out of the archive by default; `--no-skip-locked-files` restores the 2.4.0 behaviour (fail naming the file). `--skip-locked-files` is still accepted and changes nothing; both together exit 1. The field case is the Bitronix journal `WEB-INF/logs/transactionBtm*.tlog` of a server that has used a Virtual Data Source.
- §10.2 step 7: `BackupConfig` snapshots relative to the deepest directory holding the installation, Tomcat and every configuration file, so a `server.buildomaticDir` beside the installation (a WAR-file install) no longer fails with "is outside"; `verify-target-package` refuses a layout whose files share no root (two Windows volumes) before the backups start.
- §10.2 step 1: the doctor lines about the run's own pending row and lock say "this run itself" instead of "judged against the target".
- §10.4: the `upgrade` command line gains `--no-skip-locked-files`.

## Draft 1.2 amendment — 2026-10-12 (field test, the webapp backup and locked files; ADR-0044)

- §10.2 step 6: `BackupWebapp` names a file it can open but not read (on Windows, a byte-range lock the running server holds), with a remediation that says who to look for; with the new `upgrade --skip-locked-files` such a file is left out of the archive with no partial entry, named in the step output and listed in `<archive>.skipped`, the plan warns before the run, and the choice is in the stored arguments and the fingerprint. Never the default: an incomplete backup is worse than a stopped run for an in-place upgrade.
- §10.4: the `upgrade` command line gains `[--skip-locked-files]`.

## Draft 1.2 amendment — 2026-09-27 (issue #199, word secrets are masked as whole words)

- §5.8: a configured secret made only of letters is masked in its raw form only where no letter, digit or underscore touches it; a secret with any other character, and every encoded form, is still masked wherever it occurs. A password that is a common word no longer turns `org.postgresql` into `[redacted]ql` in logs and support bundles, which damaged diagnostics and showed what the mask hid.

## Draft 1.2 amendment — 2026-09-27 (issue #200, vendor-tool output in the JSON log)

- §12.4: every line `js-export`, `js-import` and `js-ant` print is written, redacted and tagged with the run's `runId`, to the JSON log under the logger `com.jaspersoft.jrsctl.jrs.vendor.output`, so the bundle's `logs/<name>` carries it. The buildomatic script log cannot: the vendor wrappers write only their `validate-keystore` step there. Failure remediations for `js-export` and `js-import` point at `jrsctl.log` and `runs support-bundle` instead of the buildomatic log.

## Draft 1.2 amendment — 2026-09-26 (issue #118, Tomcat only and not in containers; ADR-0043)

- §19 Q2 resolved: jrsctl manages JasperReports Server on Apache Tomcat only. §12.0: `init` refuses with exit 6 when jrsctl runs inside a container (Linux markers of Docker, Podman, Kubernetes) or `--install-dir` names a JBoss EAP or WildFly home; `--remote` is never refused. §12.1: new doctor item `deployment` on the same conditions, which alone exits 6 like `compat`; `layout` is skipped on a JBoss/WildFly home.

## Draft 1.2 amendment — 2026-09-26 (issue #187, a pager for docs and --explain)

- §14: `docs <name>` and `--explain` page plain text taller than the terminal a screen at a time (built-in, on the shared JNI JLine terminal); piped, Markdown and JSON output are never paged. New global flag `--no-pager`, also accepted by `docs`.

## Draft 1.2 amendment — 2026-09-26 (issue #186, run filters and short run ids)

- §6.6: every command that takes a run id (`runs show`, `runs recover`, `runs support-bundle`, `upgrade rollback`) accepts the end or the start of one id; several matches exit 1 with the candidates. `runs list` gains `--status`, `--operation` and `--since`, applied before `--limit`.
- §12.4: the default `--out` of `runs support-bundle` is checked after the run lookup, since its name needs the full id; a given `--out` is still refused before the state store is read.

## Draft 1.2 amendment — 2026-09-26 (issue #185, import checks the sidecar's SHA-256)

- §9.3: import's first precheck, `precheck.archive-checksum`, compares the archive's SHA-256 with the one its sidecar recorded at export and fails before the snapshot, the keystore check or any service stop (exit 2); the plan summary warns when the two already differ at planning time. An archive without a sidecar gets no such step.

## Draft 1.2 amendment — 2026-09-26 (issue #184, hotfix staging before the outage)

- §8: `StageFiles` moves ahead of `StopService` in the `apply` phase, so the payload is copied and hash-checked while the server still runs and the outage covers the swap alone. `AtomicSwap`'s precheck refuses when an add or replace has neither a staged copy nor its target already at the new hash, which covers a run left pending by an older jrsctl that stopped before staging.

## Draft 1.2 amendment — 2026-09-26 (issue #147, installs without a registered service)

- §5.1, §12.0: a WAR + buildomatic install uses the existing `catalina` kind (or `manual`); no `script` kind is added (ADR-0042). `init` says why it proposes `catalina` or `manual`.
- §12.1: new doctor item `running-tomcat` reports a Tomcat running under the installation from the process list whatever `service.kind` says, and warns when the configured service disagrees. `Platform.runningTomcats(dir)` is the new platform call behind it.

## Draft 1.2 amendment — 2026-09-26 (issue #154, 2.1 refuses the 1.x console block)

- §5.1: a 1.x `console:` block or `console.*` properties line is refused on every read (exit 2), naming ADR-0038 and `jrsctl config unset console`, which alone reads past it to remove it. The 2.0 tolerance and its warning are gone.

## Draft 1.2 amendment — 2026-09-25 (field test 3, moving the jrsctl home; ADR-0041)

- §5.1: a home holding a `home.redirect` file is replaced by the directory it names, one hop only, whichever source chose the home; `jrsctl home show|set|reset` read, write and remove it. Space failures in hotfix, snapshot and upgrade checks name the home and say how to make room or move it, and converted official hotfix packages under `runs/` are pruned by age.

## Draft 1.2 amendment — 2026-09-25 (field test 3, one outage per vendor import)

- §9.2, §9.4, §9.5: the pre-import snapshot runs with the server up (`stopService=false`), so a vendor import stops the service once, around `js-import`; ADR-0021 §4's snapshot bullet is superseded (ADR-0040). Stored import arguments gain `snapshotStopsService` (missing = true, which rebuilds the old stop/start around the snapshot for `runs recover`) and `noSnapshot` (missing = false). New `import --no-snapshot` leaves out the snapshot and its re-import: the listing and a new anchor `import.additions-rollback` still delete what a failed import created, `import.new-content-rollback` stays, the plan carries `NO_SNAPSHOT_WARNING` in place of the rollback sentence and the override is audited; the guided restore flow asks for it with Enter keeping the snapshot. A plan that forces `--strategy vendor` on a server whose `IMPORT_ASYNC` probe passes, with no `--source-keystore` and an archive within the REST limit, warns that REST needs no outage at all.

## Draft 1.2 amendment — 2026-09-25 (issue #160, the run's log lines)

- §12.4: the bundle's `logs/<name>` is the run's own lines (by the `runId` the runner now puts on every line it writes during a run, or by the run's time window for lines without one), at most 2,000, and `logs/tail-<name>` holds the last 200 lines of the log. The JSON log gains one INFO line per invocation and per run start, step transition and run end, each written after the journal.

## Draft 1.2 amendment — 2026-09-25 (issue #161, support bundle details)

- §12.4: `plan.json` is dropped, since `run.json` already carries the identical stored plan; the plan's `{runId}` placeholders are filled in with the run's id; the buildomatic script log is the newest one last written while the run executed, never one from before it or from a later run; without `--out`, a bundle made from inside the unpacked distribution goes to the jrsctl home.

## Draft 1.2 — 2026-09-24 (ADR-0038, the web console is removed)

- §1.2, §4, §5.1, §5.8, §6, §11.2, §11.3, §13, §14, §16, §19: the Javalin console, its 25 endpoints, SSE stream and static UI are removed; jrsctl is a CLI with guided mode as its interactive front end. `runs support-bundle` (Draft 1.1 amendment for #150) replaces the one endpoint without a CLI counterpart. The `console:` configuration block is ignored with one warning in 2.0.0 and refused from 2.1. `javalin` leaves the §13.3 runtime list; Jetty and the Kotlin stdlib leave the jar with it. Released as 2.0.0. Field test evidence in issue #75; decision and options in ADR-0038.

## Draft 1.1 amendment — 2026-09-24 (issue #150, support bundle on the CLI)

- §12.4, §13.1, §6.6: `runs support-bundle <id> [--out <zip>]` writes the bundle the console served at `GET /api/runs/{id}/support-bundle`; same entries, same redaction, `server.json` degrades to `reachable:false` instead of failing. First step of ADR-0038. `SupportBundle` and `VendorLogs` move from `app.console` to `app`; the console delegates to them.

## Draft 1.1 amendment — 2026-09-22 (issue #144, export's skip-dependent/favorite-resources)

- §9.1: `ExportRequest` gains `skipDependentResources` and `skipFavoriteResources`, both defaulting `false` so every existing caller is unaffected. They map to the REST export body fields `skip-dependent-resources`/`skip-favorite-resources` and the vendor flags `--skip-dependent-resources`/`--skip-favorite-resources` on `js-export`; there is no import-side equivalent. Exposed on the CLI as `export --skip-dependent-resources`/`--skip-favorite-resources`, in `PlanRegistry`'s stored plan arguments (older stored arguments default both to `false`), and in the console's export form. Found by the vendor doc review, §4.2.

## Draft 1.1 amendment — 2026-09-22 (field test 2, G2/G4: path completion in the guided menu)

- §13.3: JLine 3 (`jline-terminal`, `jline-terminal-jni`, `jline-native`, `jline-reader`) approved for `Prompter.path` only (ADR-0037, ADR-0023 option B spike, issue #102): a JNI console provider with no JNA, BSD-3-Clause, and no change to ADR-0008's jlink module list (`jdeps` already reports only `java.base`/`java.logging` for it). `Prompter.path` tab-completes filesystem entries and supports normal line editing for the guided menu's path prompts (installation directory, hotfix package, export/import archive); every other prompt is unchanged, `--ascii` and redaction are unaffected, and `Prompter.override` (the test seam) is unaffected. Full interactive proof (arrow keys and completion in `cmd.exe`, PowerShell, Windows Terminal and over SSH) needs a human at a real terminal, recorded once in `docs/BUILD_STATUS.md` rather than by a test, since no automation environment used here has a real console to test against. #75 (a full-screen dashboard) is unchanged and stays open.

## Draft 1.1 amendment — 2026-09-19 (issue #139, rollback of a failed import of new content)

- §9.4: a failed import of a folder that does not exist yet used to leave everything it created while the run reported a rollback (exit 3): no snapshot and no listing covered it. Every import plan whose sidecar names folders now has the rollback anchor `import.new-content-rollback` (ADR-0036); at run time it records the topmost missing ancestor of each folder that does not exist yet, and its compensation deletes them with their content; an organisation's own folder is not recorded (log names `DELETE /rest_v2/organizations/<id>`); a failed deletion is exit 4. The plan's rollback sentence and the two snapshot warnings say what is deleted instead of "nothing to put back". Found by a live check against a real 10.0.0 server.

## Draft 1.1 amendment — 2026-09-19 (vendor review §4.3, import size and theme guards)

- §9.3: `import` measures the archive. Above 2 GB it does not use REST when the strategy was left to the rules: the vendor tools when the machine has an installation, else a refusal at planning (exit 2). `--strategy rest` is respected and warns (ADR-0033). When the sidecar's source major differs from the target's, themes are skipped by default and the plan says so; new `--themes` turns that off; `--themes` with `--skip-themes` is a usage error (exit 1). `ImportOptions` gains `keepThemes` and the stored plan arguments `keepThemes`.

## Draft 1.1 amendment — 2026-09-19 (vendor review §5.1–5.2, customizations scanner)

- §10.3: `customizations scan` treats `WEB-INF/classes/hibernate.properties` (the path since 8.2) as installer-written like the pre-8.2 one; new `--tomcat` lists `bin/setenv.*`, `conf/server.xml`, `conf/Catalina/localhost/*.xml` and `lib/*.jar` names Tomcat does not ship, as a list of what to carry over with no comparison (ADR-0034); the `--json` document gains an optional `tomcat` array. A file under `scripts/` earns a note in the scan and a warning from `register`, which still registers it: since 8.0 `scripts/` is the rebuilt `jasperserver-ui` overlay and a per-file comparison always conflicts.

## Draft 1.1 amendment — 2026-09-19 (vendor review §3.3, doctor items with vendor backing)

- §12.1: four new `doctor` items and one amended. `telemetry` (`heartbeat.enabled` in `WEB-INF/js.config.properties`, WARN when true, SKIP when the file is absent), `audit` (`feature.audit_monitoring.enabled`, WARN when true: event exports can be very large, administrator guide pp.250, 416, and a newdb upgrade loses events without `--include-events`), `database-service` (the bundled `jasperreportsPostgreSQL` service beside the Tomcat one, WARN when not running, installation guide p.51), `pid-file` (a stale `<tomcat>/temp/catalina.pid`, installation guide p.237); `auth` warns on basic authentication with non-ASCII credentials and points at the login form (REST API reference p.24). §5.3, §6: the shared start-service step starts the bundled database service before Tomcat when the host registers one (`ServiceRuntime.databaseController`, `CompanionDatabase`), and the `catalina` and `ctlscript` kinds remove a stale pid file before the start script runs. §5.1: a systemd `service.name` ending in `.socket` is driven through the socket and its service together (AWS guide p.30), and `init` lists socket units and prefers them. `hotfix apply` warns when the package lays down `js.config.properties` or the switch is already on. ADR-0032 (issue #113).

## Draft 1.1 amendment — 2026-09-19 (field test 2, H6: hotfixes applied by hand)

- §5.4, §8.4: `hotfixes_installed` gains `origin` (`JRSCTL` or `RECORDED`; migration V003, default `JRSCTL`). `jrsctl hotfix record <package.zip> [--json]` enters an official package applied by hand into the ledger from its readme (the same derived id, title and release as the official-package conversion), as an `INSTALLED` row with origin `RECORDED`, run id `recorded`, no files and no snapshot; refused for a non-official file or an id already in the ledger; writes the state store and an audit row only. `hotfix list` prints an `ORIGIN` column and `--json` and the console rows carry `origin`; `hotfix rollback` refuses a recorded row (exit 2, nothing to put back); an upgrade classifies it `SUPERSEDED` and never re-applies it. ADR-0030 (issue #99).

## Draft 1.1 amendment — 2026-09-19 (field test 2, I3: the import rollback deletes what the import created)

- §9.4: a new read-only backup step `backup.pre-import-listing` records every URI under the snapshotted folders (`GET /rest_v2/resources?recursive=true`, paged) into `runs/<runId>/pre-import-listing.txt` just before the import, and fails the run before anything is imported when the server cannot be listed. The import-phase rollback first deletes the URIs that are there afterwards and were not before, deepest first, then re-imports the pre-import snapshot with `update`. The plan summary's rollback sentence now says so, including that anything anyone else creates there in between is deleted with them; a rollback that cannot list the server leaves the additions behind with a warning naming the folders, and a resource that cannot be deleted is logged while the rest still go. `JrsAdapter.listTree` is the new read-only call, a paged recursive listing on REST and a breadth-first walk of `listFolder` by default. ADR-0031 (issue #100).

## Draft 1.1 amendment — 2026-09-19 (vendor review §3.1–3.2, licence probes and cluster awareness)

- §7.1, §12.1: `KEYSTORE_ENCRYPTION` is probed through `GET /rest_v2/keys/` (200 or 204 is present) for a version the compat matrix does not list, instead of being assumed from the version; listed versions keep the matrix's answer. A new `CLUSTERING` capability comes from `GET /rest_v2/licenseFeatures` answering `cl: true` (404, the community edition, means absent); the matrix never expects it and `doctor capabilities` compares nothing against it. `doctor` gains a `cluster` item, WARN on a clustered licence (on purpose also on a single-node commercial server, whose bundled licence carries the flag), and its `auth` line says that the `pp` header is jrsctl's choice (ADR-0018) where the REST reference documents `pp` as a URL parameter only. The hotfix apply and upgrade plan summaries carry, on a clustered licence, the sentence that the change reaches this node only and every other node needs the same package before the load balancer sends it traffic. The quartz `isClustered` keys are not a signal: the bundled single-node installer sets them (issue #112).

## Draft 1.1 amendment — 2026-09-19 (vendor review §3.4, the vendor's logs in the support bundle)

- §13.1: the support bundle carries the vendor's own troubleshooting files under `vendor/`: the newest `buildomatic/logs/js-*.log`, `WEB-INF/logs/jasperserver.log`, `catalina.out` or the newest `catalina.<date>.log`, `installation.log`, and `default_master.properties` with every password key blanked before redaction; each is the last 5 MB of the file, streamed line by line through the redactor, and a missing file yields no entry. Every vendor run (`js-export`, `js-import`, `js-ant`) logs `buildomatic log: <path>`, the newest log the tool wrote under `buildomatic/logs`, so the run record names the file the vendor's troubleshooting starts from (issue #111).

## Draft 1.1 amendment — 2026-09-19 (vendor review §2.5, the vendor's own preconditions)

- §10.2 steps 2a, 10-passwords, 13a; §10.4: `verify-vendor-preconditions` runs right after `verify-target-package`, read-only, and judges what the vendor guides require before `js-upgrade`: for a 10.0+ commercial target `jaspersoft.jrs.license` in the home of the user running jrsctl (upgrade guide 10.1 pp.43-44; FAIL when nowhere, WARN naming the copy when only under `server.installDir` or the `js.license.directory` the host Tomcat's `setenv` names); for Oracle, SQL Server and DB2 the driver jar `maven.jdbc.artifactId`-`maven.jdbc.version` in the target buildomatic's `conf_source/db/<dbType>/jdbc/` (FAIL naming the copy from the installed buildomatic when it has the jar, else the download and property edit; release notes 10.1 p.33); and a WARN when the target webapp's `js.password-storage-config.properties` differs from the running one. `upgrade --migrate-passwords` (samedb to 10.1 or later; refused with exit 2 below 10.1, ignored with a warning for newdb) adds `migrate-passwords` after the vendor run: `js-ant migrate-passwords-dry-run` then `js-ant migrate-passwords`, once per run, irreversible (installation guide 10.1 pp.194-199); the guided menu asks it after the backup confirmation. A 9.0.x target gets `check-analytics-jndi` in the verify phase, a WARN when `META-INF/context.xml` lacks `jdbc/jasperserverSystemAnalytics` or `jdbc/jasperserverAuditAnalytics` (release notes 9.0 p.15). Issue #108.

## Draft 1.1 amendment — 2026-09-19 (vendor review §2.1, the service switch for `--tomcat-dir`)

- §10.2 step 9b, §12.1: the ADR-0026 open point is decided as *refuse, but say how*. `--tomcat-dir` still needs `service.kind: manual`; the refusal's remediation now carries the platform's own re-registration steps for the configured kind with the real paths and service name (a Windows service through `service.bat remove` and `install`, a systemd unit through its `CATALINA_HOME`, `ExecStart` and `ExecStop` and `daemon-reload`, a `catalina` script through `jrsctl config set service.scriptPath`, a `ctlscript` by switching to the `catalina` kind), and with `manual` the plan summary carries the same steps for this operating system with `<name>` as a placeholder. The plan warns, and `doctor`'s `tomcat` item is WARN, when a Tomcat of major 10 or later has no `--add-opens` in its `bin/setenv.sh|bat`, naming the file (installation guide 10.1 pp.84-86; advice, since the vendor's bundled installer starts without them). ADR-0026 amended (issue #109).

## Draft 1.1 amendment — 2026-09-19 (vendor review §2.6, no 10.1 catalog into an older server)

- §9.4, §9.5: an import whose sidecar records a source version of 10.1.0 or later is refused at plan time (exit 2, nothing snapshotted or imported) when this server is below 10.1.0, naming both versions and the remedies ("Resources exported from version 10.1.0 cannot be imported into older versions", release notes 10.1 p.6). `import --force-version` attempts it anyway with a plan warning and an audit row; the option survives the stored plan arguments. Without a sidecar, or with a version that does not parse, nothing is judged (issue #107).

## Draft 1.1 amendment — 2026-09-19 (vendor review §2.3, events after a newdb upgrade)

- §10.2 step 10-events, §10.4: `upgrade --include-events` adds `import-events` after `run-vendor-upgrade` in newdb mode: the new version's `js-import --input-zip <point-B export> --include-access-events --include-audit-events --include-monitoring-events`, while the server is still down, once per run, irreversible (the newdb rollback rebuilds the database from the same export). Without the flag a newdb plan's summary says the events are left behind and names the flag and the vendor command; samedb is unaffected. The guided menu asks the question for a newdb upgrade, off by default (upgrade guide 10.1 p.80, installation guide p.256; issue #106).

## Draft 1.1 amendment — 2026-09-19 (vendor review §1.5, keystore lookup order)

- §9.3: the keystore is found through the running server's own `WEB-INF/classes/keystore.init.properties` first, then buildomatic's copy, then the run-as user's home, and the reason names which one settled it. `doctor keystore` WARNs when `.jrsks` or `.jrsksp` is readable beyond its owner (any "others" bit on Linux, an ACL beyond owner, SYSTEM and Administrators on Windows), with the vendor's 600/640 in the remediation; its FAIL remediation names the server's own file before `server.runAsUser` (issue #105).

## Draft 1.1 amendment — 2026-09-18 (field test 2, documentation corrections)

- §5.1: the home falls back to `~/.jrsctl` when the system home does not exist and cannot be created; one that exists but is not writable is refused with the reason (what the resolver has done since #50). `docs/compatibility.md` regenerated for matrix version 2 (Java sets, Tomcat ranges, modes per upgrade path). The operator guide states the by-design answers from the second field test: the plan is fixed and every variation is a flag, the sidecar's purpose, what a failed import leaves and how to find it, and what the newdb rollback rebuilds.

## Draft 1.1 amendment — 2026-09-18 (field test 2, organisation-scoped export and import)

- §9.1, §9.4, §9.5: `export --organization <id>` exports one organisation, `import --organization <id>` imports into one and `--merge-organization` merges when the ids differ, through the REST body and query and the vendor tools' `--organization`/`--merge-organization`; the sidecar records the organisation; the pre-import snapshot of an organisation import is scoped to `/organizations/<id>`. The guided menu and the console carry the same choices; the `import.organizations.not.match` remedy is now `--merge-organization` (field test 2, E5, I4).

## Draft 1.1 amendment — 2026-09-18 (field test 2, named key on export and import)

- §9.1, §9.3, §9.5: `ExportRequest` and `ImportRequest` carry `keyAlias`; `export --key-alias <alias>` (or `--portable`, the shared alias `deprecatedImportExportEncSecret`) encrypts with a named key of the keystore and `import --key-alias <alias>` decrypts with it, through the REST body and query and the vendor tools' `--keyalias`; the sidecar records the alias and an import adopts it when the operator gives none; an import with an alias skips the keystore fingerprint comparison. The guided menu asks *Portable?* on export and the alias on import; the console has the same fields (field test 2, E4, I1).

## Draft 1.1 amendment — 2026-09-18 (field test 2, terminal width)

- §17: every table wraps its last column at the terminal width, the documentation and `--explain` wrap at the same width, and `--help` follows it; the width is `COLUMNS` when exported (40 to 400), else 80. A path or word longer than the room left goes on its own line unsplit (field test 2, G8).

## Draft 1.1 amendment — 2026-09-18 (field test 2, tilde and path existence)

- §5.1: a leading `~` means the operator's home directory everywhere jrsctl takes a path (`--home`, `JRSCTL_HOME`, `Path` options, path keys from the file, the environment or `--set`, the guided menu); `config set` and `init`'s review refuse a directory or file setting that does not exist (exit 1) and store the expanded path; `database.driverDir` joins the reviewed fields (field test 2, G3, G9).

## Draft 1.1 amendment — 2026-09-18 (field test 2, guided menu)

- New §17.1 "Guided mode": the menu is a front end over the CLI that prints each command line and runs it in-process; it lists the embedded documents (entry 8) and names `jrsctl --help`, `jrsctl console` and `--json`; settings are shown once and changed in a loop until Enter, an unknown key re-asked; the installation directory must exist; export entries are labelled by mechanism (REST, or the vendor js-export with an optional stop) and ask the scope; the restore entry says where the pre-import copy goes and asks `--update`, `--skip-themes`, `--broken-dependencies` and `--strategy`; the upgrade entry asks the mode, a new Tomcat, an existing export with its key alias, offers the `--test` rehearsal and asks the samedb backup question only (field test 2, G1, G5, G6, G7, G9, E1, E2, I2, I4).

## Draft 1.1 amendment — 2026-09-18 (field test 2, upgrade rehearsal)

- §10.2 "Rehearsal", §10.4: `upgrade --test` runs the vendor's own validation (`js-upgrade-<mode> test`, the wrapper's `pre-upgrade-test-<ce|pro>`, which takes no export) after the same preflight and staging as the upgrade, then puts the package back as it was; nothing is stopped, backed up or changed; operation `upgrade.test`; a failure exits 2 with the vendor's lines. The guided menu offers it before the real run (field test 2, U1: the tester wanted to try the upgrade before committing to it).

## Draft 1.1 amendment — 2026-09-18 (field test 2, newdb rollback and the backup question)

- §10.1, §10.4: `upgrade rollback <runId> --to-point B|C --restore-database` rebuilds a newdb run's repository database from the point-B export with the restored buildomatic (`rebuild-database` = `js-ant init-js-db-<ce|pro>`, then `reimport-full-export` = `js-import` of the export; both irreversible, each run once per rollback run); refused unless `snapshots/<runId>/vendor-upgrade.started` records that the vendor script was launched, and refused for samedb. The `--db-backup-confirmed` gate is samedb's only, with the reason in its message; a newdb plan says that its own full export is the backup its rollback rebuilds the database from. The guided menu and the console form follow (ADR-0029; field test 2, second round).

## Draft 1.1 amendment — 2026-09-18 (field test 2, upgrade from an existing export)

- §7.4, §10.2 step 9a, §10.4: `upgrade --export <file>` adopts an export taken earlier, from this server or another one, as the newdb script's input (`adopt-full-export` replaces `full-export`; the file is hashed and recorded under the snapshot set, not copied; a sidecar naming another server or version is a warning; every later repository change is declared lost); `--key-alias` and `--key-password-ref` reach the vendor import through the staged `default_master.properties`, the one password key jrsctl writes itself; `--export` with samedb, or a key without an export, is a usage error. `--source-keystore` for the upgrade is deferred pending a live check (ADR-0028; field test 2, U5b).

## Draft 1.1 amendment — 2026-09-18 (field test 2, backup space)

- §5.6, §10.2, §12.0, §12.1: `verify-target-package` refuses an upgrade whose backups will not fit under the jrsctl home (the trees to archive, an export estimate of the larger of 1 GB and the webapp tree, 512 MB headroom, plus the margin), naming the need, what is free and `--home`/`JRSCTL_HOME`; `full-export` re-checks its own need; the upgrade plan names the backup location and its free space; `init` prints the home and its free space; `doctor`'s `disk` item measures the home's volume as well as the installation's and names both; the `--home` help names the defaults and what lives there. Upgrade sets were already pruned with their run; the operator guide said otherwise (field test 2, U3).

## Draft 1.1 amendment — 2026-09-18 (field test 2, export of a missing folder)

- §9.3, §9.4, §7.3: `JrsAdapter.resourceExists(uri)`; export planning refuses a `--uri` that does not exist on the server (exit 2) instead of producing an archive holding only `resources/`; both export steps' postchecks refuse an archive with entries and no `index.xml`; a failed export task's `errorDescriptor` is surfaced when `message` is empty. The pre-import snapshot covers only the sidecar's folders that exist on this server, names the ones that do not in the warnings, and is left out, with the restore step, when none exists yet (field test 2, E3).

## Draft 1.1 amendment — 2026-09-18 (field test 2, report rendering)

- §12: text reports (`doctor`, `smoke`, `hotfix verify`) print the FAIL and WARN items, a `----` rule, then the rest, and close with a line that names the problems, `1 fail (server), 0 warn, 21 pass, 2 skip`, coloured by the worst status; a problem's remediation is never dimmed, only a SKIP's (field test 2, D2: a failure was one line followed by many green ones).

## Draft 1.1 amendment — 2026-09-18 (field test 2, doctor without a password)

- §12.1, §7.5: `doctor` never needs the admin password and never prompts. The REST adapter resolves `server.auth.passwordRef` on the first request that carries it instead of at connect time, and asks `serverInfo` without a credential first, so reachability, identity, compat, keystore, vendor-java and tomcat run whenever the server answers; `auth`, `capabilities` and `keystore` are SKIP with "no admin password available" and `database` is SKIP until its password is supplied, and a remediation naming the reference when the password is not at hand without a prompt; `secrets` reports a reference that is not supplied yet as WARN, a wrong one as FAIL. The store's passphrase is never asked for by `doctor` (`PassphraseSource.availableWithoutPrompt`, `SecretResolver.availableWithoutPrompt`). An upgrade's doctor precheck treats a skipped `auth` as a failure (field test 2, D1).

## Draft 1.1 amendment — 2026-09-18 (field test 2, official hotfix packages)

- §8.1, §8.2: an official Jaspersoft package applied from a terminal needs no flag: `hotfix apply` prints the package's SHA-256 and asks the operator to confirm it against the support portal, and the answer is audited as `hotfix.apply.official-confirmed` (ADR-0027 amends ADR-0024 §5). `--allow-unsigned` stays required without a terminal. `hotfix verify` reports such a package ok, since it has no signature to fail. Packages are recognised on base names, case-insensitively, with one directory of prefix, a version in the inner archive's name or the webapp unpacked, and the bundle reader accepts every path character the vendor ships except traversal, absolute names and control characters. A ZIP that is neither shape is refused with exit 2 naming both. The guided menu runs `hotfix apply` directly instead of gating it on a `verify` that refused every official package (field test 2, H1, H2, H4).

## Draft 1.1 amendment — 2026-09-18 (vendor documentation review, master properties rules)

- §10.2: `verify-target-package` judges two rules of the upgrade guides on the `default_master.properties` that `write-master-properties` will stage (the target package's own file, if any, with the installed keys minus passwords appended). A target file that would turn a Compact installation into a Split one or back (`installType`, absent meaning compact, or an `audit.*` key the installed file lacks) is refused with exit 6 while planning, since the vendor never converts one into the other in an upgrade (`js-migrate-to-split-*` is its own procedure; upgrade guide 10.1 pp.12-14, 64-65). An Oracle repository (`dbType=oracle`) upgraded to 10.1 or later needs `dbVersion` on one side or the other, else the precheck fails and names the file to edit (upgrade guide 10.1 p.43; review §1.3).

## Draft 1.1 amendment — 2026-09-17 (vendor documentation review, upgrade matrix)

- §5.7, §5.1: matrix version 2. `javaForBuildomatic` lists every JDK major the vendor platform sheet lists for a release line (8.x: 8 and 11; 9.x: 8, 11 and 17; 10.0: 17; 10.1: 17 and 21), and `doctor` and `verify-target-package` accept any of them instead of one exact major; 10.0 and 10.1 are separate entries. Upgrade paths carry the modes the vendor offers (`modes`), so `upgrade` refuses with exit 6 a pair the guides list only in the other mode (8.x to 10.0 is newdb only, 9.0 to 10.1 is newdb only) and names the mode that is offered. Entries list the certified Tomcat ranges (`tomcat`) for the Tomcat check of §10.2 (review §1.2, §1.3, §2.1).
- §10.2: two steps after the vendor run and before the start, the vendor's "Additional tasks": `clear-tomcat-caches` empties `<tomcatDir>/work` and `<tomcatDir>/temp`, and `clear-repository-cache` runs the vendor's `JIRepositoryCache` statements through the configured database, warning with the statements when there is no database section or the database refuses. Both are irreversible by design (review §2.2).
- §10.2, §10.4, §12.1: `upgrade --tomcat-dir <dir>` for a new Tomcat generation (JRS 10 runs only on Tomcat 10.1.24+ or 11.0.11+): the webapp is copied into it after the stop, `appServerDir` names it, its caches are cleared and `server.tomcatDir` follows it at the end; accepted only with `service.kind: manual`, because a registered service would start the old Tomcat (ADR-0026). `verify-target-package` refuses a host Tomcat the matrix does not certify for the target and warns when its version cannot be read; `doctor` gains a `tomcat` item for the running server (review §2.1).

## Draft 1.1 amendment — 2026-09-17 (vendor documentation review, data safety)

Changes from `docs/reviews/2026-09-17-vendor-doc-review.md`, which compared the tool with the JasperReports Server 8.1 to 10.1 upgrade, installation, administrator, security and REST guides.

- §9.4, §9.5: an import the server parks in phase `pending` (REST reference 10.1 pp.119-124) is no longer polled as if it were running until the two-hour timeout. The poll cancels the task and fails with the server's nested `error.code` and the resource URIs from `error.parameters`, and `import --broken-dependencies fail|skip|include` reaches both the REST `brokenDependencies` parameter and js-import's `--broken-dependencies` (review §1.1).
- §10.2: in `newdb` mode the full export is taken in the vendor phase, after `stop-service`, and the service is not started again before `js-upgrade-newdb` runs. The previous plan restarted the server between the export and the vendor run, and every repository change made in that interval was discarded when the script rebuilt the database from the export (review §1.6, ADR-0025). `samedb` keeps the export in the backup phase with its restart.
- §10.2, §7.4: a new step, `stage-keystore-init`, writes `keystore.init.properties` into the target package's buildomatic so the vendor script finds the server's keystore; a fresh package has none and the script, run as jrsctl's account, would otherwise create a new keystore and leave the repository's passwords undecryptable. Any vendor run that prints setup.xml's `A new encryption key and a new keystore are about to be created` now counts as failed whatever it exited with, and the upgrade rolls back to point B, which restores the saved keystore (review §1.4).

## Draft 1.1 amendment — 2026-09-17 (official hotfix packages)

- §8.1, §8.2: `hotfix verify` and `hotfix apply` accept an official Jaspersoft cumulative hotfix package as support publishes it, and derive a bundle from it rather than running a second apply engine (#66, ADR-0024). Detection is by shape: a ZIP with `readme.txt`, no `manifest.json`, and `jasperserver[-pro].zip` or `js-install.zip` inside. The conversion streams the package into a bundle under the jrsctl home named after the package's SHA-256, so planning and then applying converts once, and the derived manifest carries every payload hash, so the ordinary verifier checks the conversion. Webapp entries map to `webapps/<server.webappName>/`, installer entries to the installation directory. An entry is `replace` when the file exists on this server and `add` when it does not, whatever the readme's own added/modified lists say; the readme's "Deleted files" list and the glob deletions of its "Important" section become `delete` entries, expanded against this installation and never covering a path the package itself lays down. The derived id is `JRSHF-<version>-<date>-<time>`, which the manifest schema's id pattern now allows beside `JRS-<version>-HF-<nnnn>`. Such a package carries no signature, so `--allow-unsigned` is required and audited, and the plan prints the package's SHA-256 to compare with the support portal. The readme's manual steps (SQL for particular databases, optional properties, settings to re-apply in overwritten files) are plan warnings; jrsctl runs none of them.

## Draft 1.1 amendment — 2026-09-16 (field test)

Changes from the first field test of 1.3.0 and 1.4.0 by a JasperReports Server support engineer, whose finding was that the tool asked an administrator to learn YAML, environment variables, bundle signing and raw Markdown before doing anything useful.

- §12.0: `init` proposes `superuser` for the commercial edition and `jasperadmin` for the community edition (#59). Interactively it lets the operator replace each reviewed value, validated as `--set` is, and offers to store the server and database passwords in `secrets.enc` with `enc:` references, stored only after the write is confirmed (#63).
- §17 (embedded help): `--help` ends with worked examples for every command, held in one place and parsed against the command tree by a test (#61). `--explain` and `jrsctl docs` render Markdown as plain text when standard output is a terminal and keep the Markdown when piped; `docs --format auto|text|markdown` chooses explicitly (#60). `hotfix build` and `keys generate` are hidden from their groups' help and `--explain`, since they are for bundle authors (#62).
- §13 (console): on Linux without `DISPLAY` or `WAYLAND_DISPLAY` and with a loopback bind, `console` opens no browser and prints the `ssh -L` command that reaches it from another machine (#64).
- §5.2: on Windows, restricting a secret file inside a home jrsctl created no longer leaves it with an empty access list; the `icacls` call that removes inherited entries also grants the owner full control.
- Documentation: the README says no Java has to be installed and which Java buildomatic uses; CONTRIBUTING says why jrsctl stays on Java 21 and asks for an issue, not `-DskipTests`, when a test fails on one machine (#65).
- §5.1: `jrsctl config set <key> [<value>]`, `config unset <key>` and `config keys` change and list settings without editing `config.yaml`. The file alone is validated as `--set` is before it is written, and the previous file is kept as `config.yaml.bak`. A password key takes a reference, or a password typed without echo and stored in `secrets.enc`, never a password on the command line. `config show` notes values an environment variable or `--set` overrides (#70).
- §9.2, §9.3: `export` keeps the service running by default with either strategy; `export --stop-service` keeps the previous stop and start around `js-export`. The import, its pre-import snapshot and the upgrade's point-B export still stop the service (ADR-0021, #67).
- §9.2, §12.0, §12.1: REST `export` and `import` run from a machine with no installation configured (`jrsctl init --remote <url>`). A plan that would need the vendor tools there is refused while planning with exit 2, and `doctor` skips its local checks (#68).
- §5.1, §12.0, §12.1: `database.type`, `database.url` and `database.username` default to the values in the installed buildomatic's `default_master.properties` when `config.yaml`, the environment and `--set` leave them out; `init` no longer copies them, and `doctor`'s `database` item names a configured value that disagrees with the file (#73).
- §5.1: `jrsctl.properties` is accepted in place of `config.yaml`, with the same dotted keys and literal values; both in one home is refused, `init --format properties` writes it, `config show --format properties` prints it, and list values are comma-separated wherever a string is given (ADR-0022, #74).
- §10.3: `jrsctl customizations scan --vendor <path> [--register]` compares the installed webapp with the vendor's untouched copy (unpacked distribution, webapp directory or war, read as a stream) and lists changed, added, installer-written and removed files. Registration takes the vendor file's hash as a changed file's original (#72).
- §17: `jrsctl` without a command, on a terminal, opens a guided menu that asks for each job's inputs, prints the equivalent command line and runs it through the ordinary CLI. Without a terminal, or with `--json` or `--non-interactive`, the usage error (exit 1) is unchanged (#71).
- §10.2: the upgrade plan ends with `point-config-at-target`, which sets `server.buildomaticDir` to the target package's buildomatic after saving `config.yaml` in the upgrade's snapshot set; `upgrade rollback` gains `restore-jrsctl-config`. The buildomatic discovery rules are worded in plain language (#69).

## Draft 1.1 amendment — 2026-09-16

- §8.1, §8.2 step 3: `Preflight` refuses a `replace` entry whose path does not exist on the server, as it refuses an `add` whose path does (#55). Such an entry was swapped in as an `add` while the plan promised a snapshot and a restore that could not exist (#56). A hotfix installed before this change with such an entry still rolls back cleanly: `hotfix rollback` deletes every file recorded without a pre-install hash, whatever its action.

## Draft 1.1 amendment — 2026-09-15

- §14 Phase 7, §18: the portable image ships a third launcher, `bin/jrsctl.ps1`, for Windows schedulers and scripts (ADR-0008 amendment, #33). Ctrl-C through the batch launcher leaves `cmd.exe` waiting on "Terminate batch job (Y/N)?": measured on Windows 11 against the v1.4.0 archive, the caller hung until the process was killed and never saw an exit code, while the same command from PowerShell ended within a second with one. The batch launcher is unchanged and stays the interactive default; the operator guide's Ctrl-C note now points automation at the PowerShell launcher, which also reads `JRSCTL_JAVA_OPTS`, rather than at the bare runtime invocation.
- §8.1, §8.2 step 3: `Preflight` refuses an `add` entry whose path already exists on the server. `Snapshot` keeps only files to be replaced or deleted and `hotfix rollback` removes every added path, so an `add` over an existing file overwrote it with no way back (#55). The §8.1 manifest rules now say which action fits which path, and the §8 example ships its renamed jar (`foo-1.2.3.jar`, superseding `foo-1.2.2.jar`) as `add` with `replaces` instead of `replace`, as `docs/hotfix-authoring.md` and its template do.
- §9.4: an import start the server may have accepted is fatal rather than retried. `StartImport` writes `import-started.txt` before the POST; 408, 429 and 503 remove it and stay retryable; a 502 or 504, an unreachable server, or a marker without a task id on a later execute end the run without a second upload and without re-importing the pre-import snapshot over an import that may still be running (ADR-0017, #44).
- §10.2, §10.3: a restored webapp is unpacked beside Tomcat's `webapps/` (`<tomcat>/.jrsctl-restore-<name>`) instead of inside it, where a Tomcat started after a crash would deploy the staging tree; a staging tree left by an earlier version is removed first (#48). Planning an upgrade with `--reapply-hotfixes` no longer leaves `runs/upgrade-reapply/<slug>.zip` behind: planning deletes the ZIP it builds to plan the apply, and the new step `repack-bundle`, embedded before each re-applied hotfix's steps, writes it when the run reaches reconcile (#49).
- §5.1, §11.4: new optional key `server.auth.tokenLocation` (`query`, the default, or `header`); `header` sends the pre-authentication token as the `pp` request header, which JasperReports Server reads when `tokenInRequestParam` is `false` or unset (ADR-0018, #45). The form login body is encoded from the password's `char[]`. `--storepass` stays on the `js-import` command line, the only form the vendor tool offers (ADR-0020, #51).
- §7.4, §11.4: the vendor tools no longer inherit `JRSCTL_*` variables or the variables configured `env:` secret references name; `ProcessRunner.Request` gains the set of names to withhold (ADR-0019, #47).
- §11.4: a home jrsctl creates on Windows gets one inheritable owner entry and a protected DACL, as a Linux home gets `rwx------`; an existing home is left alone (#50).
- §12: the capability probe takes `REST_LOGIN` from the compat matrix for listed versions and probes only unlisted ones; form login detects `/rest_v2/login` with the credentialed login and falls back to `j_spring_security_check` on 404, so no supported server receives a login without credentials (#46).
- §5.6: retention also removes the run directories of ended, unprotected runs older than the cut-off, under the snapshot protection rules (#53).

## Draft 1.1 amendment — 2026-09-14

- §4, §7.3, §7.4, §8.2, §10.2: the service stop, start and wait steps are one implementation for every plan, including vendor export and import, and live in `jrs` (`jrs.service.ServiceSteps`), where `ops` already imports them (ADR-0015, #43). The vendor strategy had kept its own copy, which recorded a stop only after it succeeded, waited out a refused command and did not refuse an `UNKNOWN` state; a stop that went wrong half-way could leave the server down after a failed vendor export or import. Its wait-for-server now polls `serverInfo` with the §6.5 backoff under the same ten-minute cap, as the other plans do. Step ids are unchanged.
- §7.4: jrsctl adds `-Djs.cache.provider=<value>` to the `JAVA_OPTS` it passes the vendor wrappers, read from buildomatic's `build_conf/default/cache.properties`, else `conf_source/iePro/cache.properties`, else `infinispan`, unless the inherited `JAVA_OPTS` already names the property. `js-export.bat` never passes it, so the export tool's Spring context failed with `Invalid profile [null]` on every Windows host and wrote no archive (#39). No vendor file is edited.
- §5.1, §5.3: new optional key `service.forceStopAfterSeconds` for the `catalina` and `ctlscript` kinds, off when absent, below `service.stopTimeoutSeconds`, refused for other kinds (ADR-0016, #42). JasperReports Server leaves non-daemon threads behind, so its JVM outlives `catalina stop` and every stop timed out. When the key is set, the JVMs the process scan attributes to the watched directory are ended once after that grace period and the fact is logged; unreadable JVMs, other Tomcats and cancelled stops are left alone.
- §13.3: logback 1.5.19 to 1.5.38 (Dependabot, three low advisories on `logback-core`). WireMock's test-only transitives httpclient5 (5.6.4), httpcore5 and httpcore5-h2 (5.4.3) are pinned in dependency management to patched releases. Two advisories stay open in test scope while WireMock is 3.x, and their alerts are dismissed as test-only: handlebars 4.5 removed a helper class WireMock 3.13.2 loads, so handlebars stays at 4.3.1; and the Jetty 11 fixes were never published to Maven Central, so Jetty stays at 11.0.26. WireMock 4, on Jetty 12, is still a beta. The console ships Jetty 12.1.12, which none of them affects. The approved list is unchanged.
- §7.4, §9.4: a vendor export or import counts only when the export/import command printed `Done` after `Processing started` with no `ERROR BaseExportImportCommand`. Ant's `BUILD SUCCESSFUL` comes from the validation that runs before the import, and the command threw after it while `js-import` exited 0. The import was recorded as done, and in the rollback the failed re-import of the snapshot ended the run as rolled back (exit 3) instead of rollback incomplete (exit 4) (#40). A pre-import snapshot with entries but no `index.xml` holds none of the targeted resources, so its rollback re-imports nothing instead of running the vendor importer, which threw `NullPointerException: entry` on it (#41). Both were found running #31's import on a throwaway clone.
- §7.4, §12.1: vendor tools run with `vendor.javaHome/bin` first on `PATH`, because the export/import wrappers start their Java class with the first `java` on `PATH` unless a `java` folder sits next to buildomatic; a buildomatic moved away from the installation (ADR-0013) therefore ran on the machine's default JDK and failed while exiting 0. `doctor`'s `vendor` item warns when the vendor setup script will find no Ant (`apache-ant` next to buildomatic, or `ant` on `PATH`). On Windows with UAC the vendor tools need an elevated session, because their date and time helpers start Registry Editor; the operator guide says so. Found running #31 against a throwaway clone.
- §5.3, §12.1: on Windows the `catalina`, `ctlscript` and `manual` service kinds always read Tomcat as stopped, because the JDK returns no process command lines there, so the stop before vendor export/import and before a `WEB-INF/lib` or `WEB-INF/classes` hotfix was skipped (issue #38). Windows now reads `Win32_Process` through Windows PowerShell by absolute path with a fixed encoded script (ADR-0014). A scan that cannot run, or a JVM of another account whose command line cannot be read while it listens on one of the watched Tomcat's `server.xml` ports, yields `UNKNOWN` rather than `STOPPED`, so the service steps refuse instead of skipping the stop. `windows-service` was not affected.
- §5.1, §7.4, §10.2, §12.0, §12.1: the installed buildomatic directory is no longer assumed to be `<installDir>/buildomatic` (ADR-0013). New key `server.buildomaticDir`, authoritative when set: a value that cannot be reached fails and nothing is substituted. Without it, `<installDir>/buildomatic`, then an installed tree (this platform's `js-ant` plus `default_master.properties`, which an unpacked upgrade package lacks) beside `server.tomcatDir` or `installDir` or inside a `jasperreports-server*` directory next to it; two matches are refused as ambiguous. One resolver serves doctor (`vendor`, `permissions`), init (new `--buildomatic-dir`; the key is written with its source), the default JDBC driver directory, the keystore location from `keystore.init.properties`, the vendor export/import strategy and the upgrade backup. Rollback restores to the path the upgrade recorded in its point-B manifest. Upgrade planning refuses an unreachable or ambiguous directory, and one inside the target package. Doctor warns on a Windows UNC path, which `cmd.exe` refuses as the working directory of the batch wrappers.

## Draft 1.1 amendment — 2026-09-13

- §10.1, §10.2 steps 3 and 10, §17 Phase 5: `--mode newdb` does not leave the existing repository database untouched. The vendor's `js-upgrade-newdb` drops the database named in `default_master.properties`, recreates it with the target schema and imports the export given on its command line, and jrsctl writes that properties file from the installed one, so the database it names is the one in use. Both modes now require `--db-backup-confirmed`; `confirm-db-backup` is in every upgrade plan and audits the mode; every upgrade and rollback plan carries the files-only rollback sentence plus a line saying what the script does to the database, and the rollback plan after a `newdb` run names the point-B `full-export.zip` as the backup the operator can re-import. `RunVendorUpgrade` passes that export as the argument `js-upgrade-newdb` requires (it was called with none and the wrapper refused every time) and the `js-ant` fallback runs the target the wrapper itself runs, `upgrade-minimal-<ce|pro>` with the strategy properties, instead of targets that do not exist. ADR-0012; items U1 and U2 of `docs/reviews/2026-09-13-codebase-assessment.md`.
- §8.3: the hotfix rollback plan is built from the manifest in the installing run's bundle copy and refuses (exit 2) when that copy is gone, instead of warning and skipping the SQL rollback while still recording `ROLLED_BACK`; and it stops the service when the manifest says `restart: required`, not only for files under `WEB-INF/lib` or `WEB-INF/classes`, the rule apply already followed. Items H1 and H2 of the same assessment.
- §5.5: a process that holds the run lock never opens a second handle on `runs.lock`. On Linux the lock is a POSIX record lock, which the kernel drops the moment any descriptor of the process on that file is closed, so the doctor `lock` check (run by the console on every dashboard refresh) and the console's own health view, both of which read the holder text through `Files.readString`, released the live run's lock; a second `jrsctl` then saw the lock free and the run pending, exited 8, and `runs recover --resume` re-executed a step still in flight. `RunLock` keeps the locks the process holds in a registry keyed by lock file, `heldBy` and `readHolder` answer from it before touching the file, every open of the file happens under one monitor, and doctor and the console judge the lock by trying it rather than by the pid text a crashed process leaves behind. A child-JVM test holds the lock, probes it the way doctor does, and the parent checks from outside that the OS lock is still there. Items E1 and E8.
- §13.1, §13.2: the console's contract grew on 2026-09-12 (commit fd6526e) without the spec following. The endpoint table now lists every route the console serves: the launch-code exchange, resume, hotfixes, smoke (GET and POST), customizations (list, diff, register, unregister), snapshots (list, prune), config, selfcheck, keys and the repository tree; the view list names the pages. Item B4.
- §9 (import rollback), §10.2 step 12, §5.8, §5.2, §13.1, §6.2, §12.0: the import poll that gives up while the server still reports the task running, or that gets a definitive HTTP error about it, ends the run as a fatal failure (exit 4) instead of a recoverable one, because compensating the import phase re-imports the pre-import snapshot on top of an import still in flight (U3). Hotfix reapply classification judges `replaces` targets against the target package's webapp, unpacked or inside its war, at plan time, since apply already removed those files from the running webapp (U4). The redactor also masks the JSON-string-escaped form of a secret, which the JSON outputs produce by serialising before they redact (S1). `--passphrase-file` is refused unless owner-only, the gate every `file:` secret passes (S2). The console's snapshot prune takes the run lock the CLI's `runs prune` takes and answers 409 while another run holds it (S3). The CLI recomputes the plan fingerprint after the operator's answer by rebuilding the plan from its stored arguments, as the console does; it used to hand the runner the plan's own fingerprint, so the §6.2 gate could never fire from the command line (E2). `init --json --non-interactive` without `--yes` exits 2 with an error document instead of 0 (P2). The development version moves to 1.2.0-SNAPSHOT after v1.1.0 and CONTRIBUTING gains the post-tag bump (B6).
- §5.4, §5.5, §5.8, §13.1, §14, §20: `runs.recordRunEnd` refuses a second terminal state for a run (E7); a `state.db` written by a newer build is refused at open instead of read and written blind (E6); a journal failure on the run's own first row is a refusal with nothing changed (exit 2), not a rollback-incomplete failure (E5); `keys remove` validates the name the way `keys add` does (S5); picocli's parse errors pass through the redactor like every other message (S7); the `chcp.com` probe waits before it reads (P6); `POST /api/runs/{id}/cancel` and `POST /api/auth/launch` have schemas and a test walks the router, not the map, so a route cannot ship without one (B5); `jrs` has a coverage floor of 78 percent (B7); the SBOM is uploaded from one package leg (B8); CI builds with the repository's Maven wrapper (B10).
- §6.6, §8.1, §5.3, §12: `runs recover` refuses (exit 2) when the journal names a step the rebuilt plan does not carry, since the installation changed under the stored plan (E3); a rollback compensates again a step whose compensation had already failed instead of skipping it and reporting `ROLLED_BACK` (E4); a hotfix bundle's unpacked payload has a 2 GiB ceiling, enforced while unpacking, before the disk-space preflight can size anything (H7); the console's browser launcher is started and left alone through `ProcessRunner.launch` rather than run under a kill-on-timeout budget that could kill the browser (P1); doctor's permission probe for `WEB-INF/lib` and `WEB-INF/classes` writes its temporary file in `WEB-INF`, which carries the same permissions and is not watched by a reloadable context (P7).
- §8.2 step 1, §8.3, §6, §5.2, §5.3, §11.2, §12: `--allow-unsigned` waives a missing signature only; a signature that is present but verifies against no trusted key is refused whatever the flag says, because the bundle names no signer and a tampered bundle looks the same as an unknown one (H3). A step may declare that its failure undoes the whole run (`Step.rollbackAllOnFailure`); `record-installed` does, so a state-store failure after the swap ends as a true rollback rather than "rolled back" with the files in place (H4). The systemd controller reports `stopping`, not `stopped`, while a Tomcat JVM outlives an `inactive` unit (H5). A later hotfix whose manifest `requires` the target blocks its rollback like one sharing its files, and `--cascade` includes it (H6). The console's local-auth password is compared as bytes and never becomes a `String` (S4). `EncryptedSecretStore` takes the platform's owner-only restriction, so `secrets.enc` is owner-only on Windows too, not only where POSIX bits exist (S6). The ctlscript and catalina controllers fail fast when the script cannot run or refuses, as `sc.exe` and `systemctl` already did (P3). `init` confirms a detected service's executable under the Tomcat directory (`sc qc`, `systemctl show`) and says in the report when it could not (P4). Items H3–H6, S4, S6, P3 and P4 of the assessment.

## Draft 1.1 amendment — 2026-09-10

- §4, §5.4, §6: the engine no longer depends on the state package. `core.engine.Journal` is the six calls the Runner and recovery make, `core.state.StateStore` implements it, and the journal's own types (`RunRecord`, `Transition`, `TerminalState`), the run lock and `Recovery` live in the engine with it; `StateStoreException` is a `JournalException`, so a failed journal write ends a run without the engine knowing the journal is SQLite. The store itself is a facade over one SQLite session (`Db`) plus one class per aggregate (runs, transitions, hotfixes, customizations, plans, snapshots, servers, audit); its raw `executeUpdate` is package-private and ops deletes through typed methods instead of concatenating ids into SQL. Roadmap item 16 of `docs/reviews/2026-09-10-codebase-assessment.md`.
- §4, §8.2, §10.2, §13.1: the four files the assessment called god files are split. The apply plan's steps are one file per phase, as the upgrade package already was; the backup archive is a sealed `ArchiveFormat` with a tar.gz and a zip arm instead of a switch inside each of create, extract and entries; the hotfix operations hand the rollback chain and the unpacked-bundle workspace to classes of their own; the console's views are split by area. Plan rebuilding, the run glue, the plan document and the strategy flag move from `app` to `ops`, where the console and the command line share one copy. Roadmap item 17.
- §14, §20: a JaCoCo line-coverage floor runs in `verify` on the two modules that decide what happens to a server: 80 percent on core, 78 on ops. Ops is lower because the tar.gz format's POSIX-only code cannot execute on the Windows build machine and the gate has to pass on both. Roadmap item 18.
- §5.2, §5.5, §11.2, §11.3, §13.1: console and secret-file hardening. A secret file is created empty, restricted, and only then written, so no byte of it exists under the inherited permissions; on Windows the inherited access control entries are dropped and the result is verified, and a file that cannot be made owner-only is deleted. The browser launch code is worth 10 seconds, only one is outstanding, and every exchange and refusal is audited; a home other accounts can reach gets no browser unless `--open` says so, and a home jrsctl creates is owner-only. The event stream refuses an unknown run with a 404 document instead of an empty `text/event-stream` the browser reconnects to for ever, each session heartbeats from its own writer rather than a shared scheduler, its backlog is bounded and a browser that stops reading is told the stream lagged, and the front end stops reconnecting after eight attempts. The support bundle computes the live doctor report before the response is committed, tails the event stream, and reads the log named by `jrsctl.log.file`. Shutdown refuses new runs, cancels and waits for the live ones, and only then stops the listener; Ctrl-C on the console closes the state store. The run lock is checked before the pending-run check and by trying the lock, so a run another process is executing is exit 9 rather than a misleading exit 8 telling the operator to recover it. Found as items 4.1, 4.2, 4.7, 4.8 and 4.9 of `docs/reviews/2026-09-10-codebase-review.md`, with the exit-code ordering found by the new two-process acceptance test.
- §5.4, §13.3, §16: dependency and fault-injection hygiene. `state.db` tolerates two processes opening one home at the same moment: the pragmas, the integrity check and the migrations are retried while another connection holds the write lock, instead of one process failing with SQLITE_BUSY and no store. The `versions-maven-plugin` answers "what is stale?" locally, with a ruleset that ignores pre-release versions; picocli, slf4j, JUnit, WireMock, Testcontainers and Mockito are raised to their current releases. New fault coverage: a file write that fails half-way through a restore, two connections writing one state store, a host clock corrected backwards, a connection the server resets mid-poll and mid-download, and two jrsctl processes against one home. Found as items 5.1 and 5.4 of `docs/reviews/2026-09-10-codebase-review.md`.
- §1.2, §5.1, §5.3, §5.4, §12.1, §12.3, §18: portability is now refused rather than assumed. An `os.name` that is neither Windows nor Linux, or an `os.arch` that is not x86-64, is refused with exit 6 naming the host and ADR-0002; `selfcheck` reports it as the `platform` item and exits 6. Linux service management is detected from process 1 (`/proc/1/comm`, `/etc/init.d`, OpenRC): `init` records what supervises the host and warns when a script stop would fight a supervisor, doctor carries the same finding as the `service-manager` item, and systemd is never assumed. Lock detection that cannot read another account's `/proc/<pid>/fd` says so: the hotfix preflight, the atomic swap and the rollback precheck warn instead of reporting the files as free. The SQLite native library is unpacked into `$JRSCTL_HOME/tmp` rather than the system temp directory, which a hardened Linux host mounts `noexec`, and `selfcheck` fails the `native-temp` item when the directory in force is on such a mount. Console output separates colour from glyphs: `--color auto|always|never` (`--no-color` is `never`) and `--ascii`, colour only where the terminal interprets escapes, glyphs only where the output code page can carry them, and Windows child-process output decoded with the console (OEM) code page. Log lines carry the date and the zone offset. The `dist` profiles activate only on Windows x86-64 and Linux x86-64, and packaging on any other host is refused by the enforcer and by `RuntimeModules`. Found as items 3.1 to 3.7 of `docs/reviews/2026-09-10-codebase-review.md`.
- §5.1, §7, §9.2, §9.3, §12: transient HTTP answers (408, 429, 502, 503, 504) and an unreachable server are retried: the export and import polls tolerate up to five in a row, the start and download steps return retryable failures, and a `Retry-After` is honoured as a floor under the backoff. A form session that ends is re-established once and the request replayed. File transfers are abandoned when no byte arrives within the idle timeout or the run is cancelled. The keystore is located by `buildomatic/keystore.init.properties` first, then the account's home (Windows service accounts resolve to their profiles). The source keystore options ride on the archive import (`--keystore`, `--storepass`); there is no separate keystore import. A capability probe counts a 404 as presence only with the JSON task error; unknown versions and editions are reported as unknown. Vendor wrapper arguments are quoted for `cmd` and paths with spaces are refused on Linux. `network.proxy.noProxy` bypasses the proxy, Basic authentication works over CONNECT tunnels, and a trust store adds to the runtime's CA set. Found as items 2.2 to 2.9 of `docs/reviews/2026-09-10-codebase-review.md`.
- §6.4, §8.2, §9.2, §12: every wait a run can sit in observes the cancellation token within one sleep slice: the export/import poll backoff, the wait-for-server backoff, the smoke export probe (whose cancellation propagates instead of counting as a failed export) and every service controller's stop and start. Completes review item 1.11 and recommendation 12 of `docs/reviews/2026-09-10-codebase-assessment.md`.
- §5.4, §5.6, §8.2, §8.4, §10.3: every `state.db` timestamp is stored fixed-width at millisecond precision (schema version 2 rewrites the ordered and compared columns); `hotfix_files` and `customizations` carry a canonical `path_key` (absolute, normalised, case-folded where the file system folds case) that the overlap, LIFO and customization queries match on; the `WEB-INF/lib` and `WEB-INF/classes` service-stop rule is case-insensitive. The hotfix preflight, the upgrade webapp backup and snapshot creation check free space per volume (staging, snapshot and landing each on the volume that will hold them, existing file sizes for the snapshot, a 64 MiB margin). `StageFiles` is a mutating step with a compensation, the staging tree is removed after a success, and retention pruning covers pre-import zips and upgrade sets under the existing protection rules. Found as items 1.14, 1.15, 1.16 and 1.19 of `docs/reviews/2026-09-10-codebase-review.md`.
- §8.1, §8.2, §10.2: a `replaces` entry may not name the file it accompanies nor any file the hotfix installs, compared case-insensitively after normalisation, and the atomic swap has a postcheck that re-hashes every landed file and confirms every deletion. Backup archives keep any name the file system allows; only a `..` segment or an absolute root is refused on extract, and a symbolic link whose target is absolute or leaves the tree is refused when archiving and when extracting. Found as items O3 and O4 of `docs/reviews/2026-09-10-codebase-assessment.md`.
- §8.2, §8.3, §10.2: the service stop, start and wait steps of the hotfix and upgrade plans are one implementation (`ops/service/ServiceSteps`). A stop records that this run stopped the service before it acts, so its compensation restarts the service exactly then, including after a stop that went wrong half-way, and never a service the operator had stopped (review finding 1.13); wait-for-server always contacts the server rather than a memoised identity; start waits up to ten minutes in every plan.
- §5.5, §6.5, §12, §18: `--non-interactive` never confirms; only `--yes` does, and a plan that needs confirmation under `--non-interactive` or `--json` exits 2. Without either flag the question is asked on the terminal, or on stdin when stdout is piped, with end of input meaning no. Ctrl-C ends the process with the run's exit code after the outcome block is written (a guard in the shutdown hook cancels, waits for the worker and the output, then halts), never the shell's 130 or 143. An exception nobody mapped is logged with its stack trace, exits 2 unless a run has started (then 4), names the log file, and never prints `error: null`. Logback's console appender is capped at WARN and switched off under `--json`, so standard error is silent in JSON mode; `jrsctl --json` with no command emits the error document, and `jrsctl` alone is a usage error (exit 1) with the usage on standard error. Found as items 4.3, 4.4 and 4.5 of `docs/reviews/2026-09-10-codebase-review.md`; the test that asserted JSON-mode silence now captures the process's standard error rather than picocli's writer.
- §5.4, §5.5, §12.1: `state.db` is checked with `PRAGMA quick_check` on every open and refused, with a move-aside remediation, when it fails; `doctor` reports the same check as item `state`. `StateStore.close()` and `RunLock.close()` never throw: both run after a run's outcome is journaled, so a failure to close is logged rather than turning a finished run into an error. Found as item 1.18 of `docs/reviews/2026-09-10-codebase-review.md`.
- §16, §20: the adapter contract suite runs on every build against recorded servers, one per compat-matrix row (ADR-0011): `RecordedJrsContractTest` replays each recording under `jrs/src/test/resources/recordings/` through the real adapter and fails when a row has no recording or a recording carries a credential; `RecordJrsTest` records a live server. The 10.0.0 PRO row is recorded from a real server, the other nine are synthesised from their recorded `serverInfo` fixtures and marked as such. The `needs-jrs` live suite stays for when §19 Q6 names an image. The `integration` CI job leaves the release gate while ADR-0007 is deferred, since it runs zero tests.
- §13.3, §20: the product licence is GPL-3.0-only, recorded in ADR-0010. The spec never named a licence; `LICENSE` was GPL-3.0 while the README claimed Apache-2.0 under an all-rights-reserved line. The README, root pom (`<licenses>`), `CONTRIBUTING.md`, the shipped `README.txt` and `LICENSE-THIRD-PARTY.txt` now name it by SPDX identifier, the portable image carries the licence text, the dual-licensed libraries are used under their GPL-compatible arm, and `Phase0SkeletonTest` and `Phase7DistributionTest` guard both. Pending Actian legal review.
- §11, §20: a release is a tag. CI sets the version from the tag with `versions:set`, builds every job with the `release` profile (enforcer `requireReleaseVersion` and `requireReleaseDeps`), checks that both archives carry the tag's version and match their checksums, signs archives, checksums and SBOM, and publishes; a tag containing `-` is a pre-release. `project.build.outputTimestamp` makes the jars and archives reproducible (the jlink image stays as ADR-0003 says). Every action in the workflows is pinned to a commit and every job has a timeout, guarded by `Phase0SkeletonTest`; the Maven wrapper verifies the distribution's SHA-256. The dependency-check plugin moves to 13.0.0, since 9.2.0 cannot reach the NVD even with a key; the audit job loads bulk data from the project's daily NVD mirror and caches its database between runs, because a full REST-API load exceeded the job timeout.
- §13.3: dependency versions raised past the advisories the release audit flagged: jackson 2.17.2 to 2.22.2, logback 1.5.17 to 1.5.19, sqlite-jdbc 3.48.0.0 to 3.53.4.0, commons-compress 1.26.2 to 1.28.0, and commons-lang3 (transitive through commons-compress, not a new direct dependency) pinned at 3.20.0 in dependency management so the SBOM never carries an old copy; assertj 3.26.0 to 3.27.7 in tests. Javalin 6.4.0 to 7.2.3, which moves the console from Jetty 11.0.24 (end of life, four High advisories) to Jetty 12.1.12; Javalin 7 registers routes, filters and handlers inside the config block, so the console builds its auth and API objects before the server. `kotlin-stdlib`, transitive through Javalin, is pinned at 2.4.20 (CVE-2026-53914). §20: the audit judges what ships, as the SBOM does: test-scope dependencies are skipped and the acceptance module, which ships nothing, is excluded from the aggregate; its test-only findings are listed in `docs/BUILD_STATUS.md`. The approved list is unchanged.
- §12, §13: three flags exist in the tool and the operator guide but were never listed in the spec: `init --force` (overwrite an existing `config.yaml`), `runs prune --dry-run` (list without removing), and `console --bind <addr> --port <n>` (override `console.bind` and `console.port`). Recorded here rather than silently.
- New documents: `docs/recovery-runbook.md` (embedded in the jar as `jrsctl docs recovery-runbook`), `docs/compatibility.md` (the matrix rendered from `compat/matrix.yaml`), and an "Air-gapped operation" section in the operator guide, closing the documentation gaps of review item 5.6.
- §6.3: a journal write that fails ends the run with a `Failed` outcome (exit 4 when a mutating step already ran, else 2) and a `RunFailed` event naming `runs recover`; it no longer escapes as an exception. §6.5: cancellation is noticed inside a retry backoff and inside a service-state wait, not only between steps. §5.3: a service-control command the platform refuses raises `ServiceControlException` at once with the command, exit code and remediation instead of being waited out; a state query that cannot run still yields `UNKNOWN`. Found as items 1.10, 1.11 and 1.12 of `docs/reviews/2026-09-10-codebase-review.md`.
- §11.2: `/api/auth/launch` keeps the Host gate and skips only the token check, so a DNS-rebinding page cannot trade a launch code for the token. Found as item A1 of `docs/reviews/2026-09-10-codebase-assessment.md`.
- §9.2: refused credentials (HTTP 401/403) on a capability probe are an error, not a failed probe; the command exits 2 rather than falling back to the vendor tools. An import that brings a source keystore always uses the vendor strategy, since `js-import --keystore` must run against a stopped server. Found as items J1 and J2 of `docs/reviews/2026-09-10-codebase-assessment.md`.
- §5.8, §6.3: redaction is an engine guarantee. `Runner` passes every event through `RedactingEventSink` before any subscriber sees it, and affected URIs lose user-info and query. Found as item C2 of `docs/reviews/2026-09-10-codebase-assessment.md`.
- §5.2: `secrets.enc` is version 2. The machine-bound salt uses `/etc/machine-id` (Linux) or the computer name (Windows) rather than the DNS host name, which changed with the resolver. A version 1 file that refuses the current identity is retried with the legacy host name and, when that unlocks it, rewritten in place as version 2; a version 2 file is never retried, so the binding guarantee is unchanged. Found as item C1 of `docs/reviews/2026-09-10-codebase-assessment.md`.
- §6.3, §6.6, §14 phase 1: a `Recoverable` failure compensates the failing Step itself first (when it is mutating and its `execute` ran) and `runs recover --rollback` also compensates a mutating Step the journal left `RUNNING` or `FAILED`. Draft 1.1 compensated only succeeded Steps, which left a half-swapped `WEB-INF/lib` or a half-migrated webapp in place and then restarted the service on it while reporting exit 3. Recorded in ADR-0009; found as item 1.9 of `docs/reviews/2026-09-10-codebase-review.md`.

## Draft 1.1 — 2026-09-08

Applies every recommendation from `docs/spec-review-2026-09-08.md`. Item references (A1, B3, …) point at that review.

### Scope (A1–A7, §1.2, §1.3, §4, §14)
- Removed GraalVM native-image, ARM64, MSI/EXE/DEB/RPM installers, reproducible-build check, and OS keyrings from v1; each is now an explicit non-goal to be recorded as ADR-0001..0006.
- Phase 7 delivers portable ZIP/tar.gz with a jlink runtime only.
- Four version adapters collapsed into one capability-driven `RestJrsAdapter`; quirk classes added only on demonstrated drift.
- Modules reduced from nine to six: `core`, `jrs`, `ops`, `app`, `dist`, `acceptance`. Engine lives in `core`; CLI and console live in `app`.
- Phases reordered: Hotfix (3) before Export/Import (4); Upgrade (5) before Console (6).

### Correctness (B1–B8)
- §10.1: `--mode newdb` is the default; `samedb` requires `--db-backup-confirmed` and the Plan states that database rollback is the operator's responsibility.
- §5.3, §8.1, §8.2: replace-on-restart strategy removed; any change under `WEB-INF/lib` or `WEB-INF/classes` stops the service on both OSes; `restart: none` validated against that rule.
- §5.1, §8.1, §8.2: `database` config section added; JDBC driver loaded from the JRS buildomatic tree; SQL must be idempotent and carry `rollbackFile` or the bundle is marked irreversible; transactional-SQL promise removed.
- §5.4, §5.5: JSONL journal removed; SQLite `step_transitions` (WAL, `synchronous=FULL`, append-only) is the single source of truth; JSONL is only a support-bundle export.
- §6.1: every `Step.execute` must be idempotent; resume re-executes the interrupted step; crash-injection tests verify convergence.
- §5.1, §5.3: `service.kind` with `windows-service | systemd | ctlscript | catalina | manual`; state polled, never assumed.
- §5.5: `runs.lock` file lock; exit code 9.
- §5.5: pending recovery in non-interactive mode fails with exit code 8.

### Design simplifications (C1–C19)
- §15, §16: Java 21. §5.1: `vendor.javaHome` for buildomatic, verified by `doctor` against the matrix.
- §11.1, §13.3: BouncyCastle removed; JDK Ed25519 and AES-GCM used.
- §5.2: secret sources are `env:`, `file:`, `enc:`; non-interactive passphrase via `JRSCTL_PASSPHRASE` or `--passphrase-file`.
- §7.3: `VendorCliAdapter` replaced by `ExportImportStrategy { Rest, VendorCli }`; vendor strategy always stops the service.
- §8.1: signature covers `manifest.json` only; manifest hashes cover `payload/`, `sql/`, `checks/`; unlisted files fail verification.
- §8.1: `files[].action` (`add | replace | delete`) mandatory.
- §5.4, §8.3: `hotfix_files` table; file-overlap conflict on apply; LIFO rollback with `--cascade`.
- §10.2: hotfix reapply and customization reapply are report-first; 3-way comparison for customizations; `--reapply-hotfixes` for non-interactive runs.
- §9.4: import rollback documented as best-effort in the Plan summary and operator guide.
- §5.1, §9.3: `server.runAsUser`; keystore resolved from that account's home.
- §5.7: compat matrix shipped unsigned.
- §0 rule 4: Plan/Step applies to mutating operations only.
- §5.1, §7.5: isolated mode defined as an HTTP host allowlist and enforced in the client.
- §11.2: per-launch console bearer token on all binds; `Host` header check; CSRF section replaced.
- §6.1: `CheckResult` for pre/postcheck; `phase()` on Step; sealed `StepFailure`; `StepRollbackFailed` event.
- §6.2: `PlanFingerprint` inputs enumerated; plans stored with a 30-minute TTL for the console.
- §5.9: sealed typed `Event` hierarchy replaces `Map<String,Object>`.
- §5.3, §15: streaming I/O requirement; Phase 1 acceptance includes a >2 GB hash under a heap cap.
- §5.8: redaction covers raw, Base64 and URL-encoded forms.

### Missing pieces (D1–D6)
- §8.4: `jrsctl hotfix build`.
- §12.0: `jrsctl init` detection wizard.
- §12.2: `smoke.reportUri` configurable; WARN if absent; PDF check specified.
- §5.1: `server.webappName` explicit.
- §18: exit codes 8 and 9; note that override flags do not change the exit code.
- §7.4, §19 Q5: `default_master.properties` written into the invoked buildomatic directory with snapshot/restore until Q5 is answered.

### Process (E1–E6)
- §0 rule 1: local acceptance gates the next phase; both-OS CI gates merge.
- §0 rule 10, §14, §16: `needs-jrs` is a release gate, never a phase gate; §19 Q6 names the image question.
- §0 rule 12: Windows 11 is the dev machine; Docker Desktop; `taskkill /F`.
- §0 rule 11: signing executes in CI only; local artifacts unsigned and recorded.
- §13.3: `logstash-logback-encoder`, `networknt json-schema-validator`; `bouncycastle` and `jna` listed as not approved without ADR.
- §0 rule 13, §17: spec lives at `docs/spec.md` with this changelog.

### Minor (F)
- §5.1: `auth.mode` default `basic`.
- §12.3: `selfcheck` verifies per-jar hashes against a build-time manifest.
- §8.1: `id` is the state-store key; `applies.versions` governs applicability.
- §5.6: retention also protects the most recent successful upgrade's snapshots.

## Draft 1.0 — 2026-09-08

Initial build contract. Preserved as `jrsctl-technical-design-spec.v1.0-backup.md` alongside the original in Downloads.
