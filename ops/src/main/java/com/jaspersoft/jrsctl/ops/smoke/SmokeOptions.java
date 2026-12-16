package com.jaspersoft.jrsctl.ops.smoke;

/**
 * Flags for the read-only {@code smoke} report (spec §12.2). Invariant: the report sends no
 * repository-changing request; {@code --mutating} is a separate plan ({@link
 * SmokeOperation#planMutating}), so it has no flag here.
 */
public record SmokeOptions() {
  public static final SmokeOptions DEFAULT = new SmokeOptions();
}
