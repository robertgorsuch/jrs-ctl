package com.jaspersoft.jrsctl.ops.upgrade;

import static org.assertj.core.api.Assertions.assertThat;

import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.engine.RetryPolicy;
import com.jaspersoft.jrsctl.core.engine.RunOptions;
import com.jaspersoft.jrsctl.core.engine.RunOutcome;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.engine.StepFailure;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.event.EventSink;
import com.jaspersoft.jrsctl.core.platform.Platform;
import com.jaspersoft.jrsctl.core.platform.ServiceController;
import com.jaspersoft.jrsctl.core.platform.Trees;
import com.jaspersoft.jrsctl.core.secrets.SecretRef;
import com.jaspersoft.jrsctl.core.state.HotfixInstalled;
import com.jaspersoft.jrsctl.core.state.HotfixState;
import com.jaspersoft.jrsctl.jrs.api.KeystoreInfo;
import com.jaspersoft.jrsctl.ops.FakeJrsAdapter;
import com.jaspersoft.jrsctl.ops.Idempotency;
import com.jaspersoft.jrsctl.ops.customizations.DefaultCustomizationOperations;
import com.jaspersoft.jrsctl.ops.hotfix.HotfixPaths;
import com.jaspersoft.jrsctl.ops.upgrade.UpgradeOperations.Mode;
import com.jaspersoft.jrsctl.ops.upgrade.UpgradeOperations.RollbackOptions;
import com.jaspersoft.jrsctl.ops.upgrade.UpgradeOperations.RollbackPoint;
import com.jaspersoft.jrsctl.ops.upgrade.UpgradeOperations.UpgradeOptions;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Phase 8 idempotency of every upgrade and upgrade-rollback step (spec §6.1, §10): re-executing a
 * step after a complete first execution, and re-running a compensation, leave the install tree, the
 * target package, the backups, the run directory, the keystore, the store rows and the service as
 * one execution did. {@code default_master.properties} copies are compared without their date
 * comment (the vendor format writes one); audit rows are an append-only log and not part of the
 * compared state.
 */
class UpgradeStepIdempotencyTest {

  private static final String ORIGINAL = "a=1\nb=2\n";
  private static final String CUSTOMIZED = "a=1\nb=two\n";

  @TempDir Path tmp;

  // ---------------------------------------------------------------- helpers

  private static Optional<String> normalised(Path file) throws IOException {
    String name = file.getFileName().toString();
    return name.startsWith("default_master.properties")
        ? Idempotency.withoutComments(file)
        : Optional.empty();
  }

  private static Map<String, String> state(UpgradeFixture f, String runId) throws IOException {
    Map<String, String> m = new TreeMap<>();
    m.putAll(Idempotency.tree("install", f.installDir, UpgradeStepIdempotencyTest::normalised));
    m.putAll(Idempotency.tree("package", f.packageDir, UpgradeStepIdempotencyTest::normalised));
    m.putAll(Idempotency.tree("snapshots", f.fake.home.snapshots()));
    m.putAll(Idempotency.tree("runs", f.fake.home.runs(), UpgradeStepIdempotencyTest::normalised));
    m.putAll(Idempotency.tree("keystore", f.keystoreDir));
    m.put("service", f.fake.platform.serviceState.name());
    m.put("hotfixes", f.store().hotfixes().toString());
    m.put("customizations", f.store().customizations().toString());
    m.put("snapshot-rows", f.store().snapshots(runId).toString());
    return m;
  }

  private static UpgradeOptions newdb(UpgradeFixture f) {
    return UpgradeOptions.newdb(UpgradeFixture.NEW_VERSION, f.packageDir);
  }

  /** The backup phase restarts the server only in samedb mode (review §1.6). */
  private static UpgradeOptions samedb(UpgradeFixture f) {
    return new UpgradeOptions(UpgradeFixture.NEW_VERSION, f.packageDir, Mode.SAMEDB, true, false);
  }

  private static Context start(UpgradeFixture f, Plan plan, String runId) {
    f.store().recordRunStart(runId, plan.summary().operation(), Optional.empty(), Instant.EPOCH);
    return f.ctx(runId);
  }

  private static void assertReexecutionConverges(
      UpgradeFixture f, Plan plan, String runId, String stepId) throws IOException {
    Context ctx = start(f, plan, runId);
    Idempotency.runUpTo(plan, ctx, stepId, f.events::add);
    Map<String, String> once = state(f, runId);
    Idempotency.executeOk(Idempotency.step(plan, stepId), ctx, f.events::add);
    assertThat(state(f, runId)).as(String.join("\n", f.logs())).isEqualTo(once);
  }

  private static void assertCompensationConverges(
      UpgradeFixture f, Plan plan, String runId, String stepId) throws IOException {
    Context ctx = start(f, plan, runId);
    Idempotency.runAll(plan, ctx, f.events::add);
    Step step = Idempotency.step(plan, stepId);
    Idempotency.compensateOk(step, ctx, f.events::add);
    Map<String, String> once = state(f, runId);
    Idempotency.compensateOk(step, ctx, f.events::add);
    assertThat(state(f, runId)).as(String.join("\n", f.logs())).isEqualTo(once);
  }

  /**
   * A configuration file outside the webapp and buildomatic trees, so only restore-config owns it.
   */
  private static Path contextXml(UpgradeFixture f) {
    return f.tomcatDir
        .resolve("conf")
        .resolve("Catalina")
        .resolve("localhost")
        .resolve("jasperserver-pro.xml");
  }

  private static final String CHANGED_XML =
      "<Context docBase=\"jasperserver-pro\" changed=\"yes\"/>";

  private static HotfixInstalled installed(String id, String runId) {
    return new HotfixInstalled(
        id, "1", "old fix " + id, runId, Optional.empty(), HotfixState.INSTALLED, Instant.EPOCH);
  }

  private static UpgradeInput input(UpgradeFixture f) throws IOException {
    return new UpgradeInput(
        newdb(f),
        HotfixPaths.from(f.services.config(), f.services.platform()),
        "jasperserver-pro",
        TargetPackage.inspect(f.packageDir, f.runtime().locator()),
        Optional.of(FakeJrsAdapter.identity("8.2.0")),
        Map.of(),
        f.installDir.resolve("buildomatic"));
  }

  /** A successful upgrade run, followed by changes the operator would see after it. */
  private static Plan rollbackPlan(UpgradeFixture f) throws Exception {
    Plan up = f.ops().planUpgrade(newdb(f));
    assertThat(f.run(up, "r-up", RunOptions.DEFAULT))
        .as(String.join("\n", f.logs()))
        .isInstanceOf(RunOutcome.Succeeded.class);
    UpgradeFixture.write(contextXml(f), CHANGED_XML);
    UpgradeFixture.write(f.keystoreDir.resolve(".jrsks"), "keystore-changed-by-the-upgrade");
    f.fake.platform.controller.events.clear();
    return f.ops().planRollback("r-up", RollbackPoint.C);
  }

  private static Path registerCustomization(UpgradeFixture f, String name) throws Exception {
    Path file = f.webappDir.resolve("WEB-INF").resolve("classes").resolve(name);
    Path pristine = f.root.resolve("pristine-" + name);
    UpgradeFixture.write(pristine, ORIGINAL);
    UpgradeFixture.write(file, CUSTOMIZED);
    new DefaultCustomizationOperations(f.services, f.snapshots())
        .register(file, Optional.of(pristine));
    UpgradeFixture.write(file, ORIGINAL);
    return file;
  }

  // ---------------------------------------------------------------- upgrade plan

