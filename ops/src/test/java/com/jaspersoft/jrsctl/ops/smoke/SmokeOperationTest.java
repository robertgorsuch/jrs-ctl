package com.jaspersoft.jrsctl.ops.smoke;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jaspersoft.jrsctl.core.engine.CancellationToken;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.engine.RunOptions;
import com.jaspersoft.jrsctl.core.engine.RunOutcome;
import com.jaspersoft.jrsctl.core.engine.Runner;
import com.jaspersoft.jrsctl.core.engine.Sleeper;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.event.EventSink;
import com.jaspersoft.jrsctl.jrs.api.Handles;
import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import com.jaspersoft.jrsctl.ops.FakeServices;
import com.jaspersoft.jrsctl.ops.ReportItem;
import com.jaspersoft.jrsctl.ops.ReportItem.Status;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SmokeOperationTest {

  @TempDir Path tmp;

  private static final String YAML =
      """
      server:
        baseUrl: http://localhost:8080/jasperserver-pro
        auth:
          username: jasperadmin
          passwordRef: env:JRS_PASSWORD
      """;

  private static Map<String, ReportItem> byName(SmokeReport report) {
    return report.items().stream().collect(Collectors.toMap(ReportItem::name, Function.identity()));
  }

  private static SmokeOperation op(FakeServices fake) {
    return new SmokeOperation(fake.build(), EventSink.discard(), Sleeper.none());
  }

  @Test
  void should_pass_every_probe_when_server_answers_with_a_pdf() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      SmokeReport report = op(fake).run(SmokeOptions.DEFAULT);

      Map<String, ReportItem> items = byName(report);
      assertThat(items.keySet())
          .containsExactlyInAnyOrder(
              "server", "login", "repository", "report", "scheduler", "export");
      assertThat(report.exitCode()).as(report.items().toString()).isEqualTo(0);
      assertThat(items.get("report").detail()).contains(SmokeOperation.DEFAULT_REPORT_URI);
      assertThat(items.get("export").status()).isEqualTo(Status.PASS);
      assertThat(report.runId()).isEmpty();
      assertThat(fake.adapter.calls)
          .contains(
              "login jasperadmin", "listFolder /", "schedulerReachable", "downloadExport exp-1")
          .noneMatch(c -> c.startsWith("createFolder"));
      try (var files = Files.list(fake.home.runs())) {
        assertThat(files).as("temp files removed").isEmpty();
      }
    }
  }

  @Test
  void should_warn_not_fail_when_sample_report_is_missing() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      fake.adapter.missingReports.add(SmokeOperation.DEFAULT_REPORT_URI);

      SmokeReport report = op(fake).run(SmokeOptions.DEFAULT);

      ReportItem item = byName(report).get("report");
      assertThat(item.status()).isEqualTo(Status.WARN);
      assertThat(item.remediation()).contains("smoke.reportUri");
      assertThat(report.exitCode()).isEqualTo(0);
    }
  }

  /** GA review group 27: a report engine that answers 500 is a failed smoke, not a warning. */
  @Test
  void should_fail_report_when_the_server_cannot_render_a_report_that_exists() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      fake.adapter.brokenReportEngine = true;

      SmokeReport report = op(fake).run(SmokeOptions.DEFAULT);

      ReportItem item = byName(report).get("report");
      assertThat(item.status()).isEqualTo(Status.FAIL);
      assertThat(item.detail()).contains("internal server error");
      assertThat(item.remediation()).contains("server log").doesNotContain("smoke.reportUri");
      assertThat(report.exitCode()).isEqualTo(2);
    }
  }

  /** GA review group 28: the export probe is one sample resource, never all of /public. */
  @Test
  void should_export_only_the_sample_resource_and_warn_when_it_is_missing() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      SmokeReport report = op(fake).run(SmokeOptions.DEFAULT);

      assertThat(byName(report).get("export").detail()).contains(SmokeOperation.DEFAULT_REPORT_URI);
      assertThat(fake.adapter.calls).anyMatch(c -> c.startsWith("startExport"));

      fake.adapter.missingResources.add(SmokeOperation.DEFAULT_REPORT_URI);
      fake.adapter.calls.clear();
      SmokeReport second = op(fake).run(SmokeOptions.DEFAULT);

      assertThat(byName(second).get("export").status()).isEqualTo(Status.WARN);
      assertThat(fake.adapter.calls).noneMatch(c -> c.startsWith("startExport"));
    }
  }

  @Test
  void should_fail_report_when_output_is_not_a_pdf() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      fake.adapter.reportBytes = new byte[4096];

      SmokeReport report = op(fake).run(SmokeOptions.DEFAULT);

      assertThat(byName(report).get("report").status()).isEqualTo(Status.FAIL);
      assertThat(byName(report).get("report").detail()).contains("%PDF");
      assertThat(report.exitCode()).isEqualTo(2);
    }
  }

  @Test
  void should_fail_export_when_server_reports_failure() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      fake.adapter.exportPhase = Handles.Phase.FAILED;

      SmokeReport report = op(fake).run(SmokeOptions.DEFAULT);

      assertThat(byName(report).get("export").status()).isEqualTo(Status.FAIL);
    }
  }

  /**
   * Review finding 1.11, remainder: the export probe polled with a token-less sleep and caught
   * every runtime exception, so a cancellation during an upgrade's verify smoke was slept out and
   * then reported as a failed export instead of ending the run.
   */
  @Test
  void should_stop_the_export_probe_at_the_cancellation_rather_than_after_the_poll_interval()
      throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      fake.adapter.exportPhase = Handles.Phase.INPROGRESS;
      CancellationToken token = new CancellationToken();
      CancellingSleeper sleeper = new CancellingSleeper(token);
      SmokeOperation op = new SmokeOperation(fake.build(), EventSink.discard(), sleeper);

      assertThatThrownBy(() -> op.run(SmokeOptions.DEFAULT, token))
          .isInstanceOf(CancellationToken.CancelledException.class);
      assertThat(sleeper.slept).isLessThanOrEqualTo(Sleeper.SLICE);
      assertThat(fake.adapter.calls.stream().filter(c -> c.startsWith("pollExport")).count())
          .isEqualTo(1);
    }
  }

  /** Books every requested sleep and cancels the token on the first one, like Ctrl-C mid-wait. */
  static final class CancellingSleeper implements Sleeper {
    private final CancellationToken token;
    Duration slept = Duration.ZERO;

    CancellingSleeper(CancellationToken token) {
      this.token = token;
    }

    @Override
    public void sleep(Duration duration) {
      slept = slept.plus(duration);
      token.cancel("operator");
    }
  }

  @Test
  void should_skip_everything_when_server_unreachable() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      fake.unreachable = true;

      SmokeReport report = op(fake).run(SmokeOptions.DEFAULT);

      Map<String, ReportItem> items = byName(report);
      assertThat(items.get("server").status()).isEqualTo(Status.FAIL);
      assertThat(items.get("login").status()).isEqualTo(Status.SKIP);
      assertThat(report.exitCode()).isEqualTo(2);
    }
  }

  /** GA review #44: the report never mutates; --mutating is a plan the caller runs. */
  @Test
  void should_send_no_mutation_from_the_report() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      SmokeReport report = op(fake).run(SmokeOptions.DEFAULT);

      assertThat(byName(report)).doesNotContainKey("mutating");
      assertThat(report.runId()).isEmpty();
      assertThat(fake.adapter.calls)
          .noneMatch(c -> c.startsWith("createFolder") || c.startsWith("deleteResource"));
    }
  }

  private static RunOutcome runMutating(FakeServices fake, String key, String runId) {
    Plan plan = op(fake).planMutating(key);
    Context ctx =
        new Context(
            runId,
            fake.home,
            fake.platform,
            new CancellationToken(),
            Map.of(JrsAdapter.class, fake.adapter));
    return new Runner(fake.stateStore(), e -> {}, fake.clock, Sleeper.none())
        .run(plan, ctx, plan.fingerprint(), RunOptions.DEFAULT);
  }

  @Test
  void should_create_run_and_remove_smoke_folder_when_the_mutating_plan_runs() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      RunOutcome outcome = runMutating(fake, "k1", "r-smoke-1");

      assertThat(outcome).isInstanceOf(RunOutcome.Succeeded.class);
      String folder = SmokePlan.folderUri("k1");
      assertThat(fake.adapter.calls)
          .containsSubsequence(
              "createFolder " + folder,
              "uploadJrxmlReport " + folder + "/" + SmokePlan.REPORT_LABEL,
              "runReportToPdf " + folder + "/" + SmokePlan.REPORT_LABEL,
              "deleteResource " + folder);
      assertThat(fake.adapter.folders.get("/temp")).doesNotContain(folder);
      assertThat(fake.stateStore().pendingRuns()).isEmpty();
    }
  }

  @Test
  void should_roll_back_folder_when_report_run_fails_in_mutating_plan() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      fake.adapter.reportBytes = new byte[10];

      RunOutcome outcome = runMutating(fake, "k2", "r-smoke-2");

      assertThat(outcome).isInstanceOf(RunOutcome.RolledBack.class);
      String folder = SmokePlan.folderUri("k2");
      assertThat(fake.adapter.folders.get("/temp")).doesNotContain(folder);
      assertThat(fake.adapter.calls).contains("deleteResource " + folder);
    }
  }

  @Test
  void should_rebuild_the_same_mutating_plan_from_the_same_key() throws Exception {
    try (FakeServices fake = FakeServices.in(tmp.resolve("home")).yaml(YAML)) {
      Plan first = op(fake).planMutating("k3");
      Plan again = op(fake).planMutating("k3");

      assertThat(again.planId()).isEqualTo(first.planId());
      assertThat(again.fingerprint()).isEqualTo(first.fingerprint());
      assertThat(again.steps())
          .extracting(Step::id)
          .isEqualTo(first.steps().stream().map(Step::id).toList());
    }
  }
}
