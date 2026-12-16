package com.jaspersoft.jrsctl.jrs.strategy;

import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.RetryPolicy;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.event.EventSink;
import com.jaspersoft.jrsctl.jrs.api.Handles;
import com.jaspersoft.jrsctl.jrs.api.ImportRequest;
import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import com.jaspersoft.jrsctl.jrs.api.JrsUnreachableException;
import com.jaspersoft.jrsctl.jrs.rest.RestException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@code POST /rest_v2/import} streaming the archive (spec §7.3, §9.4). Repository-mutating and
 * idempotent through the run-scoped {@code import-handle.txt}: a recorded task id is reused instead
 * of uploading again, and an {@code import-started.txt} without a handle means an earlier attempt
 * may have started an import, which is fatal rather than retried (ADR-0017). Compensation does not
 * touch the repository: that is the ops layer's rollback steps of this phase, which delete what the
 * import created (folders that did not exist before it, issue #139, and additions under folders
 * that did, issue #100) and re-import the snapshot taken before this phase (spec §9.4). It runs
 * before them, though, and makes sure the server task they would race is over: a task still in
 * progress or pending is cancelled and polled until the server drops it or reports it finished;
 * when that cannot be confirmed the compensation fails, which stops the rollback before any
 * deletion or re-import (GA review #55).
 */
final class StartImport implements Step {

  static final String ID = "import.start";
  static final String ROLLBACK_NOTE =
      "repository rollback is handled by the import phase's rollback steps: deleting what the"
          + " import created and re-importing the pre-import snapshot";

  /** Statuses that mean the server did not accept the request, so no import can have started. */
  private static final Set<Integer> NOT_ACCEPTED = Set.of(408, 429, 503);

  static final String AMBIGUOUS_START =
      "the server may have accepted the import before its answer was lost; jrsctl does not"
          + " upload the archive a second time (issue #44)";
  static final String AMBIGUOUS_NEXT_ACTION =
      "check the server log and the repository for an import started at this time, let it"
          + " finish, verify the repository, and re-import the archive by hand only if it did"
          + " not run";

  /** How long a cancelled import task may take to stop before the rollback gives up on it. */
  static final Duration SETTLE_TIMEOUT = Duration.ofMinutes(10);

  static final String STILL_RUNNING_ACTION =
      "nothing was deleted or re-imported; wait for the import task to end on the server, verify"
          + " the repository, and restore it from the pre-import snapshot by hand if needed";

  private final ImportRequest request;
  private final Polling polling;

  StartImport(ImportRequest request, Polling polling) {
    this.request = Objects.requireNonNull(request, "request");
    this.polling = Objects.requireNonNull(polling, "polling");
  }

  @Override
  public String id() {
    return ID;
  }

  @Override
  public String title() {
    return "Start import task";
  }

  @Override
  public String phase() {
    return RestStrategy.IMPORT_PHASE;
  }

  @Override
  public String detail() {
    return request.archive() + (request.update() ? " (update)" : "");
  }

  @Override
  public RetryPolicy retryPolicy() {
    return RetryPolicy.HTTP_DEFAULT;
  }

  @Override
  public CheckResult precheck(Context ctx) {
    Path archive = request.archive();
    try {
      if (!Files.isRegularFile(archive) || Files.size(archive) <= 0) {
        return CheckResult.fail(
            "archive " + archive + " is missing or empty", "pass an export archive to import");
      }
    } catch (IOException e) {
      return CheckResult.fail("cannot inspect " + archive + ": " + e.getMessage(), "check path");
    }
    return CheckResult.pass();
  }

  @Override
  public StepResult execute(Context ctx, EventSink out) {
    Path handleFile = RunFiles.in(ctx, RunFiles.IMPORT_HANDLE);
    Path startedFile = RunFiles.in(ctx, RunFiles.IMPORT_STARTED);
    try {
      Optional<String> existing = RunFiles.read(handleFile);
      if (existing.isPresent()) {
        Logs.info(out, ctx, this, "reusing import task " + existing.get());
        return StepResult.ok();
      }
      if (Files.exists(startedFile)) {
        return Failures.fatal(AMBIGUOUS_START, AMBIGUOUS_NEXT_ACTION);
      }
      RunFiles.write(startedFile, request.archive().toString());
      Handles.ImportHandle handle;
      try {
        handle =
            ctx.service(JrsAdapter.class)
                .startImport(request, request.archive(), ctx.cancel()::isCancelled);
      } catch (JrsUnreachableException e) {
        return Failures.fatal(
            "server unreachable while starting the import ("
                + e.getMessage()
                + "); "
                + AMBIGUOUS_START,
            AMBIGUOUS_NEXT_ACTION);
      } catch (RestException e) {
        if (NOT_ACCEPTED.contains(e.status())) {
          RunFiles.delete(startedFile);
          return Failures.transientHttp(
              e, "cannot start the import", Failures.TRANSIENT_REMEDIATION);
        }
        if (e.transientFailure()) {
          return Failures.fatal(
              "cannot start the import: HTTP "
                  + e.status()
                  + " ("
                  + e.getMessage()
                  + "); "
                  + AMBIGUOUS_START,
              AMBIGUOUS_NEXT_ACTION);
        }
        RunFiles.delete(startedFile);
        throw e;
      }
      RunFiles.write(handleFile, handle.id());
      Logs.info(out, ctx, this, "import task " + handle.id() + " started");
      return StepResult.ok();
    } catch (IOException e) {
      return Failures.recoverable(
          "cannot record the import task state: " + e.getMessage(),
          List.of(handleFile, startedFile),
          "check that " + handleFile.getParent() + " is writable");
    }
  }

  @Override
  public StepResult compensate(Context ctx, EventSink out) {
    Path handleFile = RunFiles.in(ctx, RunFiles.IMPORT_HANDLE);
    Optional<String> id;
    try {
      id = RunFiles.read(handleFile);
    } catch (IOException e) {
      return Failures.recoverable(
          "cannot read " + handleFile + ": " + e.getMessage(),
          List.of(handleFile),
          STILL_RUNNING_ACTION);
    }
    if (id.isPresent()) {
      StepResult settled = settle(ctx, out, new Handles.ImportHandle(id.get()));
      if (!(settled instanceof StepResult.Ok)) {
        return settled;
      }
      Path settledFile = RunFiles.in(ctx, RunFiles.IMPORT_SETTLED);
      try {
        RunFiles.write(settledFile, id.get());
      } catch (IOException e) {
        return Failures.recoverable(
            "cannot record that import " + id.get() + " has ended: " + e.getMessage(),
            List.of(settledFile),
            STILL_RUNNING_ACTION);
      }
    }
    Logs.info(out, ctx, this, ROLLBACK_NOTE);
    return StepResult.ok();
  }

  /**
   * Waits until the server task is over: finished either way, or dropped (a 404). A task still in
   * progress or held pending is cancelled once first; transient answers are polled through.
   */
  private StepResult settle(Context ctx, EventSink out, Handles.ImportHandle handle) {
    JrsAdapter adapter = ctx.service(JrsAdapter.class);
    AtomicBoolean cancelSent = new AtomicBoolean();
    Polling.Outcome outcome;
    try {
      outcome =
          polling
              .withTimeout(
                  polling.timeout().compareTo(SETTLE_TIMEOUT) < 0
                      ? polling.timeout()
                      : SETTLE_TIMEOUT)
              .until(
                  ctx,
                  out,
                  this,
                  "import " + handle.id() + " before rollback",
                  () -> {
                    Handles.ImportStatus s;
                    try {
                      s = adapter.pollImport(handle);
                    } catch (RestException e) {
                      if (e.status() == 404) {
                        return new Polling.Tick.Done();
                      }
                      throw e;
                    }
                    return switch (s.phase()) {
                      case READY, FAILED -> new Polling.Tick.Done();
                      case INPROGRESS, PENDING -> {
                        if (cancelSent.compareAndSet(false, true)) {
                          cancel(ctx, out, adapter, handle);
                        }
                        yield new Polling.Tick.Continue("waiting for the cancelled import to end");
                      }
                    };
                  },
                  Integer.MAX_VALUE);
    } catch (RestException e) {
      return Failures.recoverable(
          "cannot tell whether import "
              + handle.id()
              + " is still running: HTTP "
              + e.status()
              + " ("
              + e.getMessage()
              + ")",
          List.of(),
          STILL_RUNNING_ACTION);
    }
    return switch (outcome) {
      case Polling.Outcome.Completed c -> StepResult.ok();
      case Polling.Outcome.Failed f ->
          Failures.recoverable(
              "cannot tell whether import " + handle.id() + " is still running: " + f.message(),
              List.of(),
              STILL_RUNNING_ACTION);
      case Polling.Outcome.TimedOut t ->
          Failures.recoverable(
              "import "
                  + handle.id()
                  + " still running "
                  + t.after().toMinutes()
                  + " minutes after it was cancelled",
              List.of(),
              STILL_RUNNING_ACTION);
    };
  }

  private void cancel(Context ctx, EventSink out, JrsAdapter adapter, Handles.ImportHandle handle) {
    try {
      adapter.cancelImport(handle);
      Logs.info(
          out,
          ctx,
          this,
          "asked the server to cancel import " + handle.id() + "; waiting for it to end");
    } catch (RestException | JrsUnreachableException e) {
      Logs.warn(
          out,
          ctx,
          this,
          "cannot cancel import "
              + handle.id()
              + " ("
              + e.getMessage()
              + "); waiting for it to end");
    }
  }
}
