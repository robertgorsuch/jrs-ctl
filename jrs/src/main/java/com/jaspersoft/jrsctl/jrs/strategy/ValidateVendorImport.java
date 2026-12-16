package com.jaspersoft.jrsctl.jrs.strategy;

import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.event.EventSink;
import com.jaspersoft.jrsctl.core.secrets.Secret;
import com.jaspersoft.jrsctl.core.secrets.SecretException;
import com.jaspersoft.jrsctl.core.secrets.SecretResolver;
import com.jaspersoft.jrsctl.jrs.api.ImportRequest;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Checks every input of a vendor import before anything is changed (GA review #57): the prechecks
 * of the steps that run after the service stop (the archive, the source keystore and its tools) and
 * the source keystore password reference, which the import itself resolves only once the server is
 * down. Invariants: non-mutating and placed before the stop, so the ops layer runs it with the
 * other prechecks, before the pre-import snapshot; a {@code FAIL} from any checked step is its own
 * result, so a bad input ends the run with exit 2 and the server never stops; the password is
 * resolved and closed at once, never kept.
 */
final class ValidateVendorImport implements Step {

  static final String ID = "import.validate-inputs";

  private final String phase;
  private final ImportRequest request;
  private final List<Step> later;

  ValidateVendorImport(String phase, ImportRequest request, List<Step> later) {
    this.phase = Objects.requireNonNull(phase, "phase");
    this.request = Objects.requireNonNull(request, "request");
    this.later = List.copyOf(Objects.requireNonNull(later, "later"));
  }

  @Override
  public String id() {
    return ID;
  }

  @Override
  public String title() {
    return "Check the import inputs";
  }

  @Override
  public String phase() {
    return phase;
  }

  @Override
  public boolean mutating() {
    return false;
  }

  @Override
  public CheckResult precheck(Context ctx) {
    Optional<CheckResult> warning = Optional.empty();
    for (Step step : later) {
      CheckResult result = step.precheck(ctx);
      switch (result) {
        case CheckResult.Fail f -> {
          return f;
        }
        case CheckResult.Warn w -> warning = warning.or(() -> Optional.of(w));
        case CheckResult.Pass p -> {}
      }
    }
    if (request.sourceKeystorePassword().isPresent()) {
      if (!ctx.has(SecretResolver.class)) {
        return CheckResult.fail(
            "no SecretResolver registered in the run context",
            "the ops layer must register a SecretResolver so --source-keystore-password-ref can"
                + " be resolved");
      }
      try (Secret ignored =
          ctx.service(SecretResolver.class).resolve(request.sourceKeystorePassword().get())) {
        // resolvable is all this checks; the import resolves it again when it runs
      } catch (SecretException e) {
        return CheckResult.fail(
            "cannot resolve the source keystore password: " + e.getMessage(),
            "check --source-keystore-password-ref");
      }
    }
    return warning.orElseGet(CheckResult::pass);
  }

  @Override
  public StepResult execute(Context ctx, EventSink out) {
    return StepResult.ok();
  }

  @Override
  public StepResult compensate(Context ctx, EventSink out) {
    return StepResult.ok();
  }
}
