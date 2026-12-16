package com.jaspersoft.jrsctl.ops.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.engine.Recovery;
import com.jaspersoft.jrsctl.core.engine.RunOptions;
import com.jaspersoft.jrsctl.core.engine.RunOutcome;
import com.jaspersoft.jrsctl.core.engine.Runner;
import com.jaspersoft.jrsctl.core.engine.Sleeper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * GA review #431 (group 214, O8-1.12): a repository load that dies between "the schema was created"
 * and "the schema was loaded" leaves a pending run, and {@code runs recover} must finish it
 * (--resume) or take back what it made (--rollback, which drops only the schema this run created).
 * The crash is an Error thrown from the vendor tool call, so nothing runs after it, as in a power
 * cut: the step stays RUNNING and the run has no terminal state.
 */
class RepositoryLoadCrashRecoveryTest {

  @TempDir Path tmp;

  private static boolean initialising(java.util.List<String> command) {
    return command.stream().anyMatch(a -> a.contains("init-js-db"));
  }

  private static void crash(LoadFixture f, Plan plan, String runId) {
    f.crashOn = RepositoryLoadCrashRecoveryTest::initialising;
    assertThatThrownBy(() -> f.run(plan, runId)).isInstanceOf(LoadFixture.SimulatedCrash.class);
    f.crashOn = command -> false;
  }

  private static Recovery recovery(LoadFixture f) {
    return new Recovery(
        f.store(), new Runner(f.store(), f.events::add, f.fake.clock, Sleeper.none()));
  }

  @Test
  void should_leave_a_pending_run_with_the_schema_created_when_the_process_dies_mid_init()
      throws Exception {
    try (LoadFixture f = LoadFixture.create(tmp)) {
      crash(f, f.ops().planLoad(f.options()), "r-load-crash");

      assertThat(f.store().pendingRuns())
          .extracting(r -> r.runId())
          .containsExactly("r-load-crash");
      assertThat(f.schemaExists()).as("create-js-db ran before the crash").isTrue();
    }
  }

  @Test
  void should_load_the_schema_when_the_run_is_resumed_after_the_crash() throws Exception {
    try (LoadFixture f = LoadFixture.create(tmp)) {
      Plan plan = f.ops().planLoad(f.options());
      crash(f, plan, "r-load-resume");

      RunOutcome outcome =
          recovery(f)
              .resume(
                  f.ops().planLoad(f.options()),
                  "r-load-resume",
                  f.ctx("r-load-resume"),
                  RunOptions.DEFAULT);

      assertThat(outcome).as(String.join("\n", f.logs())).isInstanceOf(RunOutcome.Succeeded.class);
      assertThat(f.store().pendingRuns()).isEmpty();
      assertThat(f.schemaExists()).isTrue();
      assertThat(f.vendorLogText())
          .contains("js-ant init-js-db-pro")
          .contains("js-import --input-zip");
      assertThat(f.home().snapshots().resolve("r-load-resume").resolve(LoadSteps.RECORD_FILE))
          .exists();
    }
  }

  @Test
  void should_drop_only_the_schema_this_run_created_when_the_run_is_rolled_back_after_the_crash()
      throws Exception {
    try (LoadFixture f = LoadFixture.create(tmp)) {
      Plan plan = f.ops().planLoad(f.options());
      crash(f, plan, "r-load-rollback");

      RunOutcome outcome =
          recovery(f)
              .rollback(f.ops().planLoad(f.options()), "r-load-rollback", f.ctx("r-load-rollback"));

      assertThat(outcome).as(String.join("\n", f.logs())).isInstanceOf(RunOutcome.RolledBack.class);
      assertThat(f.store().pendingRuns()).isEmpty();
      assertThat(f.schemaExists()).as("the schema this run created is gone").isFalse();
      assertThat(f.jdbc.executed).anyMatch(sql -> sql.startsWith("DROP DATABASE"));
    }
  }

