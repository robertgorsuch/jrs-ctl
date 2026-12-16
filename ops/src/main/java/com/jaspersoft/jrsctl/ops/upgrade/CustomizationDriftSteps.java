package com.jaspersoft.jrsctl.ops.upgrade;

import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.event.EventSink;
import com.jaspersoft.jrsctl.core.snapshot.Snapshot;
import com.jaspersoft.jrsctl.core.state.Customization;
import com.jaspersoft.jrsctl.ops.customizations.DefaultCustomizationOperations;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The read-only preflight step that refuses an upgrade when a registered customization has been
 * edited since it was registered (issue #413). Invariants: runs before anything is stopped or
 * backed up; a file whose current content equals neither the registered snapshot nor the vendor
 * original is drift, and the run ends with exit 2 naming each file, because the reconcile step
 * would otherwise copy the older snapshot over the later edit; a missing file or an unreadable
 * snapshot is left to the reconcile step, which reports it as a conflict; {@code execute} changes
 * nothing.
 */
final class CustomizationDriftSteps {

  static final String VERIFY_CUSTOMIZATION_DRIFT = "verify-customization-drift";

  private CustomizationDriftSteps() {}

  static final class Verify extends PreflightSteps.ReadOnly {

    Verify(UpgradeRuntime rt, UpgradeInput in) {
      super(rt, in);
    }

    @Override
    public String id() {
      return VERIFY_CUSTOMIZATION_DRIFT;
    }

    @Override
    public String title() {
      return "check registered customizations for edits made since registration";
    }

    @Override
    public String detail() {
      return "a file that differs from both its registered snapshot and the vendor original would"
          + " be overwritten with the older snapshot at reconcile; refuse until it is"
          + " re-registered";
    }

    @Override
    public CheckResult precheck(Context ctx) {
      List<String> drifted = new ArrayList<>();
      for (Customization c : rt.store().customizations()) {
        Path file = c.path().toAbsolutePath().normalize();
        if (hasDrifted(c, file)) {
          drifted.add(file.toString());
        }
      }
      if (drifted.isEmpty()) {
        return CheckResult.pass();
      }
      return CheckResult.fail(
          "registered customization(s) edited since registration: "
              + String.join(", ", drifted)
              + "; the upgrade would replace the current content with the older registered copy",
          "run jrsctl customizations register <path> --original <vendor file> for each file to"
              + " register its current content, or unregister it, then run the upgrade again");
    }

    /** True when {@code file} equals neither the registered snapshot nor the vendor original. */
    private boolean hasDrifted(Customization c, Path file) {
      try {
        if (!Files.isRegularFile(file)) {
          return false;
        }
        Optional<Snapshot> snapshot =
            rt.snapshots()
                .find(
                    DefaultCustomizationOperations.snapshotRunId(c),
                    DefaultCustomizationOperations.STEP);
        if (snapshot.isEmpty() || snapshot.get().manifest().entries().isEmpty()) {
          return false;
        }
        String registered = snapshot.get().manifest().entries().get(0).sha256();
        String current = rt.files().sha256(file);
        return !current.equals(registered) && !current.equals(c.originalSha256());
      } catch (IOException | RuntimeException e) {
        // an unreadable file or snapshot is reported by the reconcile step as a CONFLICT
        return false;
      }
    }

    @Override
    public StepResult execute(Context ctx, EventSink out) {
      Logs.info(rt, ctx, out, this, "no customization drift; nothing to change");
      return StepResult.ok();
    }
  }
}