  /** Each read-only step is re-executed at its own position in the plan, as a resume would. */
  @Test
  void should_not_mutate_when_read_only_upgrade_steps_execute_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(samedb(f));
      Context ctx = start(f, plan, "r-ro");
      List<String> readOnly =
          List.of(
              "doctor",
              "verify-target-package",
              "verify-vendor-preconditions",
              "verify-customization-drift",
              "full-export-wait-for-server",
              "wait-for-server",
              "check-analytics-jndi",
              "smoke");
      List<String> seen = new ArrayList<>();
      for (Step step : plan.steps()) {
        Idempotency.executeOk(step, ctx, f.events::add);
        if (readOnly.contains(step.id())) {
          assertThat(step.mutating()).as(step.id()).isFalse();
          Map<String, String> before = state(f, "r-ro");
          Idempotency.executeOk(step, ctx, f.events::add);
          Idempotency.compensateOk(step, ctx, f.events::add);
          assertThat(state(f, "r-ro")).as(step.id()).isEqualTo(before);
          seen.add(step.id());
        }
      }
      assertThat(seen).containsExactlyInAnyOrderElementsOf(readOnly);
      Step confirm = new PreflightSteps.ConfirmDbBackup(f.runtime(), input(f));
      assertThat(confirm.mutating()).isFalse();
      Map<String, String> before = state(f, "r-ro");
      Idempotency.executeOk(confirm, ctx, f.events::add);
      Idempotency.executeOk(confirm, ctx, f.events::add);
      assertThat(state(f, "r-ro")).isEqualTo(before);
    }
  }

  @Test
  void should_reuse_the_export_when_full_export_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(f, f.ops().planUpgrade(newdb(f)), "r-fe", "full-export");
      assertThat(f.logs()).anyMatch(m -> m.contains("reusing it"));
    }
  }

  /** ADR-0028: the record names the operator's export; rewriting it is the same as writing it. */
  @Test
  void should_rewrite_the_record_when_adopt_full_export_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path export = f.fakeExport("earlier.zip");
      Plan plan = f.ops().planUpgrade(newdb(f).withExistingExport(export));

      assertReexecutionConverges(f, plan, "r-ae", "adopt-full-export");

      SnapshotSet set = SnapshotSet.of(f.fake.home, "r-ae", f.os);
      assertThat(set.externalExport()).isPresent();
      assertThat(set.externalExport().orElseThrow().path()).isEqualTo(export);
      assertThat(set.resolveFullExport()).isEqualTo(export);
      assertThat(set.fullExport()).doesNotExist();
    }
  }

  @Test
  void should_converge_when_adopt_full_export_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path export = f.fakeExport("earlier.zip");
      Plan plan = f.ops().planUpgrade(newdb(f).withExistingExport(export));

      assertCompensationConverges(f, plan, "r-ac", "adopt-full-export");

      // the whole plan ran, so the vendor script was launched and the record stays (GA review #71)
      assertThat(SnapshotSet.of(f.fake.home, "r-ac", f.os).externalExport()).isPresent();
      assertThat(export).exists();
    }
  }

  /** GA review #71: once the vendor script ran, the restore needs the record to find the export. */
  @Test
  void should_keep_the_adopted_export_record_when_the_vendor_upgrade_was_launched()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path export = f.fakeExport("earlier.zip");
      Plan plan = f.ops().planUpgrade(newdb(f).withExistingExport(export));
      Context ctx = start(f, plan, "r-ak");
      Idempotency.runUpTo(plan, ctx, "adopt-full-export", f.events::add);
      SnapshotSet set = SnapshotSet.of(f.fake.home, "r-ak", f.os);
      Step step = Idempotency.step(plan, "adopt-full-export");
      Idempotency.compensateOk(step, ctx, f.events::add);
      assertThat(set.externalExport()).isEmpty();

      Idempotency.executeOk(step, ctx, f.events::add);
      Files.writeString(set.vendorStarted(), "js-upgrade-newdb\n", StandardCharsets.UTF_8);

      StepResult result =
          Idempotency.step(plan, "adopt-full-export").compensate(ctx, f.events::add);

      assertThat(result).isInstanceOf(StepResult.Ok.class);
      assertThat(set.externalExport()).isPresent();
      assertThat(set.resolveFullExport()).isEqualTo(export);
    }
  }

  private static int count(String text, String token) {
    int n = 0;
    for (int i = text.indexOf(token); i >= 0; i = text.indexOf(token, i + token.length())) {
      n++;
    }
    return n;
  }

  private static Plan databaseRollback(UpgradeFixture f, String upgradeRunId) throws Exception {
    assertThat(f.run(f.ops().planUpgrade(newdb(f)), upgradeRunId, RunOptions.DEFAULT))
        .isInstanceOf(RunOutcome.Succeeded.class);
    return f.ops().planRollback(upgradeRunId, new RollbackOptions(RollbackPoint.B, true));
  }

  /** The rehearsal's validation is read-only: running it twice leaves everything as it was. */
  @Test
  void should_not_mutate_when_run_vendor_test_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planTest(newdb(f));
      Context ctx = start(f, plan, "r-vt");
      Idempotency.runUpTo(plan, ctx, "run-vendor-test", f.events::add);
      Step step = Idempotency.step(plan, "run-vendor-test");
      assertThat(step.mutating()).isFalse();
      Map<String, String> before = state(f, "r-vt");

      Idempotency.executeOk(step, ctx, f.events::add);
      Idempotency.compensateOk(step, ctx, f.events::add);

      assertThat(state(f, "r-vt")).isEqualTo(before);
    }
  }

  @Test
  void should_converge_when_unstage_target_package_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planTest(newdb(f));

      assertReexecutionConverges(f, plan, "r-ut", "unstage-target-package");

      assertThat(f.packageDir.resolve("buildomatic").resolve("default_master.properties"))
          .doesNotExist();
    }
  }

  /**
   * GHSA-vg6x group 169: the vendor validation renders the staged file, database password included,
   * into build_conf/default; a rehearsal that found no such folder removes it again.
   */
  @Test
  void should_remove_the_rendered_config_when_a_rehearsal_unstages_the_package() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planTest(newdb(f));
      Path conf = f.packageDir.resolve("buildomatic").resolve("build_conf");
      Trees.deleteRecursively(conf);
      Context ctx = start(f, plan, "r-rc");
      Idempotency.runUpTo(plan, ctx, "run-vendor-test", f.events::add);
      // what the vendor's gen-config would have written during the validation
      Files.createDirectories(conf.resolve("default"));
      Files.writeString(
          conf.resolve("default").resolve("js.jdbc.properties"),
          "password=s3cret",
          StandardCharsets.UTF_8);

      Step unstage = Idempotency.step(plan, "unstage-target-package");
      Idempotency.executeOk(unstage, ctx, f.events::add);
      Idempotency.executeOk(unstage, ctx, f.events::add);

      assertThat(conf).doesNotExist();
    }
  }

  /**
   * The same folder present before the rehearsal is the operator's: kept, and named in a warning.
   */
  @Test
  void should_keep_and_name_an_existing_rendered_config_when_a_rehearsal_unstages()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planTest(newdb(f));
      Path rendered = f.packageDir.resolve("buildomatic").resolve("build_conf").resolve("default");
      Files.createDirectories(rendered);
      Context ctx = start(f, plan, "r-rk");
      Idempotency.runUpTo(plan, ctx, "unstage-target-package", f.events::add);

      assertThat(rendered).isDirectory();
      assertThat(f.logs())
          .anyMatch(l -> l.contains(rendered.toString()) && l.contains("clean-config"));
    }
  }

  @Test
  void should_converge_when_unstage_target_package_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertCompensationConverges(f, f.ops().planTest(newdb(f)), "r-utc", "unstage-target-package");
    }
  }

  /**
   * Issue #108: the dry run and the migration each run once; a resume after the marker runs neither
   * again, and a second js-ant migrate-passwords would only skip users already migrated.
   */
  @Test
  void should_migrate_once_when_migrate_passwords_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      f.fake.adapter.identity = com.jaspersoft.jrsctl.ops.FakeJrsAdapter.identity("10.0.0");
      // a 10.0 server's own tools run on Java 17, so its source JDK is 17 (ADR-0065)
      f.sourceJavaVersion("openjdk version \"17.0.2\" 2022-01-18");
      // the fake vendor run deploys webapp-new; the target must be what --to says
      Files.writeString(f.packageDir.resolve("webapp-new").resolve("version.txt"), "10.1.0");
      // a 10.1 commercial target wants the licence in the user home, and the migration utility
      // its settings file in the target webapp (issue #108)
      Files.writeString(f.userHome.resolve("jaspersoft.jrs.license"), "lic");
      Files.writeString(
          f.packageDir
              .resolve("jasperserver-pro")
              .resolve("WEB-INF")
              .resolve("js.password-storage-config.properties"),
          "password.strategy=modern\n");
      Plan plan =
          f.ops()
              .planUpgrade(
                  new UpgradeOptions("10.1.0", f.packageDir, Mode.SAMEDB, true, false)
                      .withMigratePasswords(true));

      assertReexecutionConverges(f, plan, "r-pw", "migrate-passwords");

      assertThat(count(f.vendorLogText(), "migrate-passwords-dry-run")).isEqualTo(1);
      assertThat(count(f.vendorLogText(), "migrate-passwords")).isEqualTo(2);
      assertThat(f.vendorLogText().indexOf("migrate-passwords-dry-run"))
          .isLessThan(f.vendorLogText().lastIndexOf("migrate-passwords"));
    }
  }

  /**
   * Review finding 8: ADR-0029 counts a run whose {@code upgrade.json} names the mode as started,
   * and the plan accepts {@code --restore-database} for it even without {@code
   * vendor-upgrade.started} (a run recorded by a jrsctl from before the marker). The step must
   * apply the same rule, or the refusal comes after the stop and the file restores instead of
   * before.
   */
  @Test
  void should_pass_rebuild_database_precheck_when_the_plan_accepted_a_run_recorded_as_newdb()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertThat(f.run(f.ops().planUpgrade(newdb(f)), "r-up-legacy", RunOptions.DEFAULT))
          .isInstanceOf(RunOutcome.Succeeded.class);
      Files.delete(SnapshotSet.of(f.fake.home, "r-up-legacy", f.os).vendorStarted());

      Plan rollback =
          f.ops().planRollback("r-up-legacy", new RollbackOptions(RollbackPoint.B, true));
      Context ctx = start(f, rollback, "r-rb-legacy");

      assertThat(Idempotency.step(rollback, "rebuild-database").precheck(ctx))
          .isNotInstanceOf(CheckResult.Fail.class);
    }
  }

  /** ADR-0029: a resume never drops a database it already rebuilt. */
  @Test
  void should_run_init_once_when_rebuild_database_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan rollback = databaseRollback(f, "r-up-rd");

      assertReexecutionConverges(f, rollback, "r-rb-rd", "rebuild-database");

      assertThat(count(f.vendorLogText(), "init-js-db-pro")).isEqualTo(1);
    }
  }

  @Test
  void should_converge_when_rebuild_database_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan rollback = databaseRollback(f, "r-up-rdc");

      assertCompensationConverges(f, rollback, "r-rb-rdc", "rebuild-database");

      assertThat(count(f.vendorLogText(), "init-js-db-pro")).isEqualTo(1);
    }
  }

  /**
   * Review finding 7 (2026-10-29): the done marker is what keeps a resume from dropping the
   * database again after the re-import, so a marker that cannot be written fails the step instead
   * of reporting ok with a warning.
   */
  @Test
  void should_fail_rebuild_database_when_the_done_marker_cannot_be_written() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan rollback = databaseRollback(f, "r-up-rdm");
      Context ctx = start(f, rollback, "r-rb-rdm");
      for (Step s : rollback.steps()) {
        if (s.id().equals("rebuild-database")) {
          break;
        }
        Idempotency.executeOk(s, ctx, f.events::add);
      }
      // a non-empty directory where the marker file goes: the write fails on every OS
      Path marker = f.fake.home.runDir("r-rb-rdm").resolve("rebuild-database.done");
      Files.createDirectories(marker);
      Files.writeString(marker.resolve("in-the-way"), "x");
      Step step = Idempotency.step(rollback, "rebuild-database");

      StepResult result = step.execute(ctx, f.events::add);

      assertThat(count(f.vendorLogText(), "init-js-db-pro")).isEqualTo(1);
      assertThat(result).as(String.join("\n", f.logs())).isInstanceOf(StepResult.Failed.class);
    }
  }

  /**
   * GA review #80: once js-ant ran the database may be dropped or half built; a compensation would
   * restart the server over it, so the failure is fatal for both database steps.
   */
  @Test
  void should_fail_fatally_when_the_database_rebuild_or_reimport_fails() throws Exception {
    for (String stepId : List.of("rebuild-database", "reimport-full-export")) {
      try (UpgradeFixture f = UpgradeFixture.create(tmp.resolve(stepId))) {
        Plan rollback = databaseRollback(f, "r-up-80");
        Context ctx = start(f, rollback, "r-rb-80");
        for (Step s : rollback.steps()) {
          if (s.id().equals(stepId)) {
            break;
          }
          Idempotency.executeOk(s, ctx, f.events::add);
        }
        String script = stepId.equals("rebuild-database") ? "js-ant" : "js-import";
        Path buildomatic = f.installDir.resolve("buildomatic");
        // overwritten in place, so the shell script keeps its executable bit
        Files.writeString(
            buildomatic.resolve(script + ".bat"),
            "@echo off\r\necho BUILD FAILED\r\nexit /b 1\r\n");
        Files.writeString(
            buildomatic.resolve(script + ".sh"), "#!/bin/sh\necho BUILD FAILED\nexit 1\n");

        StepResult result = Idempotency.step(rollback, stepId).execute(ctx, f.events::add);

        assertThat(result).as(stepId).isInstanceOf(StepResult.Failed.class);
        assertThat(((StepResult.Failed) result).failure())
            .as(stepId)
            .isInstanceOf(StepFailure.Fatal.class);
      }
    }
  }

  /**
   * Review finding 3 (2026-10-29): the upgrade takes the edition from the server identity and falls
   * back to the webapp name only when the identity is unknown; the rollback looked at the name
   * alone, so a Pro server deployed as {@code jasperserver} had its database rebuilt with the CE
   * schema before the Pro export was imported into it.
   */
  @Test
  void should_rebuild_the_pro_schema_when_a_pro_webapp_is_not_named_pro() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithWebappName(tmp, "jasperserver")) {
      Plan rollback = databaseRollback(f, "r-up-ed");

      Step rebuild = Idempotency.step(rollback, "rebuild-database");

      assertThat(rebuild.title()).contains("init-js-db-pro").doesNotContain("init-js-db-ce");
    }
  }

  /**
   * Review finding 6 (2026-10-29): before js-upgrade-newdb drops the repository database and
   * rebuilds it from the point-B export, the precheck re-hashed only an adopted export; the export
   * this run wrote under snapshots/ went unchecked, though the rollback does check it.
   */
  @Test
  void should_fail_run_vendor_upgrade_precheck_when_the_run_s_own_export_changed()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-vu-sha");
      for (Step s : plan.steps()) {
        if (s.id().equals("run-vendor-upgrade")) {
          break;
        }
        Idempotency.executeOk(s, ctx, f.events::add);
      }
      Path export = SnapshotSet.of(f.fake.home, "r-vu-sha", f.os).fullExport();
      assertThat(export).isRegularFile();
      Files.write(export, new byte[] {0x00}, StandardOpenOption.APPEND);

      CheckResult result = Idempotency.step(plan, "run-vendor-upgrade").precheck(ctx);

      assertThat(result).isInstanceOf(CheckResult.Fail.class);
      assertThat(((CheckResult.Fail) result).message()).contains(export.getFileName().toString());
    }
  }

  /**
   * GA review #78: the events import runs after the vendor script changed the database; its failure
   * is a warning, not a rollback that would put the old files back over the upgraded database.
   */
  @Test
  void should_warn_and_keep_the_upgrade_when_import_events_fails() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(newdb(f).withIncludeEvents(true));
      Context ctx = start(f, plan, "r-ev-fail");
      for (Step s : plan.steps()) {
        if (s.id().equals("import-events")) {
          break;
        }
        Idempotency.executeOk(s, ctx, f.events::add);
      }
      Path buildomatic = f.packageDir.resolve("buildomatic");
      // overwritten in place, so the shell script keeps its executable bit
      Files.writeString(
          buildomatic.resolve("js-import.bat"), "@echo off\r\necho BUILD FAILED\r\nexit /b 1\r\n");
      Files.writeString(
          buildomatic.resolve("js-import.sh"), "#!/bin/sh\necho BUILD FAILED\nexit 1\n");

      StepResult result = Idempotency.step(plan, "import-events").execute(ctx, f.events::add);

      assertThat(result).isInstanceOf(StepResult.Ok.class);
      assertThat(f.logs())
          .anyMatch(m -> m.contains("import-events did not complete") && m.contains("kept"));
    }
  }

  /** Issue #106: the events import runs the target's js-import once per run. */
  @Test
  void should_import_once_when_import_events_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(newdb(f).withIncludeEvents(true));

      assertReexecutionConverges(f, plan, "r-ev", "import-events");

      assertThat(count(f.vendorLogText(), "js-import --input-zip")).isEqualTo(1);
    }
  }

  @Test
  void should_import_once_when_reimport_full_export_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan rollback = databaseRollback(f, "r-up-ri");

      assertReexecutionConverges(f, rollback, "r-rb-ri", "reimport-full-export");

      assertThat(count(f.vendorLogText(), "js-import --input-zip")).isEqualTo(1);
    }
  }

  @Test
  void should_converge_when_reimport_full_export_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan rollback = databaseRollback(f, "r-up-ric");

      assertCompensationConverges(f, rollback, "r-rb-ric", "reimport-full-export");

      assertThat(count(f.vendorLogText(), "js-import --input-zip")).isEqualTo(1);
    }
  }

  @Test
  void should_converge_when_backup_keystore_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(f, f.ops().planUpgrade(newdb(f)), "r-bk", "backup-keystore");
      assertThat(f.store().snapshots("r-bk")).hasSize(1);
    }
  }

  @Test
  void should_reuse_the_archives_when_backup_webapp_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(f, f.ops().planUpgrade(newdb(f)), "r-bw", "backup-webapp");
      assertThat(f.logs()).anyMatch(m -> m.contains("already present and verified"));
    }
  }

  /**
   * Review finding 5: a crash after the archive is in place but before its {@code .sha256} is
   * written leaves an archive with no record. The resume must not refuse forever until someone
   * deletes the archive by hand; it ends with an archive and a record that agree.
   */
  @Test
  void should_resume_backup_webapp_when_a_crash_left_an_archive_without_its_hash()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-bw-nosha");
      Idempotency.runUpTo(plan, ctx, "backup-webapp", f.events::add);
      Path archive = SnapshotSet.of(f.fake.home, "r-bw-nosha", f.os).webappArchive();
      Files.delete(SnapshotSet.shaFileFor(archive));

      Idempotency.executeOk(Idempotency.step(plan, "backup-webapp"), ctx, f.events::add);

      PointB.verifyArchive(archive, f.sha(archive));
    }
  }

  /** Review finding 5, same window in full-export: the export is moved into place, then hashed. */
  @Test
  void should_resume_full_export_when_a_crash_left_an_export_without_its_hash() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-fe-nosha");
      Idempotency.runUpTo(plan, ctx, "full-export", f.events::add);
      Path export = SnapshotSet.of(f.fake.home, "r-fe-nosha", f.os).fullExport();
      Files.delete(SnapshotSet.shaFileFor(export));

      Idempotency.executeOk(Idempotency.step(plan, "full-export"), ctx, f.events::add);

      PointB.verifyArchive(export, f.sha(export));
    }
  }

  /**
   * GA review #81: keystore.init.properties names .jrsks and .jrsksp separately (ks, ksp), so they
   * may sit in different directories; the backup and the restore must take both.
   */
  @Test
  void should_back_up_and_restore_a_keystore_whose_password_file_is_elsewhere() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path ksp = tmp.resolve("other-home").resolve(".jrsksp");
      UpgradeFixture.write(ksp, "keystore-properties-elsewhere");
      Files.delete(f.keystoreDir.resolve(".jrsksp"));
      f.fake.adapter.keystore =
          new KeystoreInfo(
              true,
              Optional.of(f.keystoreDir.resolve(".jrsks")),
              Optional.of(ksp),
              Optional.of("abc"),
              Optional.empty());
      assertThat(f.run(f.ops().planUpgrade(newdb(f)), "r-up-81", RunOptions.DEFAULT))
          .as(String.join("\n", f.logs()))
          .isInstanceOf(RunOutcome.Succeeded.class);
      UpgradeFixture.write(f.keystoreDir.resolve(".jrsks"), "changed");
      UpgradeFixture.write(ksp, "changed");

      assertThat(
              f.run(
                  f.ops().planRollback("r-up-81", RollbackPoint.B), "r-rb-81", RunOptions.DEFAULT))
          .as(String.join("\n", f.logs()))
          .isInstanceOf(RunOutcome.Succeeded.class);

      assertThat(UpgradeFixture.read(f.keystoreDir.resolve(".jrsks"))).isEqualTo("keystore-bytes");
      assertThat(UpgradeFixture.read(ksp)).isEqualTo("keystore-properties-elsewhere");
    }
  }

  /**
   * Field bundle r-20261012-202802-6c66: a running server held a byte-range lock on one file under
   * the webapp and the step failed without naming it, with a remediation about disk space. The
   * failure must name the file and point at {@code --skip-locked-files}. Windows only: a Linux lock
   * is advisory.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  void should_name_the_locked_file_and_the_option_when_backup_webapp_cannot_read_it()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path locked = f.webappDir.resolve("WEB-INF").resolve("held.lock");
      UpgradeFixture.write(locked, "held");
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-bw-locked");
      Idempotency.runUpTo(plan, ctx, "backup-keystore", f.events::add);
      Step step = Idempotency.step(plan, "backup-webapp");

      StepResult result;
      try (FileChannel channel =
              FileChannel.open(locked, StandardOpenOption.READ, StandardOpenOption.WRITE);
          FileLock lock = channel.lock()) {
        result = step.execute(ctx, f.events::add);
      }

      assertThat(result).isInstanceOf(StepResult.Failed.class);
      assertThat(result.toString()).contains(locked.toString()).contains("--skip-locked-files");
    }
  }

  /**
   * ADR-0044: with {@code --skip-locked-files} the locked file is left out, the archive is written
   * and verified, and the omission is recorded next to the archive and in the step's output, so the
   * backup says what it lacks.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  void should_record_the_locked_file_it_left_out_when_backup_webapp_skips_locked_files()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path locked = f.webappDir.resolve("WEB-INF").resolve("held.lock");
      UpgradeFixture.write(locked, "held");
      Plan plan = f.ops().planUpgrade(newdb(f).withSkipLockedFiles(true));
      Context ctx = start(f, plan, "r-bw-skip");
      Idempotency.runUpTo(plan, ctx, "backup-keystore", f.events::add);
      Step step = Idempotency.step(plan, "backup-webapp");

      try (FileChannel channel =
              FileChannel.open(locked, StandardOpenOption.READ, StandardOpenOption.WRITE);
          FileLock lock = channel.lock()) {
        Idempotency.executeOk(step, ctx, f.events::add);
      }

      SnapshotSet set = SnapshotSet.of(f.fake.home, "r-bw-skip", Platform.OsFamily.WINDOWS);
      assertThat(Archives.entries(Platform.OsFamily.WINDOWS, set.webappArchive()))
          .doesNotContain("WEB-INF/held.lock");
      assertThat(SnapshotSet.skippedFileFor(set.webappArchive()))
          .hasContent(locked.toString() + System.lineSeparator());
      assertThat(f.logs()).anyMatch(m -> m.contains("held.lock") && m.contains("left out"));
    }
  }

  @Test
  void should_converge_when_backup_config_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(f, f.ops().planUpgrade(newdb(f)), "r-bc", "backup-config");
    }
  }

  /**
   * {@code MasterPropertiesTest#should_keep_pristine_backup_when_staged_twice} covers the file op.
   */
  @Test
  void should_keep_the_pristine_backup_when_write_master_properties_executes_twice()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path target = f.packageDir.resolve("buildomatic").resolve("default_master.properties");
      UpgradeFixture.write(target, "pristine=yes\n");
      assertReexecutionConverges(
          f, f.ops().planUpgrade(newdb(f)), "r-wm", "write-master-properties");
      assertThat(f.fake.home.runDir("r-wm").resolve("default_master.properties.bak"))
          .hasContent("pristine=yes\n");
      assertThat(UpgradeFixture.read(target)).contains("pristine=yes").contains("dbHost=localhost");
    }
  }

  @Test
  void should_converge_when_write_master_properties_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path target = f.packageDir.resolve("buildomatic").resolve("default_master.properties");
      UpgradeFixture.write(target, "pristine=yes\n");
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-wm-c");
      Idempotency.runUpTo(plan, ctx, "write-master-properties");
      Step step = Idempotency.step(plan, "write-master-properties");
      Idempotency.compensateOk(step, ctx);
      Map<String, String> once = state(f, "r-wm-c");
      Idempotency.compensateOk(step, ctx);
      assertThat(state(f, "r-wm-c")).isEqualTo(once);
      assertThat(target).hasContent("pristine=yes\n");
    }
  }

  /**
   * ADR-0028 with review finding 10: the key password of an adopted export reaches the staged
   * properties as resolved, now that it is written from its char[] (MasterPropertiesTest covers the
   * escaping of special characters).
   */
  @Test
  void should_write_the_key_password_exactly_when_write_master_properties_runs() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      // set by FakeServices before the secret resolver is built
      String password = f.fake.env.get("JRS_PASSWORD");
      Path export = f.fakeExport("earlier.zip");
      Plan plan =
          f.ops()
              .planUpgrade(
                  newdb(f)
                      .withExistingExport(export)
                      .withKeyAlias("deprecatedImportExportEncSecret")
                      .withKeyPassword(SecretRef.parse("env:JRS_PASSWORD")));
      Context ctx = start(f, plan, "r-wm-key");
      Idempotency.runUpTo(plan, ctx, "write-master-properties", f.events::add);

      Properties staged = new Properties();
      try (InputStream in =
          Files.newInputStream(
              f.packageDir.resolve("buildomatic").resolve("default_master.properties"))) {
        staged.load(in);
      }
      assertThat(staged.getProperty(VendorSteps.KEY_PASS_PROPERTY)).isEqualTo(password);
    }
  }

  /** GHSA-vg6x group 165: the key password leaves the target file once, and only it. */
  @Test
  void should_remove_the_key_password_once_when_scrub_key_password_executes_twice()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path export = f.fakeExport("earlier.zip");
      Plan plan =
          f.ops()
              .planUpgrade(
                  newdb(f)
                      .withExistingExport(export)
                      .withKeyAlias("deprecatedImportExportEncSecret")
                      .withKeyPassword(SecretRef.parse("env:JRS_PASSWORD")));

      assertReexecutionConverges(f, plan, "r-scrub", VendorSteps.SCRUB_KEY_PASSWORD);

      assertThat(f.stagedMasterProperties())
          .doesNotContainKey(VendorSteps.KEY_PASS_PROPERTY)
          .containsEntry(
              "deprecatedImportExportEncSecret.keyalias", "deprecatedImportExportEncSecret");
    }
  }

  /**
   * GA review #79: the database restore re-imports an adopted export with the key alias and key
   * password the upgrade adopted it with; the record holds the reference, never the password.
   */
  @Test
  void should_reimport_an_adopted_export_with_its_key_alias_and_key_password() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      String password = f.fake.env.get("JRS_PASSWORD");
      Path export = f.fakeExport("earlier.zip");
      Plan plan =
          f.ops()
              .planUpgrade(
                  newdb(f)
                      .withExistingExport(export)
                      .withKeyAlias("sharedKey")
                      .withKeyPassword(SecretRef.parse("env:JRS_PASSWORD")));
      assertThat(f.run(plan, "r-up-79", RunOptions.DEFAULT))
          .as(String.join("\n", f.logs()))
          .isInstanceOf(RunOutcome.Succeeded.class);
      SnapshotSet set = SnapshotSet.of(f.fake.home, "r-up-79", f.os);
      assertThat(UpgradeFixture.read(set.externalRecord()))
          .contains("keyAlias=sharedKey")
          .contains("keyPasswordRef=env:JRS_PASSWORD")
          .doesNotContain(password);

      Plan rollback = f.ops().planRollback("r-up-79", new RollbackOptions(RollbackPoint.B, true));
      Context ctx = start(f, rollback, "r-rb-79");
      Idempotency.runUpTo(rollback, ctx, "reimport-full-export", f.events::add);

      String vendorLog = f.vendorLogText();
      String importLine =
          vendorLog.lines().filter(l -> l.contains("js-import")).reduce((a, b) -> b).orElseThrow();
      assertThat(importLine).contains("--keyalias sharedKey").contains("--keypass");
      assertThat(f.logs()).noneMatch(m -> m.contains(password));
    }
  }

  /** GA review #79: an unresolvable key password stops the restore before the database drops. */
  @Test
  void should_fail_rebuild_database_precheck_when_the_key_password_cannot_be_resolved()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path export = f.fakeExport("earlier.zip");
      Plan plan =
          f.ops()
              .planUpgrade(
                  newdb(f)
                      .withExistingExport(export)
                      .withKeyAlias("sharedKey")
                      .withKeyPassword(SecretRef.parse("env:JRS_PASSWORD")));
      assertThat(f.run(plan, "r-up-79u", RunOptions.DEFAULT))
          .isInstanceOf(RunOutcome.Succeeded.class);
      SnapshotSet set = SnapshotSet.of(f.fake.home, "r-up-79u", f.os);
      Files.writeString(
          set.externalRecord(),
          UpgradeFixture.read(set.externalRecord())
              .replace("env:JRS_PASSWORD", "env:JRSCTL_TEST_UNSET_79"),
          StandardCharsets.UTF_8);
      Plan rollback = f.ops().planRollback("r-up-79u", new RollbackOptions(RollbackPoint.B, true));
      Context ctx = start(f, rollback, "r-rb-79u");
      for (Step s : rollback.steps()) {
        if (s.id().equals("rebuild-database")) {
          break;
        }
        Idempotency.executeOk(s, ctx, f.events::add);
      }

      CheckResult pre = Idempotency.step(rollback, "rebuild-database").precheck(ctx);

      assertThat(pre).isInstanceOf(CheckResult.Fail.class);
      assertThat(((CheckResult.Fail) pre).message()).contains("env:JRSCTL_TEST_UNSET_79");
    }
  }

  /**
   * Review §1.4: buildomatic finds the keystore through {@code keystore.init.properties}; a fresh
   * target package has none, and the vendor scripts then create a new keystore (setup.xml {@code
   * create-ks}) and the repository's passwords become undecryptable.
   */
  @Test
  void
      should_point_the_target_buildomatic_at_the_server_keystore_when_stage_keystore_init_executes_twice()
          throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path target = f.packageDir.resolve("buildomatic").resolve("keystore.init.properties");
      assertReexecutionConverges(f, f.ops().planUpgrade(newdb(f)), "r-ksi", "stage-keystore-init");
      Properties written = load(target);
      assertThat(Path.of(written.getProperty("ks"))).isEqualTo(f.keystoreDir);
      assertThat(Path.of(written.getProperty("ksp"))).isEqualTo(f.keystoreDir);
      // no Properties.store timestamp: a re-execution in a later second must write the same bytes
      assertThat(Files.readAllLines(target, StandardCharsets.ISO_8859_1))
          .allMatch(line -> line.startsWith("ks=") || line.startsWith("ksp="));
      assertThat(f.fake.home.runDir("r-ksi").resolve("keystore.init.properties.bak"))
          .doesNotExist();
    }
  }

  /**
   * GA review #68: the installed buildomatic's file can name another keystore than the one the
   * server reads; the staged file follows the server's keystore, never that file.
   */
  @Test
  void should_stage_the_servers_keystore_when_the_installed_buildomatic_names_another()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      UpgradeFixture.write(
          f.installDir.resolve("buildomatic").resolve("keystore.init.properties"),
          "#installer\nks=/srv/stale/home\nksp=/srv/stale/home\n");
      Path target = f.packageDir.resolve("buildomatic").resolve("keystore.init.properties");
      assertReexecutionConverges(
          f, f.ops().planUpgrade(newdb(f)), "r-ksi-stale", "stage-keystore-init");
      Properties written = load(target);
      assertThat(Path.of(written.getProperty("ks"))).isEqualTo(f.keystoreDir);
      assertThat(Path.of(written.getProperty("ksp"))).isEqualTo(f.keystoreDir);
    }
  }

  @Test
  void should_converge_when_stage_keystore_init_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path target = f.packageDir.resolve("buildomatic").resolve("keystore.init.properties");
      UpgradeFixture.write(target, "ks=pristine\n");
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-ksi-c");
      Idempotency.runUpTo(plan, ctx, "stage-keystore-init");
      assertThat(UpgradeFixture.read(target)).doesNotContain("pristine");
      Step step = Idempotency.step(plan, "stage-keystore-init");
      Idempotency.compensateOk(step, ctx);
      Map<String, String> once = state(f, "r-ksi-c");
      Idempotency.compensateOk(step, ctx);
      assertThat(state(f, "r-ksi-c")).isEqualTo(once);
      assertThat(target).hasContent("ks=pristine\n");
    }
  }

  @Test
  void should_remove_the_staged_file_when_stage_keystore_init_compensates_and_there_was_none()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path target = f.packageDir.resolve("buildomatic").resolve("keystore.init.properties");
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-ksi-rm");
      Idempotency.runUpTo(plan, ctx, "stage-keystore-init");
      assertThat(target).exists();
      Step step = Idempotency.step(plan, "stage-keystore-init");
      Idempotency.compensateOk(step, ctx);
      Idempotency.compensateOk(step, ctx);
      assertThat(target).doesNotExist();
    }
  }

  @Test
  void should_fail_stage_keystore_init_precheck_when_no_keystore_location_is_known()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      f.fake.adapter.keystore = KeystoreInfo.absent("no .jrsks under the run-as user's home");
      Plan plan = f.ops().planUpgrade(newdb(f));
      CheckResult result =
          Idempotency.step(plan, "stage-keystore-init").precheck(f.ctx("r-ksi-none"));
      assertThat(result).isInstanceOf(CheckResult.Fail.class);
      CheckResult.Fail fail = (CheckResult.Fail) result;
      assertThat(fail.message()).contains("new keystore").contains("no .jrsks under");
      assertThat(fail.remediation())
          .contains(Path.of("WEB-INF", "classes", "keystore.init.properties").toString());
    }
  }

  private static Properties load(Path file) throws IOException {
    Properties p = new Properties();
    try (var in = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1)) {
      p.load(in);
    }
    return p;
  }

  /**
   * GA review #77: a cache that cannot be emptied (a file another process holds open on Windows,
   * here) is a warning; the finished vendor upgrade is not rolled back over it. A read-only file no
   * longer serves: the cache clear goes through {@code Trees}, which clears that attribute.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  void should_warn_and_go_on_when_clear_tomcat_caches_cannot_delete_a_file() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path held = f.tomcatDir.resolve("temp").resolve("held.tmp");
      UpgradeFixture.write(held, "open");
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-ctc-held");
      Step step = Idempotency.step(plan, "clear-tomcat-caches");
      // java.io opens without FILE_SHARE_DELETE, so Windows refuses to delete the file meanwhile
      StepResult result;
      try (RandomAccessFile open = new RandomAccessFile(held.toFile(), "r")) {
        result = step.execute(ctx, f.events::add);
      }

      assertThat(result).isInstanceOf(StepResult.Ok.class);
      assertThat(f.logs()).anyMatch(m -> m.contains("cannot empty") && m.contains("by hand"));
    }
  }

  /**
   * Upgrade guide 10.1 p.34: clear {@code <tomcat>/work} and {@code <tomcat>/temp} before starting.
   */
  @Test
  void should_empty_work_and_temp_when_clear_tomcat_caches_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path work = f.tomcatDir.resolve("work");
      Path temp = f.tomcatDir.resolve("temp");
      UpgradeFixture.write(
          work.resolve("Catalina")
              .resolve("localhost")
              .resolve("jasperserver-pro")
              .resolve("x.class"),
          "compiled");
      UpgradeFixture.write(temp.resolve("y.tmp"), "temp");
      assertReexecutionConverges(f, f.ops().planUpgrade(newdb(f)), "r-ctc", "clear-tomcat-caches");
      assertThat(work).isDirectory().isEmptyDirectory();
      assertThat(temp).isDirectory().isEmptyDirectory();
    }
  }

  /**
   * Upgrade guide 10.1 p.35: the repository cache is cleared with two statements; both are
   * idempotent, so a re-execution sends them again and changes nothing.
   */
  @Test
  void should_send_the_vendor_cache_sql_when_clear_repository_cache_executes_twice()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithDatabase(tmp)) {
      assertReexecutionConverges(
          f, f.ops().planUpgrade(newdb(f)), "r-crc", "clear-repository-cache");
      assertThat(f.jdbc.executed)
          .containsExactly(
              PostUpgradeSteps.CACHE_UPDATE,
              PostUpgradeSteps.CACHE_DELETE,
              PostUpgradeSteps.CACHE_UPDATE,
              PostUpgradeSteps.CACHE_DELETE);
    }
  }

  @Test
  void should_warn_with_the_sql_when_clear_repository_cache_has_no_database_configured()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(
          f, f.ops().planUpgrade(newdb(f)), "r-crc-nodb", "clear-repository-cache");
      assertThat(f.jdbc.executed).isEmpty();
      assertThat(f.logs()).anyMatch(m -> m.contains("JIRepositoryCache"));
    }
  }

  @Test
  void should_replace_the_copy_when_copy_webapp_to_tomcat_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      Path copied = f.newTomcatDir.resolve("webapps").resolve("jasperserver-pro");
      assertReexecutionConverges(
          f,
          f.ops().planUpgrade(UpgradePlanTest.withNewTomcat(f)),
          "r-cw",
          "copy-webapp-to-tomcat");
      assertThat(copied.resolve("WEB-INF")).isDirectory();
      assertThat(UpgradeFixture.read(copied.resolve("version.txt")))
          .isEqualTo(UpgradeFixture.OLD_VERSION);
      assertThat(f.webappDir.resolve("version.txt")).exists();
    }
  }

  @Test
  void should_remove_the_copy_when_copy_webapp_to_tomcat_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      Path copied = f.newTomcatDir.resolve("webapps").resolve("jasperserver-pro");
      Plan plan = f.ops().planUpgrade(UpgradePlanTest.withNewTomcat(f));
      Context ctx = start(f, plan, "r-cw-c");
      Idempotency.runUpTo(plan, ctx, "copy-webapp-to-tomcat");
      assertThat(copied).isDirectory();
      Step step = Idempotency.step(plan, "copy-webapp-to-tomcat");
      Idempotency.compensateOk(step, ctx);
      Idempotency.compensateOk(step, ctx);
      assertThat(copied).doesNotExist();
      assertThat(f.webappDir.resolve("version.txt")).exists();
    }
  }

  /** GA review #75: a running target Tomcat would deploy a half-written copy. */
  @Test
  void should_refuse_copy_webapp_to_tomcat_when_the_target_tomcat_is_running() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      Plan plan = f.ops().planUpgrade(UpgradePlanTest.withNewTomcat(f));
      Context ctx = start(f, plan, "r-cw-run");
      for (Step s : plan.steps()) {
        if (s.id().equals("copy-webapp-to-tomcat")) {
          break;
        }
        Idempotency.executeOk(s, ctx, f.events::add);
      }
      Step step = Idempotency.step(plan, "copy-webapp-to-tomcat");
      f.fake.platform.serviceState = ServiceController.State.RUNNING;

      CheckResult pre = step.precheck(ctx);

      assertThat(pre).isInstanceOf(CheckResult.Fail.class);
      assertThat(pre.toString()).contains(f.newTomcatDir.toAbsolutePath().normalize().toString());
      assertThat(f.newTomcatDir.resolve("webapps").resolve("jasperserver-pro")).doesNotExist();
    }
  }

  /** GA review #76: exit 0 without Ant's BUILD SUCCESSFUL is not a finished upgrade. */
  @Test
  void should_fail_run_vendor_upgrade_when_the_script_exits_zero_without_build_successful()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      UpgradeFixture.write(f.packageDir.resolve(UpgradeFixture.SILENT_SUCCESS), "");
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-vu-silent");
      for (Step s : plan.steps()) {
        if (s.id().equals("run-vendor-upgrade")) {
          break;
        }
        Idempotency.executeOk(s, ctx, f.events::add);
      }

      StepResult result = Idempotency.step(plan, "run-vendor-upgrade").execute(ctx, f.events::add);

      assertThat(result).isInstanceOf(StepResult.Failed.class);
      assertThat(result.toString()).contains("without Ant's BUILD SUCCESSFUL");
    }
  }

  @Test
  void should_run_the_vendor_script_once_when_run_vendor_upgrade_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(f, f.ops().planUpgrade(newdb(f)), "r-vu", "run-vendor-upgrade");
      assertThat(UpgradeFixture.read(f.vendorLog).strip().lines()).hasSize(1);
      assertThat(f.logs()).anyMatch(m -> m.contains("already completed in this run"));
    }
  }

  @Test
  void should_refuse_to_rerun_the_vendor_script_when_the_previous_attempt_never_reported_back()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-vu-crash");
      Idempotency.runUpTo(plan, ctx, "run-vendor-upgrade", f.events::add);
      Step step = Idempotency.step(plan, "run-vendor-upgrade");
      Idempotency.executeOk(step, ctx, f.events::add);
      // A power cut between the vendor script starting and its result being journalled leaves the
      // attempt marker without the done marker; js-upgrade-samedb cannot be run again blindly.
      Path runDir = f.fake.home.runDir("r-vu-crash");
      Files.delete(runDir.resolve(VendorSteps.DONE_MARKER));
      assertThat(runDir.resolve(VendorSteps.ATTEMPT_MARKER)).exists();

      StepResult again = step.execute(ctx, f.events::add);

      assertThat(again).isInstanceOf(StepResult.Failed.class);
      assertThat(((StepResult.Failed) again).failure()).isInstanceOf(StepFailure.Fatal.class);
      assertThat(again.toString())
          .contains("never reported back")
          .contains(VendorSteps.ATTEMPT_MARKER);
      assertThat(UpgradeFixture.read(f.vendorLog).strip().lines()).hasSize(1);
    }
  }

  /**
   * GA review #69: a script that never started leaves neither the attempt marker, which would make
   * a resume refuse, nor the snapshot set's launch record, which would make a database rollback
   * rebuild a database nothing touched.
   */
  @Test
  void should_remove_both_launch_records_when_the_vendor_script_never_starts() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-vu-ns");
      for (Step s : plan.steps()) {
        if (s.id().equals("run-vendor-upgrade")) {
          break;
        }
        Idempotency.executeOk(s, ctx, f.events::add);
      }
      Path buildomatic = f.packageDir.resolve("buildomatic");
      try (var files = Files.list(buildomatic)) {
        for (Path p : files.toList()) {
          String name = p.getFileName().toString();
          if (name.startsWith("js-upgrade-") || name.startsWith("js-ant")) {
            Files.delete(p);
          }
        }
      }
      Step step = Idempotency.step(plan, "run-vendor-upgrade");

      StepResult result = step.execute(ctx, f.events::add);

      assertThat(result).isInstanceOf(StepResult.Failed.class);
      assertThat(f.vendorLogText()).doesNotContain("upgrade");
      assertThat(f.fake.home.runDir("r-vu-ns").resolve(VendorSteps.ATTEMPT_MARKER)).doesNotExist();
      assertThat(SnapshotSet.of(f.fake.home, "r-vu-ns", f.os).vendorStarted()).doesNotExist();
    }
  }

  @Test
  void should_converge_when_run_vendor_upgrade_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      String oldHash = f.sha(f.webappDir.resolve("scripts").resolve("app.js"));
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-vu-c");
      Idempotency.runUpTo(plan, ctx, "run-vendor-upgrade");
      Step step = Idempotency.step(plan, "run-vendor-upgrade");
      Idempotency.compensateOk(step, ctx);
      Map<String, String> once = state(f, "r-vu-c");
      Idempotency.compensateOk(step, ctx);
      assertThat(state(f, "r-vu-c")).isEqualTo(once);
      assertThat(f.sha(f.webappDir.resolve("scripts").resolve("app.js"))).isEqualTo(oldHash);
      assertThat(UpgradeFixture.read(f.webappDir.resolve("version.txt")))
          .isEqualTo(UpgradeFixture.OLD_VERSION);
    }
  }

  /**
   * ADR-0048, field run r-20261027-230841-272f: with --tomcat-dir the vendor script never touches
   * the old webapp or the installed buildomatic, so point B leaves them where they are instead of
   * moving trees the old server may still hold open (both renames failed on the field box).
   */
  @Test
  void should_leave_the_old_trees_alone_when_run_vendor_upgrade_compensates_with_tomcat_dir()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      Plan plan = f.ops().planUpgrade(UpgradePlanTest.withNewTomcat(f));
      Context ctx = start(f, plan, "r-vu-sbs");
      Idempotency.runUpTo(plan, ctx, "run-vendor-upgrade");
      Path sentinel = f.webappDir.resolve("written-after-point-b.txt");
      Files.writeString(sentinel, "the old server's own file");
      Step step = Idempotency.step(plan, "run-vendor-upgrade");

      Idempotency.compensateOk(step, ctx, f.events::add);
      Map<String, String> once = state(f, "r-vu-sbs");
      Idempotency.compensateOk(step, ctx, f.events::add);

      assertThat(state(f, "r-vu-sbs")).isEqualTo(once);
      assertThat(sentinel).as("the old webapp was not replaced").exists();
      assertThat(f.fake.home.runDir("r-vu-sbs").resolve(PointB.ASIDE_DIR)).doesNotExist();
      assertThat(f.logs()).anyMatch(m -> m.contains("as they are (not touched by it)"));
      assertThat(f.logs()).noneMatch(m -> m.contains("webapp restored from"));
    }
  }

  /**
   * Field run r-20261027-211006-91a5: a Windows rename refused with access denied carries no
   * reason, so the message was only "source -> target"; the failure names the exception type.
   */
  @Test
  void should_name_the_exception_type_when_the_point_b_webapp_restore_fails() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-vu-fail");
      Idempotency.runUpTo(plan, ctx, "run-vendor-upgrade");
      // a file where the aside directory goes: moving the webapp aside cannot even start
      Path runDir = f.fake.home.runDir("r-vu-fail");
      Files.createDirectories(runDir);
      Files.writeString(runDir.resolve(PointB.ASIDE_DIR), "in the way");
      Step step = Idempotency.step(plan, "run-vendor-upgrade");

      StepResult result = step.compensate(ctx, f.events::add);

      assertThat(result).isInstanceOf(StepResult.Failed.class);
      assertThat(result.toString())
          .contains("point B restore incomplete")
          .contains("webapp: FileAlreadyExistsException");
    }
  }

  @Test
  void should_stop_once_when_stop_service_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(
          f, f.ops().planUpgrade(samedb(f)), "r-stop", "full-export-stop-service");
      assertThat(f.fake.platform.controller.events).containsExactly("stop");
      assertThat(f.fake.home.runDir("r-stop").resolve("full-export-stop-service.stopped")).exists();
    }
  }

  @Test
  void should_start_once_when_stop_service_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(samedb(f));
      Context ctx = start(f, plan, "r-stop-c");
      Idempotency.runUpTo(plan, ctx, "full-export-stop-service");
      Step stop = Idempotency.step(plan, "full-export-stop-service");
      Idempotency.compensateOk(stop, ctx);
      Idempotency.compensateOk(stop, ctx);
      assertThat(f.fake.platform.controller.events).containsExactly("stop", "start");
      assertThat(f.fake.platform.serviceState).isEqualTo(ServiceController.State.RUNNING);
      assertThat(f.fake.home.runDir("r-stop-c").resolve("full-export-stop-service.stopped"))
          .doesNotExist();
    }
  }

  @Test
  void should_start_once_when_start_service_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(
          f, f.ops().planUpgrade(samedb(f)), "r-start", "full-export-start-service");
      assertThat(f.fake.platform.controller.events).containsExactly("stop", "start");
    }
  }

  @Test
  void should_stop_once_when_start_service_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = f.ops().planUpgrade(samedb(f));
      Context ctx = start(f, plan, "r-start-c");
      Idempotency.runUpTo(plan, ctx, "full-export-start-service");
      Step startStep = Idempotency.step(plan, "full-export-start-service");
      Idempotency.compensateOk(startStep, ctx);
      Idempotency.compensateOk(startStep, ctx);
      assertThat(f.fake.platform.controller.events).containsExactly("stop", "start", "stop");
    }
  }

  @Test
  void should_converge_when_plan_hotfix_reapply_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      f.store().recordHotfixInstalled(installed("HF-A", "r-a"), List.of());
      Step step = new ReconcileSteps.PlanHotfixReapply(f.runtime(), input(f), List.of("HF-A"));
      assertThat(step.mutating()).isTrue();
      Context ctx = f.ctx("r-hr");
      Idempotency.executeOk(step, ctx);
      Map<String, String> once = state(f, "r-hr");

      Idempotency.executeOk(step, ctx);

      assertThat(state(f, "r-hr")).isEqualTo(once);
      assertThat(f.store().hotfix("HF-A").orElseThrow().state()).isEqualTo(HotfixState.SUPERSEDED);
      assertThat(f.fake.home.runDir("r-hr").resolve("plan-hotfix-reapply.superseded"))
          .hasContent("HF-A");
    }
  }

  @Test
  void should_converge_when_plan_hotfix_reapply_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      f.store().recordHotfixInstalled(installed("HF-A", "r-a"), List.of());
      Step step = new ReconcileSteps.PlanHotfixReapply(f.runtime(), input(f), List.of("HF-A"));
      Context ctx = f.ctx("r-hr-c");
      Idempotency.executeOk(step, ctx);
      Idempotency.compensateOk(step, ctx);
      Map<String, String> once = state(f, "r-hr-c");

      Idempotency.compensateOk(step, ctx);

      assertThat(state(f, "r-hr-c")).isEqualTo(once);
      assertThat(f.store().hotfix("HF-A").orElseThrow().state()).isEqualTo(HotfixState.INSTALLED);
    }
  }

  /** Issue #49: the re-pack ZIP is written by a step, so planning leaves nothing behind. */
  @Test
  void should_converge_when_repack_hotfix_bundle_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path bundle = Files.createDirectories(tmp.resolve("bundle-copy"));
      Files.writeString(bundle.resolve("manifest.json"), "{}", StandardCharsets.UTF_8);
      Files.createDirectories(bundle.resolve("files"));
      Files.writeString(bundle.resolve("files").resolve("a.txt"), "a", StandardCharsets.UTF_8);
      Path zip = f.fake.home.runs().resolve("upgrade-reapply").resolve("hf-a.zip");
      Step step = new RepackHotfixBundle(bundle, zip);
      Context ctx = f.ctx("r-rp");

      Idempotency.executeOk(step, ctx);
      Idempotency.executeOk(step, ctx);

      List<String> names = new ArrayList<>();
      try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
        for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
          names.add(e.getName());
        }
      }
      assertThat(names).containsExactly("files/a.txt", "manifest.json");
    }
  }

  @Test
  void should_converge_when_repack_hotfix_bundle_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path bundle = Files.createDirectories(tmp.resolve("bundle-copy-c"));
      Files.writeString(bundle.resolve("manifest.json"), "{}", StandardCharsets.UTF_8);
      Path zip = f.fake.home.runs().resolve("upgrade-reapply").resolve("hf-c.zip");
      Step step = new RepackHotfixBundle(bundle, zip);
      Context ctx = f.ctx("r-rp-c");
      Idempotency.executeOk(step, ctx);

      Idempotency.compensateOk(step, ctx);
      Idempotency.compensateOk(step, ctx);

      assertThat(zip).doesNotExist();
    }
  }

  @Test
  void should_fail_the_precheck_when_the_bundle_copy_is_gone() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Step step =
          new RepackHotfixBundle(tmp.resolve("missing"), f.fake.home.runs().resolve("x.zip"));

      assertThat(step.precheck(f.ctx("r-rp-m"))).isInstanceOf(CheckResult.Fail.class);
    }
  }

  @Test
  void should_converge_when_plan_customization_reapply_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path file = registerCustomization(f, "custom.properties");
      Plan plan = f.ops().planUpgrade(newdb(f));
      Step step = Idempotency.step(plan, "plan-customization-reapply");
      Context ctx = f.ctx("r-cr");
      Idempotency.executeOk(step, ctx, f.events::add);
      Map<String, String> once = state(f, "r-cr");

      Idempotency.executeOk(step, ctx, f.events::add);

      assertThat(state(f, "r-cr")).isEqualTo(once);
      assertThat(UpgradeFixture.read(file)).isEqualTo(CUSTOMIZED);
      assertThat(f.logs()).anyMatch(m -> m.contains("already in place"));
    }
  }

  /**
   * A crash after the snapshot and the first copy leaves the second file un-customised; the
   * re-execution copies it, and the compensation must still restore both upgraded files.
   */
  @Test
  void
      should_restore_every_file_when_plan_customization_reapply_compensates_after_a_partial_re_execution()
          throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path first = registerCustomization(f, "first.properties");
      Path second = registerCustomization(f, "second.properties");
      Plan plan = f.ops().planUpgrade(newdb(f));
      Step step = Idempotency.step(plan, "plan-customization-reapply");
      Context ctx = f.ctx("r-cr-partial");
      Idempotency.executeOk(step, ctx);
      // the process died after copying the first file: the second is still the upgraded one
      UpgradeFixture.write(second, ORIGINAL);

      Idempotency.executeOk(step, ctx);
      assertThat(UpgradeFixture.read(first)).isEqualTo(CUSTOMIZED);
      assertThat(UpgradeFixture.read(second)).isEqualTo(CUSTOMIZED);

      Idempotency.compensateOk(step, ctx);

      assertThat(UpgradeFixture.read(first)).as("first file restored").isEqualTo(ORIGINAL);
      assertThat(UpgradeFixture.read(second)).as("second file restored").isEqualTo(ORIGINAL);
    }
  }

  @Test
  void should_converge_when_plan_customization_reapply_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path file = registerCustomization(f, "custom.properties");
      Plan plan = f.ops().planUpgrade(newdb(f));
      Step step = Idempotency.step(plan, "plan-customization-reapply");
      Context ctx = f.ctx("r-cr-c");
      Idempotency.executeOk(step, ctx);
      Idempotency.compensateOk(step, ctx);
      Map<String, String> once = state(f, "r-cr-c");

      Idempotency.compensateOk(step, ctx);

      assertThat(state(f, "r-cr-c")).isEqualTo(once);
      assertThat(UpgradeFixture.read(file)).isEqualTo(ORIGINAL);
    }
  }

  /**
   * The second execution finds no INSTALLED hotfix left (the first one superseded them all) and
   * must not lose the recorded list, or the compensation could no longer put the states back.
   */
  @Test
  void should_keep_the_superseded_list_when_record_upgrade_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      f.store().recordHotfixInstalled(installed("HF-OLD", "r-old"), List.of());
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-ru");
      Idempotency.runAll(plan, ctx);
      Map<String, String> once = state(f, "r-ru");
      Step step = Idempotency.step(plan, "record-upgrade");

      Idempotency.executeOk(step, ctx);

      assertThat(state(f, "r-ru")).isEqualTo(once);
      assertThat(f.fake.home.runDir("r-ru").resolve("record-upgrade.superseded"))
          .hasContent("HF-OLD");
      Idempotency.compensateOk(step, ctx);
      assertThat(f.store().hotfix("HF-OLD").orElseThrow().state()).isEqualTo(HotfixState.INSTALLED);
    }
  }

  @Test
  void should_converge_when_record_upgrade_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      f.store().recordHotfixInstalled(installed("HF-OLD", "r-old"), List.of());
      assertCompensationConverges(f, f.ops().planUpgrade(newdb(f)), "r-ru-c", "record-upgrade");
      assertThat(f.store().hotfix("HF-OLD").orElseThrow().state()).isEqualTo(HotfixState.INSTALLED);
    }
  }

  @Test
  void should_keep_the_pre_upgrade_copy_when_point_config_at_target_executes_twice()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      String original = UpgradeFixture.read(f.fake.home.configFile());
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-pc");
      Idempotency.runAll(plan, ctx, f.events::add);
      String once = UpgradeFixture.read(f.fake.home.configFile());
      Step step = Idempotency.step(plan, "point-config-at-target");

      Idempotency.executeOk(step, ctx, f.events::add);

      assertThat(UpgradeFixture.read(f.fake.home.configFile())).isEqualTo(once);
      assertThat(once).isNotEqualTo(original);
      assertThat(SnapshotSet.of(f.fake.home, "r-pc", f.os).dir().resolve("jrsctl-config.yaml"))
          .hasContent(original);
    }
  }

  @Test
  void should_converge_when_point_config_at_target_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      String original = UpgradeFixture.read(f.fake.home.configFile());
      Plan plan = f.ops().planUpgrade(newdb(f));
      Context ctx = start(f, plan, "r-pc-c");
      Idempotency.runAll(plan, ctx, f.events::add);
      Step step = Idempotency.step(plan, "point-config-at-target");

      Idempotency.compensateOk(step, ctx, f.events::add);
      Idempotency.compensateOk(step, ctx, f.events::add);

      assertThat(UpgradeFixture.read(f.fake.home.configFile())).isEqualTo(original);
    }
  }

  /** A registered customization under the source Tomcat, and a plan into the new Tomcat. */
  private static Step registryMove(UpgradeFixture f) {
    f.store()
        .registerCustomization(
            new com.jaspersoft.jrsctl.core.state.Customization(
                f.tomcatDir.resolve("webapps").resolve(f.webappName).resolve("custom.properties"),
                "0".repeat(64),
                Optional.empty(),
                java.time.Instant.EPOCH));
    return Idempotency.step(
        f.ops().planUpgrade(UpgradePlanTest.withNewTomcat(f)),
        CustomizationRegistrySteps.MOVE_TO_TARGET);
  }

  private static List<Path> registeredPaths(UpgradeFixture f) {
    return f.store().customizations().stream()
        .map(c -> c.path().toAbsolutePath().normalize())
        .toList();
  }

  @Test
  void should_move_each_row_once_when_move_customization_registry_executes_twice()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      Step step = registryMove(f);
      Context ctx = f.ctx("r-mcr-e");

      Idempotency.executeOk(step, ctx, f.events::add);
      Idempotency.executeOk(step, ctx, f.events::add);

      assertThat(registeredPaths(f))
          .containsExactly(
              f.newTomcatDir
                  .resolve("webapps")
                  .resolve(f.webappName)
                  .resolve("custom.properties")
                  .toAbsolutePath()
                  .normalize());
    }
  }

  @Test
  void should_move_each_row_back_once_when_move_customization_registry_compensates_twice()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      Step step = registryMove(f);
      List<Path> before = registeredPaths(f);
      Context ctx = f.ctx("r-mcr-c");
      Idempotency.executeOk(step, ctx, f.events::add);

      Idempotency.compensateOk(step, ctx, f.events::add);
      Idempotency.compensateOk(step, ctx, f.events::add);

      assertThat(registeredPaths(f)).isEqualTo(before);
    }
  }

  // ---------------------------------------------------------------- rollback plan

  @Test
  void should_converge_when_restore_jrsctl_config_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      String original = UpgradeFixture.read(f.fake.home.configFile());
      Plan plan = rollbackPlan(f);
      Context ctx = start(f, plan, "r-rjc");
      Idempotency.runUpTo(plan, ctx, "restore-jrsctl-config", f.events::add);

      Idempotency.executeOk(Idempotency.step(plan, "restore-jrsctl-config"), ctx, f.events::add);

      assertThat(UpgradeFixture.read(f.fake.home.configFile())).isEqualTo(original);
    }
  }

  @Test
  void should_converge_when_restore_jrsctl_config_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan plan = rollbackPlan(f);
      String upgraded = UpgradeFixture.read(f.fake.home.configFile());
      Context ctx = start(f, plan, "r-rjc-c");
      Idempotency.runAll(plan, ctx, f.events::add);
      Step step = Idempotency.step(plan, "restore-jrsctl-config");

      Idempotency.compensateOk(step, ctx, f.events::add);
      Idempotency.compensateOk(step, ctx, f.events::add);

      assertThat(UpgradeFixture.read(f.fake.home.configFile())).isEqualTo(upgraded);
    }
  }

  @Test
  void should_converge_when_restore_webapp_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(f, rollbackPlan(f), "r-rb", "restore-webapp");
      assertThat(UpgradeFixture.read(f.webappDir.resolve("version.txt")))
          .isEqualTo(UpgradeFixture.OLD_VERSION);
      assertThat(f.fake.home.runDir("r-rb").resolve("aside").resolve("jasperserver-pro"))
          .isDirectory();
    }
  }

  @Test
  void should_converge_when_restore_webapp_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertCompensationConverges(f, rollbackPlan(f), "r-rb-c", "restore-webapp");
      assertThat(UpgradeFixture.read(f.webappDir.resolve("version.txt")))
          .as("the upgraded tree is back in place")
          .isEqualTo(UpgradeFixture.NEW_VERSION);
    }
  }

  @Test
  void should_converge_when_restore_buildomatic_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(f, rollbackPlan(f), "r-rbb", "restore-buildomatic");
    }
  }

  /**
   * The pre-restore snapshot must keep the post-upgrade file from the first execution, so that
   * compensation after a re-execution still brings the upgraded file back.
   */
  @Test
  void should_keep_the_pre_restore_snapshot_when_restore_config_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Plan back = rollbackPlan(f);
      assertReexecutionConverges(f, back, "r-rc", "restore-config");
      assertThat(UpgradeFixture.read(contextXml(f))).doesNotContain("changed");

      Idempotency.compensateOk(Idempotency.step(back, "restore-config"), f.ctx("r-rc"));

      assertThat(UpgradeFixture.read(contextXml(f))).isEqualTo(CHANGED_XML);
    }
  }

  @Test
  void should_converge_when_restore_config_compensates_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertCompensationConverges(f, rollbackPlan(f), "r-rc-c", "restore-config");
      assertThat(UpgradeFixture.read(contextXml(f))).isEqualTo(CHANGED_XML);
    }
  }

  @Test
  void should_keep_the_pre_restore_snapshot_when_restore_keystore_executes_twice()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path keystore = f.keystoreDir.resolve(".jrsks");
      Plan back = rollbackPlan(f);
      assertReexecutionConverges(f, back, "r-rk", "restore-keystore");
      assertThat(UpgradeFixture.read(keystore)).isEqualTo("keystore-bytes");

      Idempotency.compensateOk(Idempotency.step(back, "restore-keystore"), f.ctx("r-rk"));

      assertThat(UpgradeFixture.read(keystore)).isEqualTo("keystore-changed-by-the-upgrade");
    }
  }

  @Test
  void should_converge_when_record_rollback_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      assertReexecutionConverges(f, rollbackPlan(f), "r-rr", "record-rollback");
      assertThat(
              f.store().auditRows(50).stream()
                  .filter(a -> a.action().equals("upgrade.rolled-back")))
          .as("audit is an append-only log; a re-executed record step appends again")
          .hasSize(2);
    }
  }

  // ---------------------------------------------------------------- embedded step

  @Test
  void should_delegate_to_the_inner_step_when_embedded_step_executes_twice() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      CountingStep inner = new CountingStep();
      Step embedded = new EmbeddedStep(inner, "JRS-8.2.0-HF-0001");
      Context ctx = f.ctx("r-emb");

      Idempotency.executeOk(embedded, ctx);
      Idempotency.executeOk(embedded, ctx);
      Idempotency.compensateOk(embedded, ctx);

      assertThat(embedded.id()).isEqualTo("reapply-jrs-8.2.0-hf-0001-inner");
      assertThat(embedded.phase()).isEqualTo(Phases.RECONCILE);
      assertThat(embedded.mutating()).isTrue();
      assertThat(embedded.irreversible()).isFalse();
      assertThat(embedded.retryPolicy()).isEqualTo(RetryPolicy.NONE);
      assertThat(inner.executions)
          .containsExactly("r-emb-hf-jrs-8.2.0-hf-0001", "r-emb-hf-jrs-8.2.0-hf-0001");
      assertThat(inner.compensations).containsExactly("r-emb-hf-jrs-8.2.0-hf-0001");
    }
  }

  /** Records the run ids it was executed and compensated under. */
  private static final class CountingStep implements Step {
    final List<String> executions = new ArrayList<>();
    final List<String> compensations = new ArrayList<>();

    @Override
    public String id() {
      return "inner";
    }

    @Override
    public String title() {
      return "inner";
    }

    @Override
    public String phase() {
      return "apply";
    }

    @Override
    public CheckResult precheck(Context ctx) {
      return CheckResult.pass();
    }

    @Override
    public StepResult execute(Context ctx, EventSink out) {
      executions.add(ctx.runId());
      return StepResult.ok();
    }

    @Override
    public StepResult compensate(Context ctx, EventSink out) {
      compensations.add(ctx.runId());
      return StepResult.ok();
    }
  }
}
