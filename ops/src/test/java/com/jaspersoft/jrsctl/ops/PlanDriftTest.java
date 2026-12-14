package com.jaspersoft.jrsctl.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.engine.PlanFingerprint;
import com.jaspersoft.jrsctl.core.engine.PlanSummary;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.event.EventSink;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A recovered run must replay the plan the operator confirmed (GA review #40). */
class PlanDriftTest {

  @Test
  void should_report_nothing_when_the_rebuilt_plan_matches() {
    Plan stored = plan(List.of("stop", "swap", "start"), Map.of("bundle", "sha256:a"));

    assertThat(PlanDrift.difference(PlanJson.toJson(stored), stored)).isEmpty();
  }

  @Test
  void should_refuse_when_a_step_is_dropped_that_had_not_run_yet() {
    Plan stored = plan(List.of("stop", "swap", "reapply", "start"), Map.of("bundle", "sha256:a"));
    Plan rebuilt = plan(List.of("stop", "swap", "start"), Map.of("bundle", "sha256:a"));

    assertThat(PlanDrift.difference(PlanJson.toJson(stored), rebuilt))
        .hasValueSatisfying(
            d -> assertThat(d).contains("steps differ").contains("reapply vs start"));
  }

  @Test
  void should_refuse_when_a_step_is_inserted() {
    Plan stored = plan(List.of("stop", "swap"), Map.of());
    Plan rebuilt = plan(List.of("stop", "extra", "swap"), Map.of());

    assertThat(PlanDrift.difference(PlanJson.toJson(stored), rebuilt)).isPresent();
  }

  @Test
  void should_refuse_when_a_request_input_changed() {
    Plan stored = plan(List.of("swap"), Map.of("bundle", "sha256:a", "reapplyHotfixes", "true"));
    Plan rebuilt = plan(List.of("swap"), Map.of("bundle", "sha256:a", "reapplyHotfixes", "false"));

    assertThat(PlanDrift.difference(PlanJson.toJson(stored), rebuilt))
        .hasValueSatisfying(d -> assertThat(d).contains("reapplyHotfixes"));
  }

  @Test
  void should_ignore_inputs_that_describe_live_state_a_run_changes_itself() {
    Plan stored =
        plan(
            List.of("swap"),
            Map.of("bundle", "sha256:a", "server", "10.0.0", "file:/x.jar", "h1", "config", "c1"));
    Plan rebuilt =
        plan(
            List.of("swap"),
            Map.of("bundle", "sha256:a", "server", "10.1.0", "file:/x.jar", "h2", "config", "c2"));

    assertThat(PlanDrift.difference(PlanJson.toJson(stored), rebuilt)).isEmpty();
  }

  @Test
  void should_refuse_when_the_stored_plan_is_unreadable_or_has_no_steps() {
    Plan rebuilt = plan(List.of("swap"), Map.of());

    assertThat(PlanDrift.difference("not json", rebuilt)).isPresent();
    assertThat(PlanDrift.difference("{}", rebuilt)).isPresent();
  }

  private static Plan plan(List<String> ids, Map<String, String> inputs) {
    PlanSummary summary =
        new PlanSummary(
            "hotfix apply",
            "server-1",
            List.of(),
            List.of(),
            false,
            List.of(),
            Map.of(),
            "snapshot",
            List.of());
    return new Plan(
        "p-1", ids.stream().map(PlanDriftTest::step).toList(), summary, PlanFingerprint.of(inputs));
  }

  private static Step step(String id) {
    return new Step() {
      @Override
      public String id() {
        return id;
      }

      @Override
      public String title() {
        return id;
      }

      @Override
      public String phase() {
        return "apply";
      }

      @Override
      public String detail() {
        return "";
      }

      @Override
      public boolean mutating() {
        return true;
      }

      @Override
      public CheckResult precheck(Context ctx) {
        return CheckResult.pass();
      }

      @Override
      public StepResult execute(Context ctx, EventSink out) {
        return StepResult.ok();
      }

      @Override
      public StepResult compensate(Context ctx, EventSink out) {
        return StepResult.ok();
      }
    };
  }
}
