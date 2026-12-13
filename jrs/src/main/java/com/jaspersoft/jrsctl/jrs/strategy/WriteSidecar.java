package com.jaspersoft.jrsctl.jrs.strategy;

import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.event.EventSink;
import com.jaspersoft.jrsctl.jrs.api.ExportImportStrategy;
import com.jaspersoft.jrsctl.jrs.api.ExportRequest;
import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import com.jaspersoft.jrsctl.jrs.api.JrsUnreachableException;
import com.jaspersoft.jrsctl.jrs.api.KeystoreInfo;
import com.jaspersoft.jrsctl.jrs.api.ServerIdentity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Objects;

/**
 * Writes {@code <output>.jrsctl.json} next to the archive (spec §9.3) with the server identity, the
 * keystore fingerprint, the request flags and the streaming SHA-256 of the archive. Mutates only
 * the local filesystem; re-execution rewrites the same file; compensation deletes it. Shared by the
 * REST and vendor strategies, so it runs after the server is back up in the vendor case.
 */
final class WriteSidecar implements Step {

  static final String ID = "export.sidecar";

  private final String phase;
  private final ExportRequest request;
  private final ExportImportStrategy.Kind strategy;
  private final Clock clock;

  WriteSidecar(
      String phase, ExportRequest request, ExportImportStrategy.Kind strategy, Clock clock) {
    this.phase = Objects.requireNonNull(phase, "phase");
    this.request = Objects.requireNonNull(request, "request");
    this.strategy = Objects.requireNonNull(strategy, "strategy");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  Path file() {
    return Sidecar.pathFor(request.output());
  }

  @Override
  public String id() {
    return ID;
  }

  @Override
  public String title() {
    return "Write export sidecar";
  }

  @Override
  public String phase() {
    return phase;
  }

  @Override
  public String detail() {
    return file().toString();
  }

  @Override
  public CheckResult precheck(Context ctx) {
    return CheckResult.pass();
  }

  @Override
  public StepResult execute(Context ctx, EventSink out) {
    Path archive = request.output();
    Path target = file();
    if (!Files.isRegularFile(archive)) {
      return Failures.recoverable(
          "archive " + archive + " does not exist", List.of(archive), "run the export again");
    }
    JrsAdapter adapter = ctx.service(JrsAdapter.class);
    ServerIdentity identity;
    KeystoreInfo keystore;
    try {
      identity = adapter.identity();
      keystore = adapter.keystore();
    } catch (JrsUnreachableException e) {
      return Failures.retryable(
          "server unreachable: " + e.getMessage(), List.of(e.url()), e.remediation());
    }
    try {
      String sha256 = ctx.platform().files().sha256(archive);
      Sidecar sidecar =
          new Sidecar(
                  clock.instant(),
                  identity.fingerprintInput(),
                  identity.version(),
                  keystore.fingerprint(),
                  Sidecar.Flags.of(request),
                  sha256,
                  strategy)
              .withJobs(jobs(adapter, identity));
      RunFiles.keepPrevious(ctx, "sidecar", target);
      Sidecar.write(target, sidecar);
      Logs.info(
          out,
          ctx,
          this,
          "sidecar written to "
              + target
              + (keystore.fingerprint().isPresent()
                  ? " with keystore fingerprint"
                  : " without keystore fingerprint (" + keystore.reason().orElse("") + ")")
              + sidecar
                  .jobs()
                  .map(
                      j ->
                          j.recorded()
                              ? ", " + j.jobs().size() + " report job state(s)"
                              : ", no report job states (" + j.reason().orElse("") + ")")
                  .orElse(""));
      return StepResult.ok();
    } catch (IOException e) {
      return Failures.recoverable(
          "cannot write " + target + ": " + e.getMessage(),
          List.of(target),
          "check permissions next to " + archive);
    }
  }

  /**
   * The server's report jobs and their states now (issue #309, ADR-0059). A failure to list them
   * never fails the export: the block then says why.
   */
  private SidecarJobs jobs(JrsAdapter adapter, ServerIdentity identity) {
    try {
      return SidecarJobs.recorded(
          clock.instant(), identity.baseUrl().toString(), adapter.listJobs());
    } catch (RuntimeException e) {
      return SidecarJobs.notRecorded(
          "the server's report jobs could not be listed: " + e.getMessage());
    }
  }

  @Override
  public CheckResult postcheck(Context ctx) {
    return Files.isRegularFile(file())
        ? CheckResult.pass()
        : CheckResult.fail(file() + " was not written", "run the export again");
  }

  @Override
  public StepResult compensate(Context ctx, EventSink out) {
    try {
      RunFiles.undoWrite(ctx, "sidecar", file());
      return StepResult.ok();
    } catch (IOException e) {
      return Failures.recoverable(
          "cannot delete " + file() + ": " + e.getMessage(),
          List.of(file()),
          "delete the file by hand");
    }
  }
}
