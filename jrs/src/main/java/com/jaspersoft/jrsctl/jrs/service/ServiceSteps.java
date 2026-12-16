package com.jaspersoft.jrsctl.jrs.service;

import com.jaspersoft.jrsctl.core.config.ConfigException;
import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.RetryPolicy;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.engine.StepFailure;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.event.Event;
import com.jaspersoft.jrsctl.core.event.EventSink;
import com.jaspersoft.jrsctl.core.platform.ServiceControlException;
import com.jaspersoft.jrsctl.core.platform.ServiceController;
import com.jaspersoft.jrsctl.jrs.api.JrsUnreachableException;
import com.jaspersoft.jrsctl.jrs.api.ServerIdentity;
import com.jaspersoft.jrsctl.jrs.rest.RestException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * The service stop, start and wait steps of every plan that touches the service: hotfix apply and
 * rollback (spec §8.2 steps 6 and 10, §8.3), upgrade, reconcile and rollback (spec §10.2 steps 4,
 * 9, 11) and vendor export and import (spec §7.3, §7.4). One implementation, since every copy that
 * preceded it drifted (review finding 1.13 for hotfix and upgrade, issue #43 for the vendor
 * strategy's copy, which recorded its stop too late and waited out a refused command). Invariants:
 * stop and start consult the controller's state first and leave a service already in the wanted
 * state alone; a state the controller cannot determine is refused at precheck, before anything is
 * stopped; a stop writes a run-scoped marker <em>before</em> it acts, so its compensation starts
 * the service exactly when this run tried to stop it, including a stop that went wrong half-way,
 * and never when the operator had it stopped; a start's compensation stops it again;
 * wait-for-server polls the server through {@link ServiceRuntime#refreshIdentity()} with the spec
 * §6.5 backoff under a ten-minute cap and mutates nothing. A platform that refuses a command
 * outright ({@link ServiceControlException}) fails at once with the rights remediation rather than
 * being waited out (spec §5.3).
 */
public final class ServiceSteps {

  public static final String STOP = "stop-service";
  public static final String START = "start-service";
  public static final String WAIT = "wait-for-server";
  public static final Duration WAIT_CAP = Duration.ofMinutes(10);

  /** The platform refused the service command outright; waiting would not have helped. */
  public static final String RIGHTS_REMEDIATION =
      "run jrsctl with the rights the service manager demands (see the message), then re-run;"
          + " nothing was changed";

  private static final String CONFIG_REMEDIATION = "check service.* in config.yaml";

  private ServiceSteps() {}

  public static Step stop(ServiceRuntime rt, String phase, String id) {
    return stop(ServiceRuntime.Source.fixed(rt), phase, id);
  }

  public static Step start(ServiceRuntime rt, String phase, String id) {
    return start(ServiceRuntime.Source.fixed(rt), phase, id);
  }

  public static Step waitForServer(ServiceRuntime rt, String phase, String id) {
    return waitForServer(ServiceRuntime.Source.fixed(rt), phase, id);
  }

  public static Step stop(ServiceRuntime.Source source, String phase, String id) {
    return new StopService(source, phase, id, false);
  }

  /**
   * A stop whose compensation, after starting the service again, waits for the server to answer
   * {@code serverInfo} as {@link #waitForServer} does: for a plan whose earlier compensations talk
   * to the server over REST, which a Tomcat that has only just started refuses (GA review #58). A
   * server that does not answer in time is logged, not failed: the service is started, and those
   * compensations report their own failures.
   */
  public static Step stopAwaitingOnRollback(ServiceRuntime.Source source, String phase, String id) {
    return new StopService(source, phase, id, true);
  }

  public static Step start(ServiceRuntime.Source source, String phase, String id) {
    return new StartService(source, phase, id);
  }

  public static Step waitForServer(ServiceRuntime.Source source, String phase, String id) {
    return new WaitForServer(source, phase, id);
  }

  /** Precheck shared by stop and start: the service must be identifiable and its state known. */
  public static CheckResult controllerCheck(ServiceRuntime rt) {
    try {
      ServiceController controller = rt.controller();
      if (controller.state() == ServiceController.State.UNKNOWN) {
        return CheckResult.fail(
            "service state cannot be determined (" + controller.describe() + ")",
            "check service.kind, service.name and service.scriptPath in config.yaml; the manual"
                + " kind needs an interactive session");
      }
      return CheckResult.pass();
    } catch (ConfigException e) {
      return CheckResult.fail(e.getMessage(), e.remediation());
    } catch (RuntimeException e) {
      return CheckResult.fail("cannot query the service: " + describe(e), CONFIG_REMEDIATION);
    }
  }

  /** Start of the cause when a stop waited out its timeout with the service still up. */
  static final String STOP_TIMEOUT_CAUSE = "service did not stop within";

  /** Marker content: the stop timed out, so the server may be half-stopped (GA review #392). */
  private static final String MARKER_STOP_TIMED_OUT = "stop-timed-out";

  /** Stops the service unless it is stopped already; a refusal or a timeout is recoverable. */
  public static StepResult stop(ServiceRuntime rt, BooleanSupplier cancelled) {
    try {
      ServiceController controller = rt.controller();
      if (controller.state() == ServiceController.State.STOPPED) {
        return StepResult.ok();
      }
      ServiceController.State result = controller.stop(rt.serviceTimeout(), cancelled);
      if (result == ServiceController.State.STOPPED) {
        return StepResult.ok();
      }
      return recoverable(
          STOP_TIMEOUT_CAUSE
              + " "
              + rt.serviceTimeout().toSeconds()
              + "s (state "
              + result
              + ", "
              + controller.describe()
              + ")",
          "stop the service by hand or raise service.stopTimeoutSeconds, then run again");
    } catch (ServiceControlException e) {
      return recoverable(e.getMessage(), RIGHTS_REMEDIATION);
    } catch (RuntimeException e) {
      return recoverable("cannot stop the service: " + describe(e), CONFIG_REMEDIATION);
    }
  }

  /** Starts the service unless it is running already, waiting up to {@link #WAIT_CAP}. */
  public static StepResult start(ServiceRuntime rt, BooleanSupplier cancelled) {
    try {
      ServiceController controller = rt.controller();
      if (controller.state() == ServiceController.State.RUNNING) {
        return StepResult.ok();
      }
      // installation guide p.51 (issue #113): the bundled database first, then Tomcat
      Optional<ServiceController> database = rt.databaseController();
      if (database.isPresent() && database.get().state() != ServiceController.State.RUNNING) {
        ServiceController.State db;
        try {
          db = database.get().start(WAIT_CAP, cancelled);
        } catch (ServiceControlException e) {
          return recoverable(
              "the bundled database service "
                  + database.get().describe()
                  + " refused to start: "
                  + e.getMessage(),
              RIGHTS_REMEDIATION);
        }
        if (db != ServiceController.State.RUNNING) {
          return recoverable(
              "the bundled database service did not start within "
                  + WAIT_CAP.toMinutes()
                  + " minutes (state "
                  + db
                  + ", "
                  + database.get().describe()
                  + "); "
                  + CompanionDatabase.VENDOR_NOTE,
              "start the database service by hand, then run again");
        }
      }
      ServiceController.State result = controller.start(WAIT_CAP, cancelled);
      if (result == ServiceController.State.RUNNING) {
        return StepResult.ok();
      }
      return recoverable(
          "service did not start within "
              + WAIT_CAP.toMinutes()
              + " minutes (state "
              + result
              + ", "
              + controller.describe()
              + ")",
          "check the Tomcat log and start the service by hand");
    } catch (ServiceControlException e) {
      return recoverable(e.getMessage(), RIGHTS_REMEDIATION);
    } catch (RuntimeException e) {
      return recoverable("cannot start the service: " + describe(e), CONFIG_REMEDIATION);
    }
  }

  static String fileSafe(String stepId) {
    return stepId.replaceAll("[^A-Za-z0-9._-]", "_");
  }

  private static StepResult recoverable(String cause, String nextAction) {
    return StepResult.failed(StepFailure.recoverable(cause, nextAction));
  }

  private static String describe(Exception e) {
    String msg = e.getMessage();
    return msg == null || msg.isBlank()
        ? e.getClass().getSimpleName()
        : e.getClass().getSimpleName() + ": " + msg;
  }

  private static void log(
      ServiceRuntime rt,
      Context ctx,
      EventSink out,
      Step step,
      Event.Log.Level level,
      String message) {
    out.emit(
        new Event.Log(
            rt.clock().instant(),
            ctx.runId(),
            Optional.of(step.id()),
            step.phase(),
            level,
            message));
  }

  /** Stops the service; compensation starts it only if this run tried to stop it. */
  private static final class StopService implements Step {
    private final ServiceRuntime.Source source;
    private final String phase;
    private final String id;
    private final boolean awaitOnRollback;

    StopService(ServiceRuntime.Source source, String phase, String id, boolean awaitOnRollback) {
      this.source = Objects.requireNonNull(source, "source");
      this.phase = Objects.requireNonNull(phase, "phase");
      this.id = Objects.requireNonNull(id, "id");
      this.awaitOnRollback = awaitOnRollback;
    }

    /**
     * Run-scoped marker "this run stopped the service". Step ids may hold characters a file name
     * cannot (hotfix rollback ids carry a colon, illegal on Windows), so the id is made safe.
     */
    private Path marker(Context ctx) {
      return ctx.home().runDir(ctx.runId()).resolve(fileSafe(id) + ".stopped");
    }

    /** False only when the server cannot be reached; any answer, even a refusal, is an answer. */
    private static boolean answers(ServiceRuntime rt) {
      try {
        rt.refreshIdentity();
        return true;
      } catch (JrsUnreachableException e) {
        return false;
      } catch (RuntimeException e) {
        return true;
      }
    }

    /** Polls the server for up to the wait cap, with doubling delays and cancellation. */
    private static boolean answersWithin(ServiceRuntime rt, Context ctx) {
      Duration waited = Duration.ZERO;
      Duration delay = Duration.ofSeconds(1);
      while (!answers(rt)) {
        waited = waited.plus(delay);
        if (waited.compareTo(WAIT_CAP) > 0 || ctx.cancel().isCancelled()) {
          return false;
        }
        rt.sleeper().sleep(delay, ctx.cancel());
        delay =
            delay.compareTo(Duration.ofSeconds(8)) >= 0
                ? Duration.ofSeconds(15)
                : delay.multipliedBy(2);
      }
      return true;
    }

    private boolean markerSaysStopTimedOut(Context ctx) {
      try {
        return MARKER_STOP_TIMED_OUT.equals(Files.readString(marker(ctx), StandardCharsets.UTF_8));
      } catch (IOException e) {
        return false;
      }
    }

    @Override
    public String id() {
      return id;
    }

    @Override
    public boolean stopsService() {
      return true;
    }

    // The compensation of a stop is a start; it does not read anything an earlier compensation
    // restored, and leaving the server down is the worse outcome (GA review #396).
    @Override
    public boolean compensationSafeAfterFailure() {
      return true;
    }

    @Override
    public String title() {
      return "stop the JasperReports Server service";
    }

    @Override
    public String phase() {
      return phase;
    }

    @Override
    public String detail() {
      // A plan built before any context exists (the vendor strategy) cannot read the configured
      // timeout yet; it names the key instead.
      return source instanceof ServiceRuntime.Fixed fixed
          ? "timeout " + fixed.runtime().serviceTimeout().toSeconds() + "s"
          : "timeout service.stopTimeoutSeconds";
    }

    @Override
    public CheckResult precheck(Context ctx) {
      return controllerCheck(source.at(ctx));
    }

    @Override
    public StepResult execute(Context ctx, EventSink out) {
      ServiceRuntime rt = source.at(ctx);
      ServiceController.State before;
      try {
        before = rt.controller().state();
      } catch (RuntimeException e) {
        return recoverable("cannot query the service: " + describe(e), CONFIG_REMEDIATION);
      }
      if (before == ServiceController.State.STOPPED) {
        log(rt, ctx, out, this, Event.Log.Level.INFO, "service already stopped");
        return StepResult.ok();
      }
      // The marker goes down before the stop is attempted (review 1.13, issue #43): a stop that
      // goes wrong half-way must still be undone by starting the service, and nothing has changed
      // yet if the marker cannot be written.
      try {
        Files.createDirectories(marker(ctx).getParent());
        Files.writeString(marker(ctx), "stopped", StandardCharsets.UTF_8);
      } catch (IOException e) {
        return recoverable(
            "cannot record the service stop in " + marker(ctx) + ": " + e.getMessage(),
            "check that the run directory is writable; the service was not touched");
      }
      StepResult stopped = stop(rt, ctx.cancel()::isCancelled);
      if (stopped instanceof StepResult.Failed f
          && f.failure().cause().startsWith(STOP_TIMEOUT_CAUSE)) {
        // The JVM outlived the stop: Tomcat may have closed its connectors already, so "running"
        // no longer means "serving". Remember that for the compensation.
        try {
          Files.writeString(marker(ctx), MARKER_STOP_TIMED_OUT, StandardCharsets.UTF_8);
        } catch (IOException e) {
          log(rt, ctx, out, this, Event.Log.Level.WARN, "cannot update " + marker(ctx));
        }
      }
      return stopped;
    }

    @Override
    public CheckResult postcheck(Context ctx) {
      ServiceController.State s = source.at(ctx).controller().state();
      return s == ServiceController.State.STOPPED
          ? CheckResult.pass()
          : CheckResult.fail("service state is " + s + " after stop", "stop the service by hand");
    }

    @Override
    public StepResult compensate(Context ctx, EventSink out) {
      ServiceRuntime rt = source.at(ctx);
      if (!Files.isRegularFile(marker(ctx))) {
        log(
            rt,
            ctx,
            out,
            this,
            Event.Log.Level.INFO,
            "service was not stopped by this run; leaving it as is");
        return StepResult.ok();
      }
      boolean timedOut = markerSaysStopTimedOut(ctx);
      if (timedOut && rt.controller().state() != ServiceController.State.STOPPED && !answers(rt)) {
        // The JVM outlived the stop and no longer serves. Starting a service that reports running
        // does nothing, so give the process one more stop attempt (it ends it where
        // service.forceStopAfterSeconds is set) and start only once it is really gone.
        log(
            rt,
            ctx,
            out,
            this,
            Event.Log.Level.WARN,
            "the stop timed out and the server no longer answers; stopping the lingering process"
                + " again before the restart");
        ServiceController.State again;
        try {
          again = rt.controller().stop(rt.serviceTimeout(), ctx.cancel()::isCancelled);
        } catch (RuntimeException e) {
          again = rt.controller().state();
        }
        if (again != ServiceController.State.STOPPED) {
          // Reporting "rolled back" here would leave an operator believing a half-stopped server
          // is serving.
          return recoverable(
              "the stop timed out and the service still reports running, but the server no longer"
                  + " answers requests",
              "restart the service by hand (stop the lingering process, then start it), then run"
                  + " `jrsctl doctor`");
        }
      }
      StepResult result = start(rt, ctx.cancel()::isCancelled);
      if (result instanceof StepResult.Ok && timedOut && !answersWithin(rt, ctx)) {
        // A started service is not a serving one; the marker stays so a later attempt knows.
        return recoverable(
            "the service was restarted after a timed-out stop but the server does not answer",
            "check the Tomcat log, restart the service by hand, then run `jrsctl doctor`");
      }
      if (result instanceof StepResult.Ok) {
        try {
          Files.deleteIfExists(marker(ctx));
        } catch (IOException e) {
          log(
              rt,
              ctx,
              out,
              this,
              Event.Log.Level.WARN,
              "cannot delete " + marker(ctx) + ": " + e.getMessage());
        }
        if (awaitOnRollback
            && new WaitForServer(source, phase, id).execute(ctx, out)
                instanceof StepResult.Failed failed) {
          log(
              rt,
              ctx,
              out,
              this,
              Event.Log.Level.WARN,
              "the service is started but "
                  + failed.failure().cause()
                  + "; the rollback steps that follow need the server and may fail");
        }
      }
      return result;
    }
  }

  /** Starts the service; compensation stops it again. */
  private static final class StartService implements Step {
    private final ServiceRuntime.Source source;
    private final String phase;
    private final String id;

    StartService(ServiceRuntime.Source source, String phase, String id) {
      this.source = Objects.requireNonNull(source, "source");
      this.phase = Objects.requireNonNull(phase, "phase");
      this.id = Objects.requireNonNull(id, "id");
    }

    @Override
    public String id() {
      return id;
    }

    @Override
    public boolean startsService() {
      return true;
    }

    @Override
    public String title() {
      return "start the JasperReports Server service";
    }

    @Override
    public String phase() {
      return phase;
    }

    @Override
    public String detail() {
      return "timeout " + WAIT_CAP.toMinutes() + "m";
    }

    @Override
    public CheckResult precheck(Context ctx) {
      return controllerCheck(source.at(ctx));
    }

    @Override
    public StepResult execute(Context ctx, EventSink out) {
      return start(source.at(ctx), ctx.cancel()::isCancelled);
    }

    @Override
    public CheckResult postcheck(Context ctx) {
      ServiceController.State s = source.at(ctx).controller().state();
      return s == ServiceController.State.RUNNING
          ? CheckResult.pass()
          : CheckResult.fail("service state is " + s + " after start", "check the Tomcat log");
    }

    @Override
    public StepResult compensate(Context ctx, EventSink out) {
      return stop(source.at(ctx), ctx.cancel()::isCancelled);
    }
  }

  /** Polls {@code serverInfo}, uncached, until the server answers; read-only. */
  private static final class WaitForServer implements Step {
    private final ServiceRuntime.Source source;
    private final String phase;
    private final String id;

    WaitForServer(ServiceRuntime.Source source, String phase, String id) {
      this.source = Objects.requireNonNull(source, "source");
      this.phase = Objects.requireNonNull(phase, "phase");
      this.id = Objects.requireNonNull(id, "id");
    }

    @Override
    public String id() {
      return id;
    }

    @Override
    public String title() {
      return "wait for the server to answer";
    }

    @Override
    public String phase() {
      return phase;
    }

    @Override
    public String detail() {
      return "GET /rest_v2/serverInfo, up to " + WAIT_CAP.toMinutes() + " min";
    }

    @Override
    public boolean mutating() {
      return false;
    }

    @Override
    public CheckResult precheck(Context ctx) {
      return CheckResult.pass();
    }

    @Override
    public StepResult execute(Context ctx, EventSink out) {
      ServiceRuntime rt = source.at(ctx);
      RetryPolicy policy = RetryPolicy.HTTP_DEFAULT;
      Duration waited = Duration.ZERO;
      int attempt = 1;
      while (true) {
        ctx.cancel().checkpoint();
        String problem;
        try {
          // refreshIdentity(), never identity(): the adapter memoises identity(), so after a
          // service stop it would answer from before the stop and this step would pass without
          // reaching the server.
          ServerIdentity identity = rt.refreshIdentity();
          log(
              rt,
              ctx,
              out,
              this,
              Event.Log.Level.INFO,
              "server answered: " + identity.version() + " " + identity.edition());
          return StepResult.ok();
        } catch (JrsUnreachableException | RestException | ConfigException e) {
          problem = e.getMessage();
        }
        attempt++;
        Duration delay = policy.delayBefore(attempt);
        waited = waited.plus(delay);
        if (waited.compareTo(WAIT_CAP) > 0) {
          return recoverable(
              "server did not answer within " + WAIT_CAP.toMinutes() + " minutes: " + problem,
              "check the Tomcat and jasperserver logs; the service may still be starting");
        }
        log(
            rt,
            ctx,
            out,
            this,
            Event.Log.Level.DEBUG,
            "not yet: " + problem + "; retry in " + delay.toSeconds() + "s");
        rt.sleeper().sleep(delay, ctx.cancel());
      }
    }

    @Override
    public StepResult compensate(Context ctx, EventSink out) {
      return StepResult.ok();
    }
  }
}