  /**
   * GA review #89: the marker records which server the schema was created on, so a recovery whose
   * configuration now points elsewhere refuses instead of dropping a schema of the same name there.
   */
  @Test
  void should_refuse_to_drop_when_the_schema_was_created_on_another_server() throws Exception {
    try (LoadFixture f = LoadFixture.create(tmp)) {
      crash(f, f.ops().planLoad(f.options()), "r-load-moved");
      Path marker = SchemaDrop.marker(f.ctx("r-load-moved"));
      assertThat(SchemaDrop.server(f.ctx("r-load-moved"))).isPresent();
      String other = SchemaDrop.serverHash("jdbc:postgresql://other-host:5432/postgres");
      Files.writeString(
          marker,
          Files.readString(marker)
              .replace(SchemaDrop.server(f.ctx("r-load-moved")).orElseThrow(), other));

      RunOutcome outcome =
          recovery(f)
              .rollback(f.ops().planLoad(f.options()), "r-load-moved", f.ctx("r-load-moved"));

      assertThat(outcome).as(String.join("\n", f.logs())).isInstanceOf(RunOutcome.Failed.class);
      assertThat(((RunOutcome.Failed) outcome).rollbackIncomplete()).isTrue();
      assertThat(((RunOutcome.Failed) outcome).cause()).contains("is not the one this run created");
      assertThat(f.jdbc.executed).noneMatch(sql -> sql.startsWith("DROP DATABASE"));
      assertThat(f.schemaExists()).isTrue();
    }
  }

  /** GA review #89: a marker that does not say which server is not trusted to drop anything. */
  @Test
  void should_refuse_to_drop_when_the_marker_does_not_record_the_server() throws Exception {
    try (LoadFixture f = LoadFixture.create(tmp)) {
      crash(f, f.ops().planLoad(f.options()), "r-load-old");
      Path marker = SchemaDrop.marker(f.ctx("r-load-old"));
      Files.writeString(
          marker,
          String.join(
              System.lineSeparator(),
              Files.readString(marker).lines().filter(l -> !l.startsWith("server=")).toList()));

      RunOutcome outcome =
          recovery(f).rollback(f.ops().planLoad(f.options()), "r-load-old", f.ctx("r-load-old"));

      assertThat(outcome).as(String.join("\n", f.logs())).isInstanceOf(RunOutcome.Failed.class);
      assertThat(((RunOutcome.Failed) outcome).cause())
          .contains("does not record which database server");
      assertThat(f.jdbc.executed).noneMatch(sql -> sql.startsWith("DROP DATABASE"));
    }
  }

  /**
   * GA review #88: the rebuilt plan reads the properties as they are now, so the resume compares
   * them with the hash the run pinned when it started using them.
   */
  @Test
  void should_refuse_to_resume_when_default_master_changed_after_the_crash() throws Exception {
    try (LoadFixture f = LoadFixture.create(tmp)) {
      crash(f, f.ops().planLoad(f.options()), "r-load-edited");
      f.master(
          LoadFixture.MASTER + System.lineSeparator() + "dbPort=5433" + System.lineSeparator());
      String vendorLog = f.vendorLogText();

      RunOutcome outcome =
          recovery(f)
              .resume(
                  f.ops().planLoad(f.options()),
                  "r-load-edited",
                  f.ctx("r-load-edited"),
                  RunOptions.DEFAULT);

      assertThat(outcome)
          .as(String.join("\n", f.logs()))
          .isInstanceOf(RunOutcome.PrecheckFailed.class);
      assertThat(((RunOutcome.PrecheckFailed) outcome).message())
          .contains("changed since this run started using it");
      assertThat(f.vendorLogText()).as("no vendor target ran again").isEqualTo(vendorLog);
      assertThat(f.store().pendingRuns()).extracting(r -> r.runId()).contains("r-load-edited");
    }
  }

  /** GA review #88: the export is checked again right before js-import, not only at adoption. */
  @Test
  void should_refuse_to_import_when_the_export_changed_after_the_crash() throws Exception {
    try (LoadFixture f = LoadFixture.create(tmp)) {
      Plan plan = f.ops().planLoad(f.options());
      crash(f, plan, "r-load-swapped");
      Files.write(f.export, new byte[] {1, 2, 3}, java.nio.file.StandardOpenOption.APPEND);

      RunOutcome outcome =
          recovery(f).resume(plan, "r-load-swapped", f.ctx("r-load-swapped"), RunOptions.DEFAULT);

      assertThat(outcome)
          .as(String.join("\n", f.logs()))
          .isNotInstanceOf(RunOutcome.Succeeded.class);
      assertThat(outcome.toString()).contains("changed since the plan was made");
      assertThat(f.vendorLogText()).doesNotContain("js-import --input-zip");
    }
  }
}
