package com.jaspersoft.jrsctl.ops.upgrade;

import static org.assertj.core.api.Assertions.assertThat;

import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.engine.RunOptions;
import com.jaspersoft.jrsctl.core.engine.RunOutcome;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.ops.customizations.DefaultCustomizationOperations;
import com.jaspersoft.jrsctl.ops.upgrade.UpgradeOperations.UpgradeOptions;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class CustomizationReapplyTest {

  private static final String ORIGINAL = "a=1\nb=2\nc=3\n";
  private static final String CUSTOMIZED = "a=1\nb=two\nc=3\n";
  private static final String UPGRADED = "a=1\nb=2\nc=3\nd=4\n";

  @TempDir Path tmp;

  private Step reapplyStep(UpgradeFixture f) {
    Plan plan = f.ops().planUpgrade(UpgradeOptions.newdb(UpgradeFixture.NEW_VERSION, f.packageDir));
    return UpgradeFixture.step(plan, "plan-customization-reapply");
  }

  private Path registerCustomized(UpgradeFixture f) throws Exception {
    return registerCustomized(
        f, f.webappDir.resolve("WEB-INF").resolve("classes").resolve("custom.properties"));
  }

  private Path registerCustomized(UpgradeFixture f, Path file) throws Exception {
    Path pristine = tmp.resolve("pristine.properties");
    UpgradeFixture.write(pristine, ORIGINAL);
    UpgradeFixture.write(file, CUSTOMIZED);
    DefaultCustomizationOperations ops =
        new DefaultCustomizationOperations(f.services, f.snapshots());
    ops.register(file, java.util.Optional.of(pristine));
    assertThat(f.store().customizations().get(0).originalSha256()).isEqualTo(f.sha(pristine));
    return file;
  }

  @Test
  void should_stop_and_restart_the_service_around_reapply_when_a_target_is_under_web_inf()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      registerCustomized(f);
      Plan plan =
          f.ops().planUpgrade(UpgradeOptions.newdb(UpgradeFixture.NEW_VERSION, f.packageDir));

      assertThat(UpgradeFixture.ids(plan))
          .containsSubsequence(
              "wait-for-server",
              "plan-customization-reapply-stop-service",
              "plan-customization-reapply",
              "plan-customization-reapply-start-service",
              "plan-customization-reapply-wait-for-server",
              "smoke");
      assertThat(plan.byPhase().get("reconcile").stream().map(Step::id))
          .contains(
              "plan-customization-reapply-stop-service",
              "plan-customization-reapply-start-service",
              "plan-customization-reapply-wait-for-server");

      RunOutcome outcome = f.run(plan, "r-cust-svc", RunOptions.DEFAULT);

      assertThat(outcome).as(String.join("\n", f.logs())).isInstanceOf(RunOutcome.Succeeded.class);
      assertThat(f.fake.platform.controller.events)
          .as(
              "the vendor upgrade (newdb takes the full export after its stop, review §1.6) and"
                  + " the WEB-INF customisation each stop and start")
          .containsExactly("stop", "start", "stop", "start");
    }
  }

  @Test
  void should_not_add_service_steps_when_no_customization_is_under_web_inf() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      registerCustomized(f, f.webappDir.resolve("scripts").resolve("custom.js"));
      Plan plan =
          f.ops().planUpgrade(UpgradeOptions.newdb(UpgradeFixture.NEW_VERSION, f.packageDir));

      assertThat(UpgradeFixture.ids(plan))
          .contains("plan-customization-reapply")
          .doesNotContain(
              "plan-customization-reapply-stop-service",
              "plan-customization-reapply-start-service",
              "plan-customization-reapply-wait-for-server");
    }
  }

  @Test
  void should_refuse_the_upgrade_when_a_registered_file_was_edited_after_registration()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path file = registerCustomized(f);
      UpgradeFixture.write(file, "a=1\nb=changed-in-march\nc=3\n");
      Plan plan =
          f.ops().planUpgrade(UpgradeOptions.newdb(UpgradeFixture.NEW_VERSION, f.packageDir));

      CheckResult result =
          UpgradeFixture.step(plan, "verify-customization-drift").precheck(f.ctx("r-drift"));

      assertThat(result).isInstanceOf(CheckResult.Fail.class);
      assertThat(((CheckResult.Fail) result).message()).contains(file.toString());
      assertThat(((CheckResult.Fail) result).remediation()).contains("customizations register");
    }
  }

  @Test
  void should_pass_the_drift_check_when_registered_files_are_unchanged() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      registerCustomized(f);
      Plan plan =
          f.ops().planUpgrade(UpgradeOptions.newdb(UpgradeFixture.NEW_VERSION, f.packageDir));

      assertThat(UpgradeFixture.step(plan, "verify-customization-drift").precheck(f.ctx("r-ok")))
          .isInstanceOf(CheckResult.Pass.class);
    }
  }

  @Test
  void should_reapply_customization_when_upgraded_file_equals_the_original() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path file = registerCustomized(f);
      UpgradeFixture.write(file, ORIGINAL);
      Step step = reapplyStep(f);
      Context ctx = f.ctx("r-cust-1");

      StepResult result = step.execute(ctx, f.events::add);

      assertThat(result).as(String.join("\n", f.logs())).isInstanceOf(StepResult.Ok.class);
      assertThat(UpgradeFixture.read(file)).isEqualTo(CUSTOMIZED);
      assertThat(f.snapshots().find("r-cust-1", "reapply-customizations")).isPresent();
      assertThat(f.logs()).anyMatch(m -> m.contains("re-applied"));
      assertThat(f.store().auditRows(10))
          .anyMatch(a -> a.action().equals("customizations.reapplied"));

      assertThat(step.compensate(ctx, f.events::add)).isInstanceOf(StepResult.Ok.class);
      assertThat(UpgradeFixture.read(file))
          .as("compensation restores the upgraded file")
          .isEqualTo(ORIGINAL);
    }
  }

  @Test
  void should_report_conflict_with_a_diff_and_leave_the_file_when_upgrade_changed_it()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path file = registerCustomized(f);
      UpgradeFixture.write(file, UPGRADED);
      Step step = reapplyStep(f);

      StepResult result = step.execute(f.ctx("r-cust-2"), f.events::add);

      assertThat(result).isInstanceOf(StepResult.Ok.class);
      assertThat(UpgradeFixture.read(file)).as("never blind-copied").isEqualTo(UPGRADED);
      List<String> logs = f.logs();
      assertThat(logs).anyMatch(m -> m.startsWith("CONFLICT ") && m.contains(file.toString()));
      assertThat(logs).anyMatch(m -> m.contains("-b=two"));
      assertThat(logs).anyMatch(m -> m.contains("+b=2"));
      assertThat(logs).anyMatch(m -> m.contains("+d=4"));
      assertThat(logs).anyMatch(m -> m.contains("1 conflict(s)"));
      assertThat(f.snapshots().find("r-cust-2", "reapply-customizations")).isEmpty();
    }
  }

  @Test
  void should_report_already_in_place_when_upgraded_file_equals_the_customized_copy()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      registerCustomized(f);
      Step step = reapplyStep(f);

      StepResult result = step.execute(f.ctx("r-cust-3"), f.events::add);

      assertThat(result).isInstanceOf(StepResult.Ok.class);
      assertThat(f.logs()).anyMatch(m -> m.contains("already in place"));
      assertThat(f.logs()).anyMatch(m -> m.contains("0 re-applied, 0 conflict(s)"));
    }
  }

  private static Step reapplyStepWithNewTomcat(UpgradeFixture f) {
    return UpgradeFixture.step(
        f.ops().planUpgrade(UpgradePlanTest.withNewTomcat(f)), "plan-customization-reapply");
  }

  private static Path newTomcatCopy(UpgradeFixture f) {
    return f.newTomcatDir
        .resolve("webapps")
        .resolve(f.webappName)
        .resolve("WEB-INF")
        .resolve("classes")
        .resolve("custom.properties");
  }

  /**
   * GA review #84: with --tomcat-dir on another drive the configured base shares no root with the
   * new Tomcat; the snapshot is based on the re-applied files alone.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  void should_base_the_reapply_snapshot_on_the_files_when_the_new_tomcat_is_on_another_drive() {
    Path base = Path.of("C:\\jasper\\apache-tomcat");
    Path a = Path.of("D:\\tomcat11\\webapps\\jasperserver-pro\\scripts\\a.js");
    Path b = Path.of("D:\\tomcat11\\webapps\\jasperserver-pro\\WEB-INF\\b.xml");

    assertThat(ReconcileSteps.snapshotBase(base, List.of(a, b)))
        .isEqualTo(Path.of("D:\\tomcat11\\webapps\\jasperserver-pro"));
  }

  @Test
  void should_keep_the_configured_base_when_every_reapplied_file_is_under_it() {
    Path base = tmp.resolve("tomcat").toAbsolutePath();
    Path a = base.resolve("webapps").resolve("jasperserver-pro").resolve("a.js");

    assertThat(ReconcileSteps.snapshotBase(base, List.of(a))).isEqualTo(base);
  }

  @Test
  void should_reapply_to_the_new_tomcat_copy_when_tomcat_dir_is_given() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      Path registered = registerCustomized(f);
      Path upgraded = newTomcatCopy(f);
      UpgradeFixture.write(upgraded, ORIGINAL);
      Step step = reapplyStepWithNewTomcat(f);
      Context ctx = f.ctx("r-cust-host-1");

      StepResult result = step.execute(ctx, f.events::add);

      assertThat(result).as(String.join("\n", f.logs())).isInstanceOf(StepResult.Ok.class);
      assertThat(UpgradeFixture.read(upgraded)).isEqualTo(CUSTOMIZED);
      assertThat(UpgradeFixture.read(registered))
          .as("the source Tomcat is left as it is")
          .isEqualTo(CUSTOMIZED);
      assertThat(f.logs()).anyMatch(m -> m.contains("reconciled as " + upgraded));
      assertThat(f.logs()).noneMatch(m -> m.contains("already in place"));

      assertThat(step.compensate(ctx, f.events::add)).isInstanceOf(StepResult.Ok.class);
      assertThat(UpgradeFixture.read(upgraded))
          .as("compensation restores the new Tomcat's file")
          .isEqualTo(ORIGINAL);
    }
  }

  /**
   * GA review #87: after a run into a new Tomcat the registry names the files there, keeps the
   * snapshot it was registered with, and the compensation puts the rows back.
   */
  @Test
  void should_move_the_registry_into_the_new_tomcat_and_back_when_tomcat_dir_is_given()
      throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      Path registered = registerCustomized(f).toAbsolutePath().normalize();
      Path upgraded = newTomcatCopy(f).toAbsolutePath().normalize();
      Step move =
          UpgradeFixture.step(
              f.ops().planUpgrade(UpgradePlanTest.withNewTomcat(f)),
              CustomizationRegistrySteps.MOVE_TO_TARGET);
      Context ctx = f.ctx("r-cust-move-1");

      assertThat(move.execute(ctx, f.events::add)).isInstanceOf(StepResult.Ok.class);
      assertThat(move.execute(ctx, f.events::add))
          .as("idempotent")
          .isInstanceOf(StepResult.Ok.class);
      assertThat(f.store().customizations())
          .singleElement()
          .satisfies(
              c -> {
                assertThat(c.path().toAbsolutePath().normalize()).isEqualTo(upgraded);
                assertThat(
                        f.snapshots()
                            .find(
                                DefaultCustomizationOperations.snapshotRunId(c),
                                DefaultCustomizationOperations.STEP))
                    .as("the moved row still finds the content it was registered with")
                    .isPresent();
              });

      assertThat(move.compensate(ctx, f.events::add)).isInstanceOf(StepResult.Ok.class);
      assertThat(f.store().customizations())
          .singleElement()
          .extracting(c -> c.path().toAbsolutePath().normalize())
          .isEqualTo(registered);
    }
  }

  @Test
  void should_plan_no_registry_move_without_tomcat_dir() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      registerCustomized(f);
      assertThat(
              UpgradeFixture.ids(
                  f.ops()
                      .planUpgrade(UpgradeOptions.newdb(UpgradeFixture.NEW_VERSION, f.packageDir))))
          .doesNotContain(CustomizationRegistrySteps.MOVE_TO_TARGET);
    }
  }

  @Test
  void should_report_conflict_on_the_new_tomcat_copy_when_the_vendor_changed_it() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      registerCustomized(f);
      Path upgraded = newTomcatCopy(f);
      UpgradeFixture.write(upgraded, UPGRADED);
      Step step = reapplyStepWithNewTomcat(f);

      StepResult result = step.execute(f.ctx("r-cust-host-2"), f.events::add);

      assertThat(result).isInstanceOf(StepResult.Ok.class);
      assertThat(UpgradeFixture.read(upgraded)).as("never blind-copied").isEqualTo(UPGRADED);
      assertThat(f.logs())
          .as("issue #384: the unchanged source copy must not read as already in place")
          .noneMatch(m -> m.contains("already in place"))
          .anyMatch(m -> m.startsWith("CONFLICT ") && m.contains(upgraded.toString()))
          .anyMatch(m -> m.contains("+d=4"));
    }
  }

  @Test
  void should_report_conflict_when_the_new_tomcat_has_no_copy() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.createWithManualService(tmp)) {
      registerCustomized(f);
      Step step = reapplyStepWithNewTomcat(f);

      StepResult result = step.execute(f.ctx("r-cust-host-3"), f.events::add);

      assertThat(result).isInstanceOf(StepResult.Ok.class);
      assertThat(f.logs())
          .anyMatch(
              m ->
                  m.startsWith("CONFLICT ")
                      && m.contains(newTomcatCopy(f).toString())
                      && m.contains("absent after the upgrade"));
    }
  }

  @Test
  void should_report_conflict_when_the_file_vanished_after_the_upgrade() throws Exception {
    try (UpgradeFixture f = UpgradeFixture.create(tmp)) {
      Path file = registerCustomized(f);
      java.nio.file.Files.delete(file);
      Step step = reapplyStep(f);

      StepResult result = step.execute(f.ctx("r-cust-4"), f.events::add);

      assertThat(result).isInstanceOf(StepResult.Ok.class);
      assertThat(f.logs())
          .anyMatch(m -> m.startsWith("CONFLICT ") && m.contains("absent after the upgrade"));
    }
  }
}
