package com.jaspersoft.jrsctl.app;

import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.redact.Redactor;
import com.jaspersoft.jrsctl.ops.PlanRegistry;
import com.jaspersoft.jrsctl.ops.smoke.SmokeOperation;
import com.jaspersoft.jrsctl.ops.smoke.SmokeOptions;
import com.jaspersoft.jrsctl.ops.smoke.SmokeReport;
import java.io.PrintWriter;
import java.time.Clock;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * {@code jrsctl smoke} (spec §12.2). Invariants: the read-only report always runs first and its
 * exit code (0 or 2, after {@code --fail-on}) is the command's when {@code --mutating} is absent or
 * the report did not pass; with {@code --mutating} and a passing report, the smoke plan goes
 * through {@link PlanExecutor} like every other mutating command, so a pending run blocks it (exit
 * 8), it asks for confirmation unless {@code --yes}, takes the run lock (exit 9 when held), is
 * recoverable with {@code runs recover}, and exits with the run's code (0, 3, 4, 5; GA review #44).
 */
@Command(
    name = "smoke",
    mixinStandardHelpOptions = true,
    exitCodeOnInvalidInput = ExitCodes.USAGE,
    description = "Exercise the server: login, repository, a report, the scheduler and an export.")
final class SmokeCommand implements Callable<Integer> {

  @Spec CommandSpec spec;
  @Mixin GlobalOptions global;
  @Mixin GateOptions gate;

  @Option(
      names = "--mutating",
      description = "Also create, run and delete a temporary report under /temp (journaled plan).")
  boolean mutating;

  @Option(
      names = "--plan",
      description = "With --mutating: show the plan after the report and exit without running it.")
  boolean plan;

  @Override
  public Integer call() {
    PrintWriter out = spec.commandLine().getOut();
    Redactor redactor = Redactor.global();
    try (Bootstrap boot = Bootstrap.open(global, Env.vars(), Clock.systemUTC())) {
      SmokeOperation operation = new SmokeOperation(boot.services());
      SmokeReport computed = operation.run(SmokeOptions.DEFAULT);
      SmokeReport report =
          new SmokeReport(
              computed.items(),
              computed.counts(),
              gate.exit(computed.exitCode(), computed.items()),
              computed.runId());
      if (global.json()) {
        out.println(JsonOut.writeRedacted(redactor, report));
        out.flush();
      } else {
        ReportPrinter.print(
            out, report.items(), report.counts(), Ansi.forStdout(global, Env.vars()), redactor);
      }
      int reportExit =
          gate.writeJunit(
              "smoke", report.items(), report.exitCode(), spec.commandLine().getErr(), redactor);
      if (!mutating || reportExit != ExitCodes.SUCCESS) {
        if (mutating && !global.json()) {
          out.println("--mutating not run: the read-only checks did not pass");
          out.flush();
        }
        return reportExit;
      }
      PrintWriter err = spec.commandLine().getErr();
      String key = operation.newMutatingKey();
      Plan planned;
      try {
        planned = operation.planMutating(key);
      } catch (RuntimeException e) {
        return ExitCodes.reportPlanningFailure(out, err, global.json(), e);
      }
      PlanExecutor executor = new PlanExecutor(boot.services(), global, out, err, Env.vars());
      return executor.execute(
          new PlanExecutor.Request(
              planned,
              PlanRegistry.SMOKE_MUTATING,
              PlanRegistry.smokeMutatingArgs(key),
              plan,
              false));
    }
  }
}
