package com.jaspersoft.jrsctl.ops.upgrade;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.jaspersoft.jrsctl.core.compat.CompatMatrix;
import com.jaspersoft.jrsctl.core.compat.UnsupportedVersionException;
import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.event.EventSink;
import com.jaspersoft.jrsctl.core.secrets.Secret;
import com.jaspersoft.jrsctl.core.secrets.SecretException;
import com.jaspersoft.jrsctl.core.secrets.SecretRef;
import com.jaspersoft.jrsctl.jrs.api.BrokenDependencies;
import com.jaspersoft.jrsctl.jrs.api.ImportRequest;
import com.jaspersoft.jrsctl.jrs.vendor.Buildomatic;
import com.jaspersoft.jrsctl.jrs.vendor.VendorRun;
import com.jaspersoft.jrsctl.jrs.vendor.VendorTools;
import com.jaspersoft.jrsctl.ops.db.JdbcConnector;
import com.jaspersoft.jrsctl.ops.db.JdbcException;
import com.jaspersoft.jrsctl.ops.db.JdbcSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * ADR-0029: {@code upgrade rollback --restore-database} after a newdb run. {@code js-upgrade-newdb}
 * dropped the repository database and rebuilt it from the point-B export; these two steps run the
 * same procedure backwards with the restored buildomatic: {@code js-ant drop-js-db create-js-db
 * init-js-db-<ce|pro>} (the vendor's own sequence, as {@code js-install} runs it) drops the
 * database and initialises the old schema, then {@code js-import} reloads the point-B export into
 * it. {@code init-js-db-*} alone only runs CREATE statements with {@code onerror=continue}, so it
 * leaves a 10.x schema in place (GA review blocker 8). Invariants: both steps are {@code
 * irreversible()} (a dropped database has no compensation; the export is the only copy of the old
 * data and the import that follows is what puts it back); each runs its vendor command at most once
 * per rollback run through a done marker, so a resume never drops a database it already rebuilt;
 * both refuse to plan unless the vendor script of the upgrade run actually started ({@link
 * SnapshotSet#vendorScriptStarted()}, or the run's {@code upgrade.json} records it as successful,
 * the same rule as the plan), since an untouched database must never be rebuilt; the export is
 * hash-verified before the import;; the database named in the configuration is asked once when
 * jrsctl can, a warning when it cannot.
 */
final class DatabaseRestoreSteps {

  static final String REBUILD_DATABASE = "rebuild-database";
  static final String REIMPORT_FULL_EXPORT = "reimport-full-export";
  static final String INIT_TARGET_PREFIX = "init-js-db-";
  static final String DROP_TARGET = "drop-js-db";
  static final String CREATE_TARGET = "create-js-db";

  private DatabaseRestoreSteps() {}

  static String edition(RestoreSteps.Input in) {
    return in.edition();
  }

  /**
   * Issue #348: the JDK the old buildomatic will run on must be one the version the upgrade started
   * from supports, as the run recorded it. Without a recorded version (or a matrix entry for it)
   * only a configured JDK is required, as before. Planning a rollback refuses on it, before
   * anything is stopped; the steps check again before the drop.
   */
  static Optional<CheckResult> sourceJdkProblem(UpgradeRuntime rt, RestoreSteps.Input in) {
    Optional<Path> source = rt.config().vendor().sourceJavaHome();
    String key = source.isPresent() ? "vendor.sourceJavaHome" : "vendor.javaHome";
    Optional<Path> jdk = rt.config().vendor().sourceToolsJavaHome();
    Optional<String> from = in.fromVersion();
    Set<Integer> allowed = Set.of();
    if (from.isPresent()) {
      try {
        allowed = rt.services().matrix().javaRequiredFor(from.get());
      } catch (UnsupportedVersionException e) {
        // a version the matrix no longer knows: judged on presence only
      }
    }
    if (allowed.isEmpty()) {
      return jdk.isPresent()
          ? Optional.empty()
          : Optional.of(
              CheckResult.fail(
                  "neither vendor.sourceJavaHome nor vendor.javaHome is set",
                  "set vendor.sourceJavaHome to the JDK the old version needs"));
    }
    return VendorJdkCheck.judge(
        VendorJdkCheck.probe(rt, jdk),
        key,
        allowed,
        "the old " + from.get() + "'s buildomatic, which rebuilds and re-imports the database,",
        "set vendor.sourceJavaHome to a "
            + CompatMatrix.describeJava(allowed)
            + " JDK (jrsctl config set vendor.sourceJavaHome <dir>) and run the rollback again");
  }

  abstract static class DatabaseStep implements Step {
    final UpgradeRuntime rt;
    final RestoreSteps.Input in;

    DatabaseStep(UpgradeRuntime rt, RestoreSteps.Input in) {
      this.rt = Objects.requireNonNull(rt, "rt");
      this.in = Objects.requireNonNull(in, "in");
    }

    /** The adopted export's record, when the upgrade adopted one; empty when unreadable too. */
    Optional<SnapshotSet.ExternalExport> adopted() {
      try {
        return in.set().externalExport();
      } catch (IOException e) {
        return Optional.empty();
      }
    }

    /**
     * A failure after the database was touched: not compensated, so the stopped server is not
     * started over it (GA review #80); the point-B export is the backup the operator needs.
     */
    StepResult fatal(String cause, String nextAction) {
      return Failures.fatal(cause, nextAction, List.of(), List.of(in.set().resolveFullExport()));
    }

    @Override
    public String phase() {
      return Phases.ROLLBACK;
    }

    // Dropping a database, or importing into one just initialised, has nothing to put back: the
    // point-B export is the only copy of the old repository and the import that follows the drop
    // is its restore (ADR-0029).
    @Override
    public boolean irreversible() {
      return true;
    }

    Path marker(Context ctx) {
      return ctx.home().runDir(ctx.runId()).resolve(id() + ".done");
    }

    Optional<Buildomatic> buildomatic() {
      return rt.locator().at(in.installedBuildomatic());
    }

    /** What both steps need before either vendor command may run. */
    CheckResult common(Context ctx) {
      Optional<String> script;
      try {
        // the plan's rule (ADR-0029): a run recorded as successful counts as started
        script =
            in.set()
                .vendorScriptStarted()
                .or(() -> DefaultUpgradeOperations.recordedScript(in.set()));
      } catch (IOException e) {
        return CheckResult.fail(
            "cannot read " + in.set().vendorStarted() + ": " + e.getMessage(),
            "check the snapshot set of run " + in.upgradeRunId());
      }
      if (script.isEmpty()) {
        return CheckResult.fail(
            "the vendor script never started in run "
                + in.upgradeRunId()
                + ", so the repository database is still the old one",
            "run the rollback without --restore-database");
      }
      if (!script.get().endsWith(UpgradeOperations.Mode.NEWDB.vendorSuffix())) {
        return CheckResult.fail(
            script.get() + " migrated the schema in place; an export cannot undo that",
            "restore the database from your own backup and run the rollback without"
                + " --restore-database");
      }
      // ADR-0065 (issues #338, #348): the old version's tools run on the source JDK when one is
      // set; a JDK that version cannot run is refused here, before the database is dropped
      Optional<CheckResult> jdk = sourceJdkProblem(rt, in);
      if (jdk.isPresent()) {
        return jdk.get();
      }
      Optional<Buildomatic> b = buildomatic();
      if (b.isEmpty()) {
        return CheckResult.fail(
            "no buildomatic at " + in.installedBuildomatic(),
            "restore-buildomatic puts the old one back; check the archive of run "
                + in.upgradeRunId());
      }
      List<String> missing = b.get().missingScripts();
      if (!missing.isEmpty()) {
        return CheckResult.fail(
            in.installedBuildomatic() + " lacks " + String.join(", ", missing),
            "the restored buildomatic must ship js-ant and js-import");
      }
      Path export = in.set().resolveFullExport();
      if (!Files.isRegularFile(export)) {
        return CheckResult.fail(
            "the point-B export " + export + " is missing",
            "without it the old repository cannot be rebuilt; restore the database from your own"
                + " backup");
      }
      try {
        Optional<SnapshotSet.ExternalExport> external = in.set().externalExport();
        // GA review #79: the key password must resolve before the database is dropped
        Optional<SecretRef> keyPassword = external.flatMap(SnapshotSet.ExternalExport::keyPassword);
        if (keyPassword.isPresent()) {
          try (Secret ignored = rt.services().secrets().resolve(keyPassword.get())) {
            // resolvable; the value is read again by reimport-full-export
          } catch (SecretException e) {
            return CheckResult.fail(
                "cannot resolve the key password "
                    + keyPassword.get().render()
                    + " the export was adopted with: "
                    + e.getMessage(),
                "fix " + keyPassword.get().render() + " before the database is rebuilt");
          }
        }
        if (external.isPresent()) {
          if (!rt.files().sha256(external.get().path()).equals(external.get().sha256())) {
            return CheckResult.fail(
                external.get().path() + " has changed since the upgrade adopted it",
                "do not rebuild the database from a changed export; restore it from your own"
                    + " backup");
          }
        } else {
          PointB.verifyArchive(export, rt.files().sha256(export));
        }
      } catch (IOException e) {
        return CheckResult.fail(
            "export verification failed: " + e.getMessage(),
            "do not rebuild the database from a changed export; restore it from your own backup");
      }
      return database();
    }

    /** The database named in the configuration must answer, when jrsctl can ask it at all. */
    private CheckResult database() {
      Optional<JdbcSettings> settings = JdbcSettings.from(rt.config(), rt.services().platform());
      if (settings.isEmpty()) {
        return CheckResult.pass();
      }
      try (JdbcConnector.Session session =
          settings.get().open(rt.jdbc(), rt.services().secrets())) {
        Objects.requireNonNull(session.product());
        return CheckResult.pass();
      } catch (JdbcException | SecretException e) {
        // the vendor scripts bring their own driver and refuse on their own when the database
        // does not answer; jrsctl's inability to ask (no driver directory, an unresolved secret,
        // a refused connection) is worth a line, not a stop, since nothing has been dropped yet
        return CheckResult.warn(
            "cannot confirm that the repository database answers ("
                + e.getMessage()
                + "); the vendor scripts will refuse if it does not");
      }
    }

    StepResult done(Context ctx, EventSink out, String message) {
      try {
        Files.createDirectories(marker(ctx).getParent());
        Files.writeString(marker(ctx), "done", UTF_8);
      } catch (IOException e) {
        // the marker is what keeps a resume from running this step again (for rebuild-database,
        // dropping the database after the re-import), so a marker that cannot be written fails
        return Failures.recoverable(
            "cannot write " + marker(ctx) + ": " + Failures.describe(e),
            "free space in the run directory and resume; without this marker a resume would run "
                + id()
                + " again");
      }
      Logs.info(rt, ctx, out, this, message);
      return StepResult.ok();
    }

    @Override
    public StepResult compensate(Context ctx, EventSink out) {
      Logs.info(rt, ctx, out, this, "irreversible; nothing to put back");
      return StepResult.ok();
    }
  }

  /**
   * {@code js-ant drop-js-db}, {@code create-js-db}, {@code init-js-db-<edition>}: drop the
   * database, create it again and initialise the old schema. {@code drop-js-db} tolerates errors,
   * so a drop that did not happen shows at {@code create-js-db}, which aborts on "already exists".
   */
  static final class RebuildDatabase extends DatabaseStep {
    RebuildDatabase(UpgradeRuntime rt, RestoreSteps.Input in) {
      super(rt, in);
    }

    String target() {
      return INIT_TARGET_PREFIX + edition(in);
    }

    @Override
    public String id() {
      return REBUILD_DATABASE;
    }

    @Override
    public String title() {
      return "rebuild the old repository database (js-ant "
          + DROP_TARGET
          + ", "
          + CREATE_TARGET
          + ", "
          + target()
          + ")";
    }

    @Override
    public String detail() {
      return "drops the database js-upgrade-newdb created, creates it again and initialises the old"
          + " schema from "
          + in.installedBuildomatic()
          + "; the point-B export is re-imported next";
    }

    @Override
    public CheckResult precheck(Context ctx) {
      return common(ctx);
    }

    @Override
    public StepResult execute(Context ctx, EventSink out) {
      if (Files.isRegularFile(marker(ctx))) {
        Logs.info(rt, ctx, out, this, "database already rebuilt in this run; skipping");
        return StepResult.ok();
      }
      Buildomatic b = buildomatic().orElseThrow();
      boolean first = true;
      for (String step : List.of(DROP_TARGET, CREATE_TARGET, target())) {
        VendorRun run =
            rt.tools()
                .ant(
                    b,
                    step,
                    List.of(),
                    rt.config().vendor().sourceToolsJavaHome(),
                    out,
                    Logs.scope(ctx, this));
        Optional<StepResult> failure = judge(run, step, first);
        if (failure.isPresent()) {
          return failure.get();
        }
        first = false;
      }
      return done(
          ctx,
          out,
          "old repository database dropped, created and initialised with js-ant "
              + String.join(" ", DROP_TARGET, CREATE_TARGET, target()));
    }

    /**
     * GA review #80: once a js-ant target has run, the database may be dropped or half built, and a
     * compensation would restart the server over it; such a failure is fatal and the operator
     * finishes the rollback. Only a first command that never started leaves the database as it was.
     */
    private Optional<StepResult> judge(VendorRun run, String step, boolean first) {
      return switch (run) {
        case VendorRun.Completed c ->
            c.ok() && c.reported() == VendorRun.Reported.SUCCEEDED
                ? Optional.empty()
                : Optional.of(
                    fatal(
                        "js-ant " + step + " " + c.summary() + ": " + String.join(" | ", c.tail()),
                        "read the buildomatic log under "
                            + in.installedBuildomatic()
                            + "; the database may be dropped or half initialised, so restore it"
                            + " from your own backup or re-run the rollback once the cause is"
                            + " fixed; the server stays stopped"));
        case VendorRun.TimedOut t ->
            Optional.of(
                fatal(
                    "js-ant "
                        + step
                        + " did not finish within "
                        + t.timeout().toMinutes()
                        + " minutes",
                    "check for a hung buildomatic process before re-running the rollback; the"
                        + " server stays stopped"));
        case VendorRun.NotStarted n ->
            Optional.of(
                first
                    ? Failures.recoverable(n.reason(), n.remediation())
                    : fatal(
                        n.reason() + " after js-ant " + DROP_TARGET + " ran",
                        n.remediation() + "; the database is dropped, so re-run the rollback"));
      };
    }
  }

  /** {@code js-import} of the point-B export into the schema the previous step initialised. */
  static final class ReimportFullExport extends DatabaseStep {
    ReimportFullExport(UpgradeRuntime rt, RestoreSteps.Input in) {
      super(rt, in);
    }

    @Override
    public String id() {
      return REIMPORT_FULL_EXPORT;
    }

    @Override
    public String title() {
      return "re-import the point-B export into the rebuilt database (js-import)";
    }

    @Override
    public String detail() {
      return "js-import --input-zip "
          + in.set().resolveFullExport()
          + " --update --include-access-events --include-audit-events"
          + " --include-monitoring-events --include-server-settings, through "
          + in.installedBuildomatic();
    }

    ImportRequest request() {
      return new ImportRequest(
          in.set().resolveFullExport(),
          true,
          false,
          true,
          true,
          true,
          true,
          false,
          Optional.empty(),
          Optional.empty(),
          BrokenDependencies.FAIL,
          adopted().flatMap(SnapshotSet.ExternalExport::keyAlias),
          Optional.empty(),
          false);
    }

    @Override
    public CheckResult precheck(Context ctx) {
      return common(ctx);
    }

    @Override
    public StepResult execute(Context ctx, EventSink out) {
      if (Files.isRegularFile(marker(ctx))) {
        Logs.info(rt, ctx, out, this, "export already re-imported in this run; skipping");
        return StepResult.ok();
      }
      Buildomatic b = buildomatic().orElseThrow();
      // GA review #79: an adopted export encrypted with its own key is imported with the alias and
      // key password the upgrade adopted it with; the password is resolved here, never stored
      Optional<SecretRef> keyPassword = adopted().flatMap(SnapshotSet.ExternalExport::keyPassword);
      Optional<Secret> keypass = Optional.empty();
      VendorRun run;
      try {
        if (keyPassword.isPresent()) {
          keypass = Optional.of(rt.services().secrets().resolve(keyPassword.get()));
        }
        run =
            rt.tools()
                .importArchive(
                    b,
                    request(),
                    Optional.empty(),
                    keypass,
                    rt.config().vendor().sourceToolsJavaHome(),
                    out,
                    Logs.scope(ctx, this));
      } catch (SecretException e) {
        return fatal(
            "cannot resolve the key password "
                + keyPassword.orElseThrow().render()
                + ": "
                + e.getMessage()
                + "; the database was rebuilt empty",
            "fix " + keyPassword.orElseThrow().render() + ", then re-run the rollback");
      } finally {
        keypass.ifPresent(Secret::close);
      }
      return switch (run) {
          // GA review #80: the database was rebuilt empty by the previous step, so any failure here
          // leaves the server stopped instead of restarting it over a database without content
        case VendorRun.Completed c ->
            c.processed() && c.reported() == VendorRun.Reported.SUCCEEDED
                ? done(ctx, out, "point-B export re-imported into the rebuilt database")
                : fatal(
                    "js-import "
                        + c.summary()
                        + ", so the export may not have been re-imported: "
                        + String.join(" | ", c.tail()),
                    VendorTools.outputHint("js-import")
                        + "; the database holds whatever the import got to,"
                        + " and re-running the rollback repeats the import with --update");
        case VendorRun.TimedOut t ->
            fatal(
                "js-import did not finish within " + t.timeout().toMinutes() + " minutes",
                "check for a hung buildomatic process before re-running the rollback");
        case VendorRun.NotStarted n ->
            fatal(
                n.reason() + "; the database was rebuilt empty",
                n.remediation() + ", then re-run the rollback");
      };
    }
  }
}
