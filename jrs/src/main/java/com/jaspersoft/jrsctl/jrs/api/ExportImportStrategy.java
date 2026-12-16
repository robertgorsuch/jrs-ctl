package com.jaspersoft.jrsctl.jrs.api;

import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.Step;
import java.util.List;

/**
 * How an export or import is carried out (spec §7.3, §9.2): over REST while the server runs, or
 * with the vendor {@code js-export}/{@code js-import} tools with the service stopped. Invariant:
 * the steps returned already include any service stop/start the strategy needs, so ops code
 * composes them without knowing which strategy was chosen.
 */
public interface ExportImportStrategy {

  enum Kind {
    REST,
    VENDOR_CLI
  }

  Kind kind();

  List<Step> exportSteps(ExportRequest request);

  List<Step> importSteps(ImportRequest request);

  boolean requiresServiceStop();

  /**
   * Whether this run's import may have reached the repository: the REST start sent its request (or
   * recorded a task), or {@code js-import} was launched. False means the import never started, so
   * there is nothing for a rollback to restore (GA review #64).
   */
  boolean importMayHaveStarted(Context ctx);

  /**
   * Whether this run's import may still be running on the server: it may have started and its end
   * has not been confirmed. The vendor import runs in the foreground, so never; a REST task is
   * confirmed over by the start step's compensation (GA review #55, #62).
   */
  boolean importMayStillRun(Context ctx);
}
