package com.jaspersoft.jrsctl.ops.upgrade;

import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.engine.StepFailure;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.event.EventSink;
import java.nio.file.Path;
import java.util.List;

/** Step failure constructors shared by the upgrade steps. */
final class Failures {

  private Failures() {}

  static StepResult recoverable(String cause, String nextAction) {
    return StepResult.failed(StepFailure.recoverable(cause, nextAction));
  }

  static StepResult recoverable(
      String cause, String nextAction, List<Path> affected, List<Path> backups) {
    return StepResult.failed(
        new StepFailure.Recoverable(
            cause, List.copyOf(affected), List.of(), List.copyOf(backups), nextAction));
  }

  /**
   * GA review #78: an optional step that runs after the vendor script has changed the database
   * (events, password migration) must not undo the upgrade when it fails, because the files would
   * be put back over a database that stays upgraded. Its failure becomes a warning that names what
   * to do by hand; any other result passes through.
   */
  static StepResult bestEffort(
      UpgradeRuntime rt, Context ctx, EventSink out, Step step, StepResult result) {
    if (result instanceof StepResult.Failed f) {
      Logs.warn(
          rt,
          ctx,
          out,
          step,
          step.id()
              + " did not complete: "
              + f.failure().cause()
              + "; the upgrade itself is kept. "
              + f.failure().nextAction());
      return StepResult.ok();
    }
    return result;
  }

  /** A failure the Runner must not compensate: the next action belongs to the operator. */
  static StepResult fatal(
      String cause, String nextAction, List<Path> affected, List<Path> backups) {
    return StepResult.failed(
        new StepFailure.Fatal(
            cause, List.copyOf(affected), List.of(), List.copyOf(backups), nextAction));
  }

  static String describe(Exception e) {
    String msg = e.getMessage();
    return msg == null || msg.isBlank()
        ? e.getClass().getSimpleName()
        : e.getClass().getSimpleName() + ": " + msg;
  }
}
