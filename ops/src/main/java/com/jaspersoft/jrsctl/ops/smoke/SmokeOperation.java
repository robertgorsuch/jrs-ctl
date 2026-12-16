package com.jaspersoft.jrsctl.ops.smoke;

import com.jaspersoft.jrsctl.core.config.ConfigException;
import com.jaspersoft.jrsctl.core.engine.CancellationToken;
import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.engine.RunIds;
import com.jaspersoft.jrsctl.core.engine.Sleeper;
import com.jaspersoft.jrsctl.core.event.EventSink;
import com.jaspersoft.jrsctl.core.secrets.Secret;
import com.jaspersoft.jrsctl.core.secrets.SecretException;
import com.jaspersoft.jrsctl.core.secrets.SecretRef;
import com.jaspersoft.jrsctl.jrs.api.Credentials;
import com.jaspersoft.jrsctl.jrs.api.ExportRequest;
import com.jaspersoft.jrsctl.jrs.api.Handles;
import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import com.jaspersoft.jrsctl.jrs.api.JrsUnreachableException;
import com.jaspersoft.jrsctl.jrs.api.ServerIdentity;
import com.jaspersoft.jrsctl.jrs.api.Session;
import com.jaspersoft.jrsctl.jrs.rest.RestException;
import com.jaspersoft.jrsctl.ops.ReportItem;
import com.jaspersoft.jrsctl.ops.Services;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code jrsctl smoke} (spec §12.2). Invariants: {@link #run} is read-only (login, serverInfo,
 * folder listing, report run, scheduler query, export round trip); temporary files live under
 * {@code $JRSCTL_HOME/runs} and are removed afterwards; a missing sample report is a WARN, never a
 * FAIL. The one mutation, {@code --mutating}, is not run here: {@link #planMutating} builds its
 * {@link Plan}, which the caller hands to the same plan executor as every other mutating command
 * (pending-run gate, confirmation, run lock, recovery, standard exit codes; GA review #44), and
 * which {@code runs recover} rebuilds from the same key.
 */
public final class SmokeOperation {

  public static final String DEFAULT_REPORT_URI = "/public/Samples/Reports/AllAccounts";

  /** The operation name a stored {@code smoke --mutating} plan carries. */
  public static final String MUTATING_OPERATION = "smoke.mutating";

  static final Duration EXPORT_TIMEOUT = Duration.ofSeconds(60);
  static final Duration POLL_INTERVAL = Duration.ofSeconds(1);

  private static final Logger LOG = LoggerFactory.getLogger(SmokeOperation.class);

  private final Services services;
  private final Sleeper sleeper;

  public SmokeOperation(Services services) {
    this(services, EventSink.discard(), Sleeper.system());
  }

  public SmokeOperation(Services services, EventSink events, Sleeper sleeper) {
    this.services = Objects.requireNonNull(services, "services");
    // the read-only report emits nothing; kept so callers that stream events need not change
    Objects.requireNonNull(events, "events");
    this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
  }

  public SmokeReport run(SmokeOptions options) {
    return run(options, new CancellationToken());
  }

  public SmokeReport run(SmokeOptions options, CancellationToken cancel) {
    Objects.requireNonNull(options, "options");
    Objects.requireNonNull(cancel, "cancel");
    List<ReportItem> items = new ArrayList<>();
    JrsAdapter adapter;
    ServerIdentity identity;
    try {
      adapter = services.adapter().get();
      identity = adapter.identity();
      items.add(
          ReportItem.pass(
              "server",
              identity.version() + " " + identity.edition() + " at " + identity.baseUrl()));
    } catch (JrsUnreachableException e) {
      items.add(ReportItem.fail("server", e.getMessage(), e.remediation()));
      skipRest(items);
      return SmokeReport.of(items, Optional.empty());
    } catch (ConfigException e) {
      items.add(ReportItem.fail("server", e.getMessage(), e.remediation()));
      skipRest(items);
      return SmokeReport.of(items, Optional.empty());
    }
    items.add(login(adapter));
    items.add(repository(adapter));
    items.add(report(adapter));
    items.add(scheduler(adapter));
    items.add(export(adapter, cancel));
    return SmokeReport.of(items, Optional.empty());
  }

  /** A fresh key for {@link #planMutating}: the smoke folder's name and the plan's id. */
  public String newMutatingKey() {
    return RunIds.next(services.clock());
  }

  /**
   * The {@code smoke --mutating} plan for {@code key}: create {@code /temp/jrsctl-smoke-<key>},
   * upload and run the bundled report, delete the folder. The same key gives the same plan, which
   * is how {@code runs recover} rebuilds it.
   */
  public Plan planMutating(String key) {
    Objects.requireNonNull(key, "key");
    return SmokePlan.build(key, services.adapter().get().identity());
  }

  private static void skipRest(List<ReportItem> items) {
    for (String name : List.of("login", "repository", "report", "scheduler", "export")) {
      items.add(ReportItem.skip(name, "server unreachable", "fix the server check first"));
    }
  }

  private ReportItem login(JrsAdapter adapter) {
    Optional<String> username = services.config().server().auth().username();
    Optional<SecretRef> ref = services.config().server().auth().passwordRef();
    if (username.isEmpty() || ref.isEmpty()) {
      return ReportItem.fail(
          "login",
          "server.auth.username or server.auth.passwordRef is not configured",
          "set both in config.yaml (run jrsctl init)");
    }
    try (Secret password = services.secrets().resolve(ref.get())) {
      Session session = adapter.login(new Credentials(username.get(), password, Optional.empty()));
      return ReportItem.pass("login", username.get() + " via " + session.mode());
    } catch (SecretException e) {
      return ReportItem.fail("login", e.getMessage(), "fix " + ref.get().render());
    } catch (RuntimeException e) {
      return ReportItem.fail(
          "login",
          "login as " + username.get() + " failed: " + e.getMessage(),
          "check the credentials behind " + ref.get().render());
    }
  }

  private static ReportItem repository(JrsAdapter adapter) {
    try {
      List<String> children = adapter.listFolder("/");
      return ReportItem.pass("repository", "/ has " + children.size() + " entries");
    } catch (RuntimeException e) {
      return ReportItem.fail(
          "repository", "cannot list /: " + e.getMessage(), "check the login's repository rights");
    }
  }

  private ReportItem report(JrsAdapter adapter) {
    String uri = services.config().smoke().reportUri().orElse(DEFAULT_REPORT_URI);
    Path target;
    try {
      target = tempFile("smoke-report", ".pdf");
    } catch (IOException e) {
      return ReportItem.fail(
          "report",
          "cannot create a temp file: " + e.getMessage(),
          "check " + services.home().runs());
    }
    try {
      adapter.runReportToPdf(uri, target);
      Optional<String> problem = PdfCheck.problem(target);
      return problem
          .map(
              p ->
                  ReportItem.fail(
                      "report", uri + ": " + p, "check the server log for the report run"))
          .orElseGet(
              () ->
                  ReportItem.pass("report", uri + " rendered to PDF (" + size(target) + " bytes)"));
    } catch (RestException e) {
      if (e.status() == 404) {
        // the sample report is not on this server: nothing was exercised, which is not a fault
        return ReportItem.warn(
            "report",
            uri + " could not be run: " + e.getMessage(),
            "set smoke.reportUri to a report that exists on this server");
      }
      return reportEngineFailed(uri, e);
    } catch (IOException | RuntimeException e) {
      return reportEngineFailed(uri, e);
    } finally {
      deleteQuietly(target);
    }
  }

  /** A report that exists but did not render: the report engine is what is broken (GA review). */
  private static ReportItem reportEngineFailed(String uri, Exception e) {
    return ReportItem.fail(
        "report",
        uri + " could not be run: " + e.getMessage(),
        "check the server log for the report run; the server answered but could not render a"
            + " report");
  }

  private static ReportItem scheduler(JrsAdapter adapter) {
    try {
      return adapter.schedulerReachable()
          ? ReportItem.pass("scheduler", "GET /rest_v2/jobs answers")
          : ReportItem.fail(
              "scheduler",
              "GET /rest_v2/jobs does not answer",
              "check the scheduler (Quartz) in the server log");
    } catch (RuntimeException e) {
      return ReportItem.fail(
          "scheduler", "scheduler query failed: " + e.getMessage(), "check the server log");
    }
  }

  /**
   * Polls the export with the caller's token (review finding 1.11): a cancellation ends the probe
   * within one sleep slice and propagates, so an upgrade's verify smoke ends the run instead of
   * reporting a failed export after the poll interval.
   */
  private ReportItem export(JrsAdapter adapter, CancellationToken cancel) {
    // one resource, not a repository subtree: exporting all of /public took minutes on a large
    // repository and made the upgrade's verify phase fail a good upgrade (GA review group 28)
    String sample = services.config().smoke().reportUri().orElse(DEFAULT_REPORT_URI);
    try {
      if (!adapter.resourceExists(sample)) {
        return ReportItem.warn(
            "export",
            "no sample resource to export: " + sample + " is not on this server",
            "set smoke.reportUri to a report that exists on this server");
      }
    } catch (RuntimeException e) {
      return ReportItem.fail(
          "export",
          "cannot look up " + sample + ": " + e.getMessage(),
          "check the server log for the repository lookup");
    }
    Path target;
    try {
      target = tempFile("smoke-export", ".zip");
    } catch (IOException e) {
      return ReportItem.fail(
          "export",
          "cannot create a temp file: " + e.getMessage(),
          "check " + services.home().runs());
    }
    try {
      ExportRequest request =
          new ExportRequest(
              ExportRequest.Scope.REPOSITORY,
              Set.of(sample),
              false,
              false,
              false,
              false,
              false,
              false,
              target);
      Handles.ExportHandle handle = adapter.startExport(request);
      Instant deadline = services.clock().instant().plus(EXPORT_TIMEOUT);
      Handles.ExportStatus status = adapter.pollExport(handle);
      int polls = 1;
      while (!status.done()) {
        if (!services.clock().instant().isBefore(deadline)
            || polls >= EXPORT_TIMEOUT.dividedBy(POLL_INTERVAL)) {
          return ReportItem.fail(
              "export",
              "export " + handle.id() + " not finished after " + EXPORT_TIMEOUT.toSeconds() + " s",
              "check the server's export queue and log");
        }
        sleeper.sleep(POLL_INTERVAL, cancel);
        status = adapter.pollExport(handle);
        polls++;
      }
      if (status.phase() == Handles.Phase.FAILED) {
        return ReportItem.fail(
            "export",
            "export of " + sample + " failed: " + status.message().orElse("no message"),
            "check the server log for the export");
      }
      Path downloaded = adapter.downloadExport(handle, target);
      long size = size(downloaded);
      return size > 0
          ? ReportItem.pass("export", sample + " exported and downloaded (" + size + " bytes)")
          : ReportItem.fail(
              "export", "downloaded export is empty", "check the server log for the export");
    } catch (CancellationToken.CancelledException e) {
      throw e;
    } catch (RuntimeException e) {
      return ReportItem.fail(
          "export",
          "export round trip failed: " + e.getMessage(),
          "check the server log for the export");
    } finally {
      deleteQuietly(target);
    }
  }

  private Path tempFile(String prefix, String suffix) throws IOException {
    Path dir = services.home().runs();
    Files.createDirectories(dir);
    return Files.createTempFile(dir, prefix, suffix);
  }

  private static long size(Path file) {
    try {
      return Files.size(file);
    } catch (IOException e) {
      return 0;
    }
  }

  private static void deleteQuietly(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      LOG.debug("cannot delete {}", file, e);
    }
  }
}
