# jrsctl

**The safe way to look after JasperReports Server.**

> **Disclaimer.** This software is provided "AS IS", without warranty of any kind, express or implied, including merchantability, fitness for a particular purpose, and non-infringement. jrsctl is **not** an Actian or HCLSoftware product, is **not** covered by any Actian support or maintenance agreement, and no maintenance, updates, or support will be provided. Use it at your own risk. Always back up JasperReports Server and its repository database, and test in a non-production environment before use.

> **Open source, free of charge, no maintenance and no support.** The current release is [3.0.0](https://github.com/robertgorsuch/jrs-ctl/releases/tag/v3.0.0). You may report bugs and requests as GitHub issues ([CONTRIBUTING.md](CONTRIBUTING.md), "Reporting a problem"), but nobody is committed to answer them, fix them or publish another release. Use it as it is, and try it on a copy of your server first.
>
> - Supported: JasperReports Server 7.1 to 10.x on Apache Tomcat, the rows of the bundled compatibility matrix (`core/src/main/resources/compat/matrix.yaml`). Only 10.0.0 PRO on Windows with PostgreSQL has been run against a live server; the other rows rest on recorded or simulated servers and fake vendor scripts (`docs/compatibility.md`, "Verification level"). `doctor` fails any other version with exit 6 (`--allow-unsupported` turns that into a warning, for diagnosis only), and `upgrade` refuses a path the matrix does not list with exit 6.
> - Each archive bundles a Java 21 runtime; `jrsctl selfcheck` shows which update.
> - [SECURITY.md](SECURITY.md) says how to check a download.

jrsctl checks your server's health, installs hotfixes, backs up and moves report content between servers, and upgrades the server to a new version. Before it changes anything it shows you exactly what it will do and asks you to confirm. If something fails partway, it puts things back the way they were.

It comes as one download with everything it needs inside. There is nothing else to install, and it works on servers with no internet access.

---

## What you can do with it

| You want to… | Command |
|---|---|
| Check the server is healthy | `jrsctl doctor` |
| Back up reports and folders | `jrsctl export` |
| Copy content to another server | `jrsctl import` |
| Install a hotfix, or take one out | `jrsctl hotfix apply` / `jrsctl hotfix rollback` |
| Upgrade to a new version | `jrsctl upgrade` |
| Load a repository into a new schema on a new version's buildomatic | `jrsctl repository load` |
| Move stored passwords to the modern format | `jrsctl passwords migrate` |
| Keep report jobs paused or running as they were across a move | `jrsctl jobs record` / `jobs resume` |
| Close an interrupted job you already put right by hand | `jrsctl runs abandon <id>` |
| Get a support bundle for a ticket | `jrsctl runs support-bundle <id>` |

---

## Before you start

- **Run jrsctl on the JasperReports Server machine itself** for health checks, hotfixes and upgrades. Backing up and copying content (`export`, `import`) also works from another machine: set it up there with `jrsctl init --remote https://your-server/jasperserver-pro`.
- **Use an account that is allowed to stop and start the server.** On Windows, open **Command Prompt** with **Run as administrator**. On Linux, use the account that runs the server, or `root`.
- **Have the JasperReports Server admin password ready** (`superuser` on the Commercial edition, `jasperadmin` on the Community edition; `init` proposes the right one).
- **No Java to install.** The download includes its own Java, used only by jrsctl. Nothing is installed on the machine, and jrsctl does not change the Java that JasperReports Server uses. For the server's own scripts (buildomatic) jrsctl uses the Java that came with your server, or the one you set as `vendor.javaHome`: Java 8 for 7.x, 11 for 8.x, 17 for 9.x and 10.x.
- **Supported:** JasperReports Server 7.1 to 10.x, Community and Commercial editions, on Apache Tomcat, on Windows or Linux (64-bit). Verified live so far: 10.0.0 PRO on Windows with PostgreSQL; try any other combination on a copy first. JBoss EAP, WildFly and servers in containers are not supported: `init` says so and stops (backing up and copying content with `init --remote` still works against them).

---

## Quick start

### Step 1: Download and unpack

Download the archive for your system from the [releases page](https://github.com/robertgorsuch/jrs-ctl/releases):

- Windows: `jrsctl-<version>-windows-x64.zip`
- Linux: `jrsctl-<version>-linux-x64.tar.gz`

Unpack it on the server, then open a terminal in the unpacked folder:

```bash
:: Windows (Command Prompt, run as administrator)
tar -xf jrsctl-3.0.0-windows-x64.zip -C C:\Jaspersoft
cd C:\Jaspersoft\jrsctl-3.0.0
```

```bash
# Linux
tar -xzf jrsctl-3.0.0-linux-x64.tar.gz -C /opt
cd /opt/jrsctl-3.0.0
```

> **How to type the commands.** This guide writes every command as `jrsctl …`.
> On **Windows** type `bin\jrsctl.cmd …` and on **Linux** type `bin/jrsctl …`.
> For example, `jrsctl doctor` becomes `bin\jrsctl.cmd doctor` on Windows.
> Options such as `--home <dir>` or `--json` can go before or after the command name; `jrsctl --home D:\jrsctl runs list` and `jrsctl runs list --home D:\jrsctl` are the same.
> For scheduled or scripted runs on Windows, use `powershell -NoProfile -ExecutionPolicy Bypass -File bin\jrsctl.ps1 …` instead: pressing Ctrl-C during a batch-file run makes Windows ask a question that stops the script from finishing.

### Step 2: Check the tool itself

```bash
jrsctl selfcheck
```

Every check should pass. This step doesn't touch your server. If one fails, the line names the problem; the download may be damaged, so download it again.

### Step 3: Connect jrsctl to your server

Tell jrsctl where JasperReports Server is installed. It finds the rest (ports, service, database) on its own and shows you what it found.

```bat
:: Windows
jrsctl init --install-dir "C:\Jaspersoft\jasperreports-server-pro-9.0.0"
```

```bash
# Linux
jrsctl init --install-dir /opt/jasperreports-server-pro-9.0.0
```

Then it asks you three things:

1. **Change any of these values?** Press Enter if they look right. Type `y` to go through them one by one: press Enter to keep a value, or type a new one.
2. **Store the passwords encrypted on this machine?** Press Enter (yes), then type the admin password and the database password. Nothing shows on screen as you type. The first time, you also choose a passphrase for the encrypted store. jrsctl asks for it when it needs a password, so keep it safe.
3. **Write config?** Type `y`.

Passwords are never saved in the settings file itself.

> Scheduled or scripted runs can't answer prompts. Set `JRSCTL_PASSPHRASE` for them, or skip the encrypted store and set `JRS_PASSWORD` and `JRS_DB_PASSWORD` in the environment instead (`init` tells you which names to set).

### Step 4: Run a health check

```bash
jrsctl doctor
```

You get a list of checks marked **PASS**, **WARN** or **FAIL**. Every problem comes with a line starting `->` that tells you how to fix it. Fix any **FAIL** items and run `jrsctl doctor` again.

**Run `jrsctl doctor` before every change.** It only reads; it never changes anything.

### Step 5: Do the job

Every command that changes something works the same way:

1. **It shows you the plan:** every step, whether the server will be restarted, and what gets backed up.
2. **It asks** `Run this plan? [y/N]`. Type `y` to go ahead. Anything else stops, and nothing has changed.
3. **It runs the steps**, one line per step, then says what happened and what to do next.

Want to see the plan without being asked to run it? Add `--plan` to any command.

The examples below show the most common jobs.

---

## Common jobs

The examples use Windows paths. On Linux, use paths such as `/backups/samples.zip` instead.

### Back up your reports

Back up the whole repository (the server keeps running):

```bash
jrsctl export --out C:\Backups\repository-2026-09-15.zip
```

Back up just one folder, such as the sample reports:

```bash
jrsctl export --uri /public/Samples --out C:\Backups\samples.zip
```

Take a complete backup with users, roles and settings. The server keeps running; add `--stop-service` if you want it stopped while the backup is taken:

```bash
jrsctl export --full-server --out C:\Backups\full-server.zip
```

Each backup writes two files: the `.zip` and a small `.zip.jrsctl.json` beside it. **Keep them together.**

### Copy content to another server

On the second server, after completing Steps 1 to 4 there, copy both files across and run:

```bash
jrsctl import C:\Backups\samples.zip --update
```

`--update` replaces reports that already exist on this server. Leave it out to keep existing ones untouched. jrsctl takes a backup of this server's copy first, and restores it if the import fails.

> If you see `keystore fingerprint mismatch`, the two servers use different encryption keys. Run `jrsctl import --explain` to see how to bring the other server's key along.

To check afterwards that everything arrived, run `jrsctl import verify C:\Backups\samples.zip`. It changes nothing. Add `--content` to also check that every file is identical and that labels and descriptions match. That downloads each file once, so `--uri-prefix /public/Finance` keeps it to one folder.

### Install a hotfix

Hotfixes from Jaspersoft support come as a `.zip` package (`hotfix_JRSPro10.0.0_cumulative_20260730_0457.zip`). Install it as downloaded. jrsctl prints the package's SHA-256 and asks you to confirm it matches the checksum on the support portal, shows what it will replace, add and delete, backs up every file it touches, and stops and restarts the server if the hotfix needs it:

```bash
jrsctl hotfix apply C:\Downloads\hotfix_JRSPro10.0.0_cumulative_20260730_0457.zip
```

Unattended, pass `--allow-unsigned` after checking the checksum yourself. The readme's manual steps, such as SQL for particular databases, are printed as warnings; jrsctl runs none of them.

A hotfix bundle built with jrsctl (`JRS-9.0.0-HF-0002.zip`) installs the same way; `jrsctl hotfix verify <file>` checks either kind without changing anything.

See what is installed:

```bash
jrsctl hotfix list
```

### Take a hotfix out

```bash
jrsctl hotfix rollback JRS-9.0.0-HF-0002
```

The original files come back exactly as they were before the hotfix.

### Upgrade to a new version

Upgrades are the biggest change jrsctl makes. Please read this first:

- **What happens to the database.** In the default `newdb` mode jrsctl exports the whole repository first, the new version rebuilds the database from that export, and `jrsctl upgrade rollback <runId> --to-point B --restore-database` rebuilds the old database from the same export if you need to go back. In `samedb` mode the schema is changed in place and no export undoes that, so back up the database yourself first; the command asks you to confirm with `--db-backup-confirmed`.
- Download and unpack the new JasperReports Server version on the server first.
- Upgrades go one supported step at a time. For example, from 7.x you go to 8.x first, then to 10.x. jrsctl tells you if a step isn't supported, and stops before changing anything.

Look at the plan first, then rehearse: `--test` runs the vendor's own checks of the settings, the database connection and the package, and changes nothing.

```bash
jrsctl upgrade --to 10.0.0 --package C:\Downloads\jasperreports-server-pro-10.0.0-bin --plan
jrsctl upgrade --to 10.0.0 --package C:\Downloads\jasperreports-server-pro-10.0.0-bin --test
```

When you're happy with it, run the same command without `--plan`. At the end jrsctl tests the upgraded server. If that test fails, it offers to put the old version back:

```bash
jrsctl upgrade rollback <run id> --to-point B
```

**When the old and new versions need different Java** (8.x runs on 8 or 11, 10.x on 17 or 21), point `vendor.javaHome` at the new version's Java and `vendor.sourceJavaHome` at the old one's, so the export before the upgrade and a later database rollback run the old version's tools on a Java they support:

```bash
jrsctl config set vendor.javaHome C:\Java\jdk-17
jrsctl config set vendor.sourceJavaHome C:\Java\jdk-11
```

Run `jrsctl upgrade --explain` for the full details, including the Java version the new release needs.

**Your own changes to the webapp.** Before the upgrade, find out which files you changed and what the new version did to the same files:

```bash
jrsctl customizations scan --vendor C:\Downloads\8.2\jasperserver-pro.war --target-vendor C:\Downloads\10.0\jasperserver-pro.war --out C:\merge
```

Each of your files is listed with what to do: carry it over as it is, merge it because the new version changed the file too, find where it went because the new version no longer ships it, or keep it apart because the new version now ships a file at the same path. For each file to merge, `--out` writes your copy and both vendor copies side by side, ready for a merge tool. Nothing is changed or registered.

Moving to 10.x also moves to Jakarta EE and Java 17. To see which of your own classes, jars and XML or JSP files will likely need porting, run:

```bash
jrsctl customizations readiness --target 10.0 --vendor <8.2 war> --target-vendor <10.0 war>
```

It lists the files that use `javax.*` names Jakarta EE renamed, old Java EE namespaces, classes the 10.0 webapp no longer has, or a Java above 17. It changes nothing, and a file it does not list is not proven ready.

### Load a repository into a new schema

The vendor's alternative to an in-place upgrade: a new, empty schema on the new version's buildomatic, loaded from an export of the old server, while the old server keeps running. You need the new version unpacked on the machine (no installation needed), its `default_master.properties` naming the new schema (`js.dbName`) with `appServerType=skipAppServerCheck`, and the database server's password stored with jrsctl.

```bash
jrsctl init --tools-only --remote https://jrs.example.com/jasperserver-pro --buildomatic-dir C:\jrs-10.1\buildomatic
jrsctl repository load --schema jrs_101 --from C:\Backups\full.zip --plan
jrsctl repository load --schema jrs_101 --from C:\Backups\full.zip
```

jrsctl checks that the schema does not exist yet and never drops one it did not create. It renders the buildomatic's configuration first and stops if the rendered database connection is not the schema you named. If a later step fails, it drops the schema it created and tells you. Deploying the new server against the schema is your step afterwards. PostgreSQL and MySQL are supported.

### Move stored passwords to the modern format

A 10.1 server installed with `password.strategy=legacy` keeps the old password format until the vendor's migration runs. Back up the database first: the migration cannot be undone, and the command refuses to plan without `--db-backup-confirmed`.

```bash
jrsctl passwords status
jrsctl passwords migrate --db-backup-confirmed --plan
jrsctl passwords migrate --db-backup-confirmed
```

Both run on the server host, where the webapp is deployed, and need JasperReports Server 10.1 or later.

### Keep report jobs as they were across a move

When you move a repository to a new server, you usually stop the old scheduler during the export and switch the jobs on at the new server only after checking it. Record each job's state first, so that afterwards exactly the jobs that were running start again and the ones you had paused stay paused.

```bash
jrsctl jobs record --out source-jobs.json        # on the old server, before anything is paused
jrsctl jobs pause --all                          # on the old server, before the export
jrsctl jobs resume --from source-jobs.json --plan    # on the new server, after checking it
jrsctl jobs resume --from source-jobs.json
```

An archive exported by jrsctl also records every job's state in its sidecar, so `jrsctl jobs resume --from <archive>` works too, as long as you exported before pausing the jobs.

`jobs record` changes nothing and never overwrites a file. The new server may number its jobs differently, so jrsctl matches each job by its id, or by its name, report and owner. A job it cannot match, or whose match is ambiguous, is listed and left alone. Jobs recorded in an error state are listed for you to decide. If a pause or resume fails, it is undone, and only the jobs that run changed are touched.

### Gate a container image in CI

jrsctl does not run inside your image. From the pipeline, it compares the webapp tree taken out of the image with the vendor's copy, then checks a test container over REST:

```bash
jrsctl customizations scan --vendor dist/jasperserver-pro.war --installed extracted/jasperserver-pro
jrsctl init --remote http://jrs-test:8080/jasperserver-pro --yes --home ./jrsctl-home
jrsctl doctor --home ./jrsctl-home --fail-on warn --junit reports/doctor.xml
jrsctl smoke  --home ./jrsctl-home --fail-on warn --junit reports/smoke.xml
```

`--fail-on warn` fails the step on a warning too, not only on a failure. `--junit` writes a file your pipeline's test view can show. The admin password comes from the `JRS_PASSWORD` variable, so keep it in the pipeline's secret store. The [operator guide](docs/operator-guide.md#gating-a-container-image-in-ci) has the details.

---

## If something goes wrong

jrsctl finishes every job by saying what happened and what to do next. The number it ends with tells you the result:

| Result | What it means | What to do |
|:---:|---|---|
| **0** | Done | Nothing |
| **2** | A check failed before anything changed, for example the jrsctl home is not a folder | Read the message, fix it, run the command again |
| **3** | A step failed, and jrsctl put everything back | Read the message, fix the cause, run it again |
| **4** | A step failed, and jrsctl could not put everything back | Follow the "next action" in the message. `jrsctl docs recovery-runbook` walks you through it |
| **5** | You cancelled it, and jrsctl put everything back | Nothing |
| **6** | This server version, this upgrade step, or this kind of installation (JBoss, WildFly, a container) isn't supported | Nothing changed. Check what is supported under [Before you start](#before-you-start) |
| **7** | The hotfix isn't signed by a publisher jrsctl trusts, or the file was altered | Don't install it. Get a genuine copy from Jaspersoft |
| **8** | An earlier job was interrupted (a crash or power cut) | Run the `jrsctl runs recover …` command it prints, to finish or undo that job, or `jrsctl runs abandon <id>` if you already put the server right another way |
| **9** | Another jrsctl job is already running | Wait for it to finish |

Other useful commands:

```bash
jrsctl runs list                    # every job that has run, and how it ended
jrsctl runs list --status failed    # only the ones that failed (also --operation hotfix, --since 7d)
jrsctl runs show <run id>           # the step-by-step detail of one job; the last few characters of the id are enough
```

---

## Getting help

Not sure which command you need? Type `jrsctl` on its own: a menu walks you through the common jobs and shows the command it runs for each.

Everything is built in and works without internet access:

```bash
jrsctl help                       # list all commands
jrsctl hotfix apply --explain     # what a command does, what it changes and how it undoes it
jrsctl docs operator-guide        # the full operator guide, a screen at a time (Space, Enter, q)
jrsctl docs recovery-runbook      # what to do after any failure
```

The same documents are in [`docs/`](docs/): [operator guide](docs/operator-guide.md), [recovery runbook](docs/recovery-runbook.md), [security notes](docs/security.md), [hotfix authoring](docs/hotfix-authoring.md).

---

## Good to know

### Keep passwords encrypted

Instead of setting `JRS_PASSWORD` each time, store the password in jrsctl's encrypted store. The store can only be opened on this machine, with a passphrase you choose:

```bash
jrsctl secrets init
jrsctl secrets set JRS_PASSWORD
jrsctl secrets set JRS_DB_PASSWORD
```

Each command asks for the value without showing it on screen. Then open `config.yaml` (see below) and change the two password lines from `env:` to `enc:`:

```yaml
passwordRef: enc:JRS_PASSWORD      # under server.auth (was env:JRS_PASSWORD)
passwordRef: enc:JRS_DB_PASSWORD   # under database (was env:JRS_DB_PASSWORD)
```

jrsctl asks for the passphrase when it needs to open the store.

### Where jrsctl keeps its files

Settings, history and backups are kept in one folder, the **jrsctl home**:

- Windows: `C:\ProgramData\jrsctl`
- Linux: `/var/lib/jrsctl` (or `~/.jrsctl` when `/var/lib/jrsctl` does not exist and cannot be created; if it exists and your account cannot write it, jrsctl stops and says so: run as root, or use `--home`)

The main files are `config.yaml` (the settings `init` wrote), `snapshots\` (backups taken before each change) and `logs\jrsctl.log`. Passwords never appear in any of them. Back this folder up along with the server.

`jrsctl home show` says where the home is, how much room its volume has and what uses it. If it sits on a small volume, `jrsctl home set <dir>` moves it to a bigger one for everyone who uses this machine's jrsctl (`jrsctl home reset` undoes it); `--home <dir>` or the `JRSCTL_HOME` variable choose a home for one command or one shell. If jrsctl refuses a home because other accounts can write to it (for example `C:\ProgramData\jrsctl` made by an older version), `jrsctl home harden` makes it private to its owner again; on Windows run it elevated.

### Checking your download

Each release file has a `.sha256` checksum beside it:

- Windows: `certutil -hashfile jrsctl-3.0.0-windows-x64.zip SHA256`
- Linux: `sha256sum -c jrsctl-3.0.0-linux-x64.tar.gz.sha256`

Releases are also signed by the jrsctl release key (`jaspersoft-publisher`). See [`docs/security.md`](docs/security.md).

---

## For developers

You do not need to build jrsctl to use it: download the release archive above. Building from source (it needs JDK 21), the project rules and how to contribute are in [`CONTRIBUTING.md`](CONTRIBUTING.md). A clone, a "Download ZIP" source archive and a root account on Linux all build: `bash scripts/mvn.sh verify` on Linux, `scripts\mvn.cmd verify` on Windows. The design is in [`docs/spec.md`](docs/spec.md).

## Licence

Copyright (c) 2026 the jrsctl contributors. jrsctl is free software, licensed under the GNU General Public License, version 3 only (SPDX `GPL-3.0-only`). See [`LICENSE`](LICENSE) and [ADR-0010](docs/decisions/0010-gpl-3-licence.md). The libraries bundled in the download keep their own licences, listed in `LICENSE-THIRD-PARTY.txt` inside every archive.
